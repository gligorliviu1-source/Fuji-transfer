package dev.fujitransfer.core.protocol

import dev.fujitransfer.core.protocol.ble.BleAdvertisement
import dev.fujitransfer.core.protocol.ble.BleAdvertisementParser
import dev.fujitransfer.core.protocol.ble.BleProfileKind
import dev.fujitransfer.core.protocol.ble.FujiBleWorkflow
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class BleWorkflowAndAdvTests {
    @Test
    fun `parses basic pairing and standby manufacturer payloads`() {
        val pairing = BleAdvertisementParser.parseManufacturerData(byteArrayOf(0x02, 0x11, 0x22, 0x33, 0x44))
        val basic = assertIs<BleAdvertisement.Basic>(pairing)
        assertEquals(BleProfileKind.BASIC, basic.profileKind)
        assertContentEquals(byteArrayOf(0x11, 0x22, 0x33, 0x44), basic.pairingToken)
        assertFalse(basic.isStandby)

        val standby = BleAdvertisementParser.parseManufacturerData(byteArrayOf(0x02, 0x11, 0x22, 0x33, 0x44, 0x01))
        val standbyBasic = assertIs<BleAdvertisement.Basic>(standby)
        assertTrue(standbyBasic.isStandby)
    }

    @Test
    fun `parses secure firmware manufacturer payload`() {
        val adv = BleAdvertisementParser.parseManufacturerData(
            byteArrayOf(0x01) + "X100V\u0000".toByteArray(Charsets.US_ASCII),
        )
        val secure = assertIs<BleAdvertisement.Secure>(adv)
        assertEquals(BleProfileKind.SECURE, secure.profileKind)
        assertEquals("X100V", secure.bodyTag)
    }

    @Test
    fun `basic register and wake retries busy AP launch and yields open credentials`() = runTest {
        val token = byteArrayOf(0x12, 0x34, 0x56, 0x78)
        val gatt = FakeGattTransport(secure = false, apBusyResponsesBeforeReady = 2)
        val workflow = FujiBleWorkflow(gatt, basicToken = token)

        workflow.register()
        val creds = workflow.wake()
        assertEquals("FUJIFILM-X100VI-1234", creds.ssid)
        assertNull(creds.passphrase)
        assertFalse(creds.hidden)
        assertEquals("aa:bb:cc:11:22:33", creds.bssid)
    }

    @Test
    fun `secure register echoes status with 0x20 and wake returns hidden WPA2 credentials`() = runTest {
        val gatt = FakeGattTransport(secure = true, apBusyResponsesBeforeReady = 1)
        val workflow = FujiBleWorkflow(gatt)

        workflow.register()
        assertTrue(workflow.secure)
        val creds = workflow.wake()
        assertTrue(creds.hidden)
        assertEquals(20, creds.passphrase?.length)
    }
}
