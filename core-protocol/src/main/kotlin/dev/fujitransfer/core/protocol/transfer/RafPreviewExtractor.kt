package dev.fujitransfer.core.protocol.transfer

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure

data class RafPreviewLocation(
    val offset: Long,
    val length: Int,
)

/**
 * Extracts the embedded JPEG offset and length from a Fujifilm RAF header.
 * Offsets 84 and 88 store big-endian u32 JPEG offset and JPEG length respectively.
 */
object RafPreviewExtractor {
    private val RAF_MAGIC = "FUJIFILMCCD-RAW ".toByteArray(Charsets.US_ASCII)

    fun parsePreviewLocation(rafHeader: ByteArray): RafPreviewLocation {
        if (rafHeader.size < 92 || !rafHeader.copyOfRange(0, 16).contentEquals(RAF_MAGIC)) {
            throw ProtocolFailure(FailureReason.BAD_MEDIA, message = "Invalid RAF header")
        }
        val offset = u32BE(rafHeader, 84)
        val length = u32BE(rafHeader, 88)
        if (offset < 92L || length <= 0L || length > 32L * 1024L * 1024L) {
            throw ProtocolFailure(FailureReason.BAD_MEDIA, message = "Invalid RAF preview span")
        }
        return RafPreviewLocation(offset = offset, length = length.toInt())
    }

    private fun u32BE(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xFFL) shl 24) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 8) or
            (bytes[offset + 3].toLong() and 0xFFL)
}
