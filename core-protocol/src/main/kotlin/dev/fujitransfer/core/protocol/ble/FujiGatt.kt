package dev.fujitransfer.core.protocol.ble

import java.util.UUID

enum class BleProfileKind {
    BASIC,
    SECURE,
}

sealed class BleAdvertisement {
    abstract val profileKind: BleProfileKind

    data class Basic(
        val pairingToken: ByteArray,
        val isStandby: Boolean,
    ) : BleAdvertisement() {
        override val profileKind: BleProfileKind = BleProfileKind.BASIC
    }

    data class Secure(
        val bodyTag: String,
    ) : BleAdvertisement() {
        override val profileKind: BleProfileKind = BleProfileKind.SECURE
    }
}

object BleAdvertisementParser {
    /**
     * Parses Fujifilm manufacturer specific data (company ID 0x04D8):
     * - `02 <4-byte key>` or `02 <4-byte key> <standby-byte>`: Legacy Basic profile (pre-2025 firmware)
     * - `01 <ascii tag...>`: Secure profile (fw 1.30+ / 4.30+ LE bonding)
     */
    fun parseManufacturerData(payload: ByteArray): BleAdvertisement? {
        if (payload.isEmpty()) return null
        return when (payload[0].toInt() and 0xFF) {
            0x02 -> {
                if (payload.size < 5) return null
                val token = payload.copyOfRange(1, 5)
                BleAdvertisement.Basic(
                    pairingToken = token,
                    isStandby = payload.size >= 6,
                )
            }
            0x01 -> {
                val end = payload.indexOf(0).let { if (it < 0) payload.size else it }
                val tag = if (end > 1) String(payload, 1, end - 1, Charsets.US_ASCII) else ""
                BleAdvertisement.Secure(bodyTag = tag)
            }
            else -> null
        }
    }
}

object FujiGatt {
    const val MANUFACTURER_ID = 0x04D8

    val BASIC_PAIR_SERVICE: UUID = UUID.fromString("91f1de68-dff6-466e-8b65-ff13b0f16fb8")
    val SECURE_PAIR_SERVICE: UUID = UUID.fromString("123d8f06-62a1-4935-9322-833c531ee225")
    val SECURE_BOND_SERVICE: UUID = UUID.fromString("804daa8e-3c3d-43e1-9621-835393793965")
    val FILE_SERVICE: UUID = UUID.fromString("af854c2e-b214-458e-97e2-912c4ecf2cb8")
    val STANDBY_SERVICE: UUID = UUID.fromString("731893f9-2691-4b88-8b2f-7e3a20904253")

    val STATUS: UUID = UUID.fromString("f557d96b-8284-4667-8793-b971c1deca2a")
    val PAIR_TOKEN: UUID = UUID.fromString("aba356eb-9633-4e60-b73f-f52516dbd671")
    val CLIENT_NAME: UUID = UUID.fromString("85b9163e-62d1-49ff-a6f5-054b4630d4a1")
    val AP_STATE: UUID = UUID.fromString("a68e3f66-0fcc-4395-8d4c-aa980b5877fa")
    val LAUNCH: UUID = UUID.fromString("600655e6-3637-42f1-8fb2-44efc5c63b13")
    val SSID: UUID = UUID.fromString("bf6dc9cf-3606-4ec9-a4c8-d77576e93ea4")
    val PASSWORD: UUID = UUID.fromString("e809256a-915c-4967-92e8-53b7d4cad213")
    val AP_ADDRESS: UUID = UUID.fromString("49a12959-dfaa-4eb2-89ce-62548ad948f3")

    // Observed across X-T30 III & X100VI/X-T5 tables
    val TRANSFER_STATE: UUID = UUID.fromString("bd17ba04-b76b-4892-a545-b73ba1f74dae")
    val FILE_TX_STATE: UUID = UUID.fromString("2e27ed9f-5506-41cd-ba48-dac06669ad95")
    val TIME_SYNC_REQUEST: UUID = UUID.fromString("f9150137-5d40-4801-a8dc-f7fc5b01da50")
    val LOCATION_REQUEST: UUID = UUID.fromString("ad06c7b7-f41a-46f4-a29a-712055319122")
    val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    internal fun canSubscribe(characteristic: UUID): Boolean = when (characteristic) {
        AP_STATE, TRANSFER_STATE, FILE_TX_STATE, TIME_SYNC_REQUEST, LOCATION_REQUEST -> true
        else -> false
    }
}
