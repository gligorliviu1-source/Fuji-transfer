package dev.fujitransfer.data.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.ptp.MediaKind
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AndroidMediaPublisher(private val context: Context) : MediaPublisher {
    override fun availableBytes(kind: MediaKind): Long {
        val dir = context.getExternalFilesDir(null) ?: context.filesDir
        return StatFs(dir.absolutePath).availableBytes
    }

    override suspend fun publish(
        partFile: File,
        filename: String,
        kind: MediaKind,
        publishContext: PublishContext,
    ): String =
        withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val (collection, fallbackCollection, relativePath) = when (kind) {
                MediaKind.MOV, MediaKind.MP4 -> Triple(
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    MediaSubfolderFormatter.relativePath(Environment.DIRECTORY_MOVIES, publishContext),
                )
                MediaKind.RAF, MediaKind.JPEG, MediaKind.HEIF -> Triple(
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    MediaSubfolderFormatter.relativePath(Environment.DIRECTORY_DCIM, publishContext),
                )
            }

            val takenMs = MediaSubfolderFormatter.parseEpochMillis(publishContext.captureDateTime)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, kind.mimeType)
                put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (takenMs != null) {
                    put(MediaStore.MediaColumns.DATE_TAKEN, takenMs)
                }
            }

            val uri: Uri = runCatching { resolver.insert(collection, values) }.getOrNull()
                ?: runCatching {
                    val downloadValues = ContentValues(values).apply {
                        put(
                            MediaStore.MediaColumns.RELATIVE_PATH,
                            MediaSubfolderFormatter.relativePath(Environment.DIRECTORY_DOWNLOADS, publishContext),
                        )
                    }
                    resolver.insert(fallbackCollection, downloadValues)
                }.getOrNull()
                ?: throw ProtocolFailure(FailureReason.STORAGE_FULL, message = "MediaStore insert failed for $filename")

            try {
                resolver.openOutputStream(uri, "w")?.use { output ->
                    partFile.inputStream().use { input ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                } ?: throw IOException("Unable to open MediaStore output stream")

                val done = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, done, null, null)
                partFile.delete()
                uri.toString()
            } catch (t: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                if (t is ProtocolFailure) throw t
                throw ProtocolFailure(FailureReason.STORAGE_FULL, message = t.message ?: "Publish failed", cause = t)
            }
        }
}
