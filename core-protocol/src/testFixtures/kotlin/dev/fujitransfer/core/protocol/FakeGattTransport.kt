package dev.fujitransfer.core.protocol

import dev.fujitransfer.core.protocol.ble.FujiGatt
import dev.fujitransfer.core.protocol.ble.GattSubscription
import dev.fujitransfer.core.protocol.ble.GattTransport
import dev.fujitransfer.core.protocol.ptp.u16Bytes
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

class FakeGattTransport(
    val secure: Boolean = false,
    var ssid: String = "FUJIFILM-X100VI-1234",
    var password: String? = if (secure) "12345678901234567890" else null,
    var bssid: ByteArray? = byteArrayOf(0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0x11, 0x22, 0x33),
    var statusValue: ByteArray = byteArrayOf(0x07, 0x96.toByte(), 0x00, 0x00),
    var apBusyResponsesBeforeReady: Int = 1,
    var failNextWriteWithIo: Boolean = false,
) : GattTransport {
    val writes = mutableListOf<Pair<UUID, ByteArray>>()
    val subscriptions = mutableMapOf<UUID, GattSubscription>()
    var discovered = false
    var closed = false
    var requestedMtu = 23

    private val indications = ConcurrentHashMap<UUID, Channel<ByteArray>>()

    private val characteristics: MutableMap<UUID, GattSubscription?> = mutableMapOf(
        FujiGatt.CLIENT_NAME to null,
        FujiGatt.SSID to null,
        FujiGatt.AP_STATE to GattSubscription.INDICATION,
        FujiGatt.LAUNCH to null,
        FujiGatt.TRANSFER_STATE to GattSubscription.NOTIFICATION,
        FujiGatt.TIME_SYNC_REQUEST to GattSubscription.NOTIFICATION,
        FujiGatt.LOCATION_REQUEST to GattSubscription.NOTIFICATION,
    ).apply {
        if (secure) {
            put(FujiGatt.STATUS, null)
            put(FujiGatt.PASSWORD, null)
        } else {
            put(FujiGatt.PAIR_TOKEN, null)
        }
        if (bssid != null) put(FujiGatt.AP_ADDRESS, null)
    }

    override suspend fun discoverServices() {
        discovered = true
    }

    override suspend fun requestMtu(mtu: Int) {
        requestedMtu = mtu
    }

    override fun has(characteristic: UUID): Boolean = characteristic in characteristics

    override fun subscriptionMode(characteristic: UUID): GattSubscription? = characteristics[characteristic]

    override suspend fun read(characteristic: UUID): ByteArray = when (characteristic) {
        FujiGatt.STATUS -> statusValue.copyOf()
        FujiGatt.SSID -> ssid.toByteArray(Charsets.UTF_8)
        FujiGatt.PASSWORD -> (password ?: "").toByteArray(Charsets.UTF_8)
        FujiGatt.AP_ADDRESS -> bssid ?: ByteArray(0)
        else -> throw IOException("Characteristic $characteristic not readable")
    }

    override suspend fun write(characteristic: UUID, value: ByteArray) {
        if (failNextWriteWithIo) {
            failNextWriteWithIo = false
            throw IOException("Simulated BLE link drop")
        }
        writes.add(characteristic to value.copyOf())
        if (characteristic == FujiGatt.LAUNCH) {
            val ch = indications.getOrPut(FujiGatt.AP_STATE) { Channel(Channel.UNLIMITED) }
            if (apBusyResponsesBeforeReady > 0) {
                apBusyResponsesBeforeReady--
                ch.trySend(u16Bytes(0x8000))
            } else {
                ch.trySend(u16Bytes(0x8001))
            }
        }
    }

    override suspend fun subscribe(characteristic: UUID, mode: GattSubscription) {
        subscriptions[characteristic] = mode
    }

    override fun drain(characteristic: UUID) {
        val ch = indications[characteristic] ?: return
        while (ch.tryReceive().isSuccess) {
            // drain queued items
        }
    }

    override suspend fun nextIndication(characteristic: UUID, timeoutMs: Long): ByteArray? {
        val ch = indications.getOrPut(characteristic) { Channel(Channel.UNLIMITED) }
        return withTimeoutOrNull(timeoutMs) { ch.receive() }
    }

    override fun close() {
        closed = true
    }
}
