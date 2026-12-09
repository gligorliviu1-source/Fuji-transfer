package dev.fujitransfer.data

import android.util.LruCache
import dev.fujitransfer.core.protocol.metadata.FujiExifSummary
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CameraMedia(cacheDir: File) {
    private val thumbDir = File(cacheDir, "thumb_cache").apply { mkdirs() }
    private val memory = object : LruCache<String, ByteArray>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray): Int = value.size
    }
    private val exifCache = ConcurrentHashMap<String, FujiExifSummary>()

    suspend fun getOrLoadThumbnail(
        key: String,
        loader: suspend () -> ByteArray,
    ): ByteArray {
        memory.get(key)?.let { return it }
        val file = File(thumbDir, sanitize(key) + ".jpg")
        val disk = withContext(Dispatchers.IO) {
            if (file.exists() && file.length() > 4L) file.readBytes() else null
        }
        if (disk != null) {
            memory.put(key, disk)
            return disk
        }
        val loaded = loader()
        memory.put(key, loaded)
        withContext(Dispatchers.IO) {
            runCatching { file.writeBytes(loaded) }
        }
        return loaded
    }

    fun putExif(key: String, summary: FujiExifSummary) {
        exifCache[key] = summary
    }

    fun getExif(key: String): FujiExifSummary? = exifCache[key]

    fun clearDisk() {
        memory.evictAll()
        exifCache.clear()
        thumbDir.listFiles()?.forEach { it.delete() }
    }

    private fun sanitize(key: String): String =
        key.replace(Regex("[^A-Za-z0-9._-]"), "_")
}
