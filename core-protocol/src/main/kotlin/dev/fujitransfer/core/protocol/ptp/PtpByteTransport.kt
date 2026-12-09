package dev.fujitransfer.core.protocol.ptp

import java.io.Closeable

interface PtpByteTransport : Closeable {
    val localIpv4: UInt get() = 0u
    val maxTransferBytes: Int get() = 1024 * 1024

    suspend fun writeAll(bytes: ByteArray, timeoutMs: Int)
    suspend fun readExact(length: Int, timeoutMs: Int): ByteArray
}
