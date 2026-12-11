package dev.fujitransfer.core.protocol.ptp

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.firewall.ReadOnlyPtpFirewall
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.TimeSource

class PtpChannel(
    private val transport: PtpByteTransport,
    private val clock: TimeSource = TimeSource.Monotonic,
    private val firewall: ReadOnlyPtpFirewall = ReadOnlyPtpFirewall(),
) {
    private var nextTxId: UInt = 0u
    var lastTxId: UInt = 0u
        private set

    private var lastActivity = clock.markNow()

    var desynchronized: Boolean = false
        private set

    val idleMs: Long
        get() = lastActivity.elapsedNow().inWholeMilliseconds

    fun resetTransactions(startAt: UInt = 0u) {
        nextTxId = startAt
        firewall.resetSessionState()
    }

    suspend fun transact(
        opcode: Int,
        params: List<UInt> = emptyList(),
        outboundData: ByteArray? = null,
        timeoutMs: Int = 10_000,
    ): PtpReply {
        if (desynchronized) throw ProtocolFailure(FailureReason.DESYNCHRONIZED)
        require(params.size <= 5) { "PTP supports at most 5 parameters" }
        firewall.enforce(opcode, params, outboundData)

            val txId = nextTxId
        lastTxId = txId
        nextTxId += 1u

        val packet = buildOutboundPacket(opcode, txId, params, outboundData)
        return try {
            transport.writeAll(packet, timeoutMs)
            val reply = readResponse(opcode, txId, timeoutMs)
            lastActivity = clock.markNow()
            if (opcode == Op.GET_PROP && reply.code == PTP_OK && params.isNotEmpty()) {
                firewall.recordPropertyRead(params[0], reply.bytes)
            }
            reply
        } catch (failure: ProtocolFailure) {
            if (failure.reason != FailureReason.PTP_ERROR && failure.reason != FailureReason.PTP_BUSY) {
                desynchronized = true
            }
            throw failure
        } catch (timeout: SocketTimeoutException) {
            desynchronized = true
            throw ProtocolFailure(FailureReason.TCP_TIMEOUT, cause = timeout)
        } catch (io: IOException) {
            desynchronized = true
            throw ProtocolFailure(FailureReason.TCP_DISCONNECTED, cause = io)
        }
    }

    private fun buildOutboundPacket(
        opcode: Int,
        txId: UInt,
        params: List<UInt>,
        outboundData: ByteArray?,
    ): ByteArray {
        val cmdLen = 12 + params.size * 4
        val dataLen = if (outboundData != null) 12 + outboundData.size else 0
        val buf = leBuffer(cmdLen + dataLen)
        buf.putInt(cmdLen)
        buf.putShort(TYPE_COMMAND.toShort())
        buf.putShort(opcode.toShort())
        buf.putInt(txId.toInt())
        for (p in params) buf.putInt(p.toInt())
        if (outboundData != null) {
            buf.putInt(dataLen)
            buf.putShort(TYPE_DATA.toShort())
            buf.putShort(opcode.toShort())
            buf.putInt(txId.toInt())
            buf.put(outboundData)
        }
        return buf.array()
    }

    private suspend fun readResponse(expectedOp: Int, expectedTx: UInt, timeoutMs: Int): PtpReply {
        var payload = ByteArray(0)
        while (true) {
            val header = transport.readExact(12, timeoutMs)
            if (header.isEmpty()) {
                throw ProtocolFailure(
                    FailureReason.TCP_DISCONNECTED,
                    message = "Camera closed connection awaiting 0x${expectedOp.toString(16)}",
                )
            }
            if (header.size == 8 && header.u32(0) == 8u && header.u32(4) == 0xFFFF_FFFFu) {
                throw ProtocolFailure(
                    FailureReason.TCP_DISCONNECTED,
                    message = "Camera sent PTP/IP close frame awaiting 0x${expectedOp.toString(16)}",
                )
            }
            if (header.size != 12) {
                throw ProtocolFailure(
                    FailureReason.BAD_PACKET,
                    message = "Truncated PTP header (${header.size}/12) for 0x${expectedOp.toString(16)}",
                )
            }
            val length = header.u32(0).toLong()
            val type = header.u16(4)
            val code = header.u16(6)
            val txId = header.u32(8)

            if (length < 12L || length > 12L + MAX_PACKET_DATA) {
                throw ProtocolFailure(
                    FailureReason.BAD_PACKET,
                    message = "Invalid PTP length=$length type=$type op=0x${expectedOp.toString(16)}",
                )
            }
            val bodyLen = (length - 12L).toInt()
            val body = if (bodyLen > 0) {
                transport.readExact(bodyLen, timeoutMs).also {
                    if (it.size != bodyLen) {
                        throw ProtocolFailure(
                            FailureReason.BAD_PACKET,
                            message = "Truncated PTP body (${it.size}/$bodyLen) for 0x${expectedOp.toString(16)}",
                        )
                    }
                }
            } else {
                ByteArray(0)
            }

            if (type == TYPE_EVENT) {
                continue
            }
            if (txId != expectedTx) {
                throw ProtocolFailure(
                    FailureReason.DESYNCHRONIZED,
                    message = "Transaction ID mismatch: expected $expectedTx, got $txId",
                )
            }
            when (type) {
                TYPE_DATA -> {
                    if (code != expectedOp) {
                        throw ProtocolFailure(
                            FailureReason.DESYNCHRONIZED,
                            message = "Data opcode mismatch: expected 0x${expectedOp.toString(16)}, got 0x${code.toString(16)}",
                        )
                    }
                    payload = body
                }
                TYPE_RESPONSE -> {
                    if (body.size % 4 != 0 || body.size > 20) {
                        throw ProtocolFailure(
                            FailureReason.BAD_PACKET,
                            message = "Invalid response param size=${body.size} op=0x${expectedOp.toString(16)}",
                        )
                    }
                    val params = List(body.size / 4) { i -> body.u32(i * 4) }
                    return PtpReply(code = code, params = params, bytes = payload)
                }
                else -> throw ProtocolFailure(
                    FailureReason.BAD_PACKET,
                    message = "Unknown PTP container type=$type op=0x${expectedOp.toString(16)}",
                )
            }
        }
    }

    companion object {
        const val TYPE_COMMAND = 1
        const val TYPE_DATA = 2
        const val TYPE_RESPONSE = 3
        const val TYPE_EVENT = 4
    }
}
