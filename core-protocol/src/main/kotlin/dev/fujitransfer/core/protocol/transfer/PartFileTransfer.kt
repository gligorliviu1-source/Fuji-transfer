package dev.fujitransfer.core.protocol.transfer

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.ptp.MediaKind
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class PartTransferResult(
    val partFile: File,
    val bytesTransferred: Long,
    val sha256: String,
)

/**
 * Resumable 512-byte aligned partial-read transfer into a dedicated `.part` file.
 * Checks length, file magic/trailer, and SHA-256 before completion.
 */
object PartFileTransfer {
    const val BLOCK_ALIGNMENT = 512L

    fun alignDown512(offset: Long): Long =
        if (offset <= 0L) 0L else (offset / BLOCK_ALIGNMENT) * BLOCK_ALIGNMENT

    suspend fun download(
        partFile: File,
        kind: MediaKind,
        expectedSizeBytes: Long?,
        chunkSizeBytes: Int = 1024 * 1024,
        expectedSha256: String? = null,
        readSlice: suspend (offset: Long, length: Int) -> ByteArray,
        onProgress: suspend (bytesWritten: Long, totalBytes: Long?) -> Unit = { _, _ -> },
    ): PartTransferResult {
        require(chunkSizeBytes > 0 && chunkSizeBytes % BLOCK_ALIGNMENT.toInt() == 0) {
            "Chunk size must be a positive multiple of 512 bytes"
        }
        partFile.parentFile?.mkdirs()

        val initialLength = if (partFile.exists()) partFile.length() else 0L
        var cursor = alignDown512(initialLength)
        if (expectedSizeBytes != null && cursor > expectedSizeBytes) {
            cursor = 0L
        }

        RandomAccessFile(partFile, "rw").use { raf ->
            raf.setLength(cursor)
            raf.seek(cursor)
            onProgress(cursor, expectedSizeBytes)

            var lastShortOffset = -1L
            var lastShortLength = -1

            while (expectedSizeBytes == null || cursor < expectedSizeBytes) {
                currentCoroutineContext().ensureActive()
                val remaining = expectedSizeBytes?.let { (it - cursor).coerceAtMost(chunkSizeBytes.toLong()).toInt() }
                    ?: chunkSizeBytes
                if (remaining <= 0) break

                val slice = readSlice(cursor, remaining)
                if (slice.isEmpty()) {
                    if (expectedSizeBytes != null && cursor < expectedSizeBytes) {
                        throw ProtocolFailure(
                            FailureReason.BAD_MEDIA,
                            message = "Truncated transfer at $cursor of $expectedSizeBytes bytes",
                        )
                    }
                    break
                }
                if (expectedSizeBytes != null && cursor + slice.size > expectedSizeBytes) {
                    throw ProtocolFailure(
                        FailureReason.BAD_MEDIA,
                        message = "Camera returned more bytes (${cursor + slice.size}) than expected ($expectedSizeBytes)",
                    )
                }

                raf.write(slice)
                cursor += slice.size
                onProgress(cursor, expectedSizeBytes)

                if (slice.size < remaining) {
                    if (expectedSizeBytes != null && cursor < expectedSizeBytes) {
                        if (cursor == lastShortOffset && slice.size == lastShortLength) {
                            throw ProtocolFailure(
                                FailureReason.BAD_MEDIA,
                                message = "Repeated short read at $cursor",
                            )
                        }
                        lastShortOffset = cursor
                        lastShortLength = slice.size
                        // Align down if camera stopped on a non-512 boundary mid-file
                        val aligned = alignDown512(cursor)
                        if (aligned < cursor) {
                            cursor = aligned
                            raf.setLength(cursor)
                            raf.seek(cursor)
                        }
                    } else {
                        break
                    }
                }
            }
        }

        if (expectedSizeBytes != null && partFile.length() != expectedSizeBytes) {
            throw ProtocolFailure(
                FailureReason.BAD_MEDIA,
                message = "Size mismatch: got ${partFile.length()}, expected $expectedSizeBytes",
            )
        }

        MediaValidation.validateHeaderAndTrailer(partFile, kind)
        val digest = MediaValidation.sha256Hex(partFile)
        if (expectedSha256 != null && !expectedSha256.equals(digest, ignoreCase = true)) {
            throw ProtocolFailure(FailureReason.CHECKSUM_MISMATCH)
        }

        return PartTransferResult(
            partFile = partFile,
            bytesTransferred = partFile.length(),
            sha256 = digest,
        )
    }
}
