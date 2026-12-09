package dev.fujitransfer.core.protocol

import dev.fujitransfer.core.protocol.ble.FujiGatt
import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.firewall.ReadOnlyGattFirewall
import dev.fujitransfer.core.protocol.firewall.ReadOnlyPtpFirewall
import dev.fujitransfer.core.protocol.ptp.Op
import dev.fujitransfer.core.protocol.ptp.Prop
import dev.fujitransfer.core.protocol.ptp.u16Bytes
import dev.fujitransfer.core.protocol.ptp.u32Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class FirewallSecurityTests {
    @Test
    fun `ptp firewall blocks DeleteObject FormatStore and SendObject`() {
        val firewall = ReadOnlyPtpFirewall()
        assertFalse(firewall.checkOperation(0x100B, listOf(1u), null)) // DeleteObject
        assertFalse(firewall.checkOperation(0x100F, listOf(0x0001_0001u), null)) // FormatStore
        assertFalse(firewall.checkOperation(0x100C, listOf(0u, 0u), ByteArray(10))) // SendObjectInfo
        assertFalse(firewall.checkOperation(0x100D, emptyList(), ByteArray(10))) // SendObject
        assertFalse(firewall.checkOperation(0x1016, listOf(0xD192u), u16Bytes(11))) // Arbitrary slot write
    }

    @Test
    fun `ptp firewall requires exact DF28 read-and-echo`() {
        val firewall = ReadOnlyPtpFirewall()
        // Without prior read -> blocked
        assertFalse(firewall.checkOperation(Op.SET_PROP, listOf(Prop.VIEW_VERSION), u32Bytes(2u)))
        // After reading DF28 = 2 -> exact echo allowed, mismatched payload blocked
        firewall.recordPropertyRead(Prop.VIEW_VERSION, u32Bytes(2u))
        assertTrue(firewall.checkOperation(Op.SET_PROP, listOf(Prop.VIEW_VERSION), u32Bytes(2u)))
        assertFalse(firewall.checkOperation(Op.SET_PROP, listOf(Prop.VIEW_VERSION), u32Bytes(3u)))
    }

    @Test
    fun `gatt firewall blocks non-viewing launch and arbitrary characteristics`() = runTest {
        val token = byteArrayOf(1, 2, 3, 4)
        val gatt = FakeGattTransport(secure = false)
        val fw = ReadOnlyGattFirewall(gatt, token)

        assertFailsWith<ProtocolFailure> {
            fw.write(FujiGatt.LAUNCH, u16Bytes(4)) // remote capture blocked
        }.also { assertEquals(FailureReason.GATT_POLICY_BLOCKED, it.reason) }

        assertFailsWith<ProtocolFailure> {
            fw.write(FujiGatt.PAIR_TOKEN, byteArrayOf(9, 9, 9, 9)) // wrong token
        }.also { assertEquals(FailureReason.GATT_POLICY_BLOCKED, it.reason) }

        fw.write(FujiGatt.PAIR_TOKEN, token)
        fw.write(FujiGatt.LAUNCH, u16Bytes(3))
    }

    @Test
    fun `gatt firewall enforces status read-and-echo with 0x20 on secure firmware`() = runTest {
        val gatt = FakeGattTransport(secure = true, statusValue = byteArrayOf(0x07, 0x96.toByte(), 0x00, 0x00))
        val fw = ReadOnlyGattFirewall(gatt)

        // Writing without prior read must fail
        assertFailsWith<ProtocolFailure> {
            fw.write(FujiGatt.STATUS, byteArrayOf(0x07, 0x96.toByte(), 0x00, 0x20))
        }

        val read = fw.read(FujiGatt.STATUS)
        val bad = read.copyOf().apply { this[0] = 0x00; this[3] = 0x20 }
        assertFailsWith<ProtocolFailure> { fw.write(FujiGatt.STATUS, bad) }

        val good = read.copyOf().apply { this[3] = 0x20 }
        fw.write(FujiGatt.STATUS, good)
    }
}
