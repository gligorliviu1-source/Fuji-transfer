package dev.fujitransfer.core.protocol.ptp

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import java.io.ByteArrayOutputStream
import java.io.IOException

interface UsbBulkEndpointTransport {
    val maxPacketSize: Int
    suspend fun bulkOut(bytes: ByteArray, offset: Int, length: Int, timeoutMs: Int): Int
    suspend fun bulkIn(buffer: ByteArray, timeoutMs: Int): Int
    fun close()
}

/**
 * Adapts a USB bulk-IN/OUT endpoint pair to [PtpByteTransport], buffering 16 KiB reads
 * and emitting zero-length packets (ZLPs) when an OUT transfer ends on an exact
 * multiple of [UsbBulkEndpointTransport.maxPacketSize].
 */
class UsbBulkPtpTransport(
    private val endpoint: UsbBulkEndpointTransport,
    private val chunkSize: Int = 16 * 1024,
) : PtpByteTransport {
    override val maxTransferBytes: Int = 1024 * 1024
    private val buffer = ByteArrayOutputStream()
    private val readScratch = ByteArray(chunkSize)

    override suspend fun writeAll(bytes: ByteArray, timeoutMs: Int) {
        var offset = 0
        while (offset < bytes.size) {
            val count = minOf(chunkSize, bytes.size - offset)
            val written = try {
                endpoint.bulkOut(bytes, offset, count, timeoutMs)
            } catch (e: IOException) {
                throw ProtocolFailure(FailureReason.USB_IO_FAILED, cause = e)
            }
            if (written <= 0) throw ProtocolFailure(FailureReason.USB_IO_FAILED)
            offset += written
        }
        if (bytes.isNotEmpty() && endpoint.maxPacketSize > 0 && bytes.size % endpoint.maxPacketSize == 0) {
            try {
                endpoint.bulkOut(ByteArray(0), 0, 0, timeoutMs)
            } catch (e: IOException) {
                throw ProtocolFailure(FailureReason.USB_IO_FAILED, cause = e)
            }
        }
    }

    override suspend fun readExact(length: Int, timeoutMs: Int): ByteArray {
        if (length == 0) return ByteArray(0)
        while (buffer.size() < length) {
            val read = try {
                endpoint.bulkIn(readScratch, timeoutMs)
            } catch (e: IOException) {
                throw ProtocolFailure(FailureReason.USB_IO_FAILED, cause = e)
            }
            if (read < 0) throw ProtocolFailure(FailureReason.USB_DETACHED)
            if (read == 0) break
            buffer.write(readScratch, 0, read)
        }
        val current = buffer.toByteArray()
        if (current.size < length) return current
        val result = current.copyOfRange(0, length)
        buffer.reset()
        if (current.size > length) {
            buffer.write(current, length, current.size - length)
        }
        return result
    }

    override fun close() {
        endpoint.close()
    }
}
