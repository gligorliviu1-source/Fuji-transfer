package dev.fujitransfer.core.protocol.profile

import dev.fujitransfer.core.protocol.ptp.MediaKind
import dev.fujitransfer.core.protocol.ptp.PtpDeviceInfo

enum class LegacyWifiStrategy(val label: String) {
    AUTO("Auto"),
    MODE_2_BUMP("M2+FF"),
    MODE_3("M3"),
    MODE_4("M4"),
    MODE_5_REMOTE("M5 Rem"),
    MODE_6("M6"),
}

data class CameraCapabilityProfile(
    val wifiOriginalKinds: Set<MediaKind> = setOf(MediaKind.JPEG, MediaKind.HEIF, MediaKind.RAF),
    val usbOriginalKinds: Set<MediaKind> = setOf(
        MediaKind.JPEG,
        MediaKind.RAF,
        MediaKind.MOV,
        MediaKind.MP4,
        MediaKind.HEIF,
    ),
    val wifiResizedPreview: Boolean = true,
    val wifiPartialChunkBytes: Int = 1024 * 1024,
    val usbPartialChunkBytes: Int = 1024 * 1024,
    val usbHighResJpegLimitBytes: Long = 32L * 1024L * 1024L,
    val disableObjectProps: Boolean = false,
    val legacyWifiGallery: Boolean = false,
    val legacyWifiStrategy: LegacyWifiStrategy = LegacyWifiStrategy.AUTO,
) {
    fun supportsWifiOriginal(kind: MediaKind): Boolean = kind in wifiOriginalKinds
    fun supportsUsbOriginal(kind: MediaKind): Boolean = kind in usbOriginalKinds
}

object CameraModelRegistry {
    private val LEGACY_WIFI_MODELS = setOf(
        "X-T2", "X-T20", "X-T100", "X-E3", "X-PRO2", "X100F",
        "X-A3", "X-A5", "X-A10", "X-A20", "X-H1", "GFX 50S", "GFX 50R",
    )

    fun resolve(deviceInfo: PtpDeviceInfo?, base: CameraCapabilityProfile): CameraCapabilityProfile {
        val model = deviceInfo?.model?.trim()?.uppercase().orEmpty()
        if (model.isEmpty()) return base
        var updated = base
        if (model.contains("X-E5")) {
            updated = updated.copy(disableObjectProps = true)
        }
        if (LEGACY_WIFI_MODELS.any { model.contains(it) }) {
            updated = updated.copy(
                legacyWifiGallery = true,
                wifiOriginalKinds = setOf(MediaKind.JPEG, MediaKind.HEIF),
            )
        }
        return updated
    }
}
