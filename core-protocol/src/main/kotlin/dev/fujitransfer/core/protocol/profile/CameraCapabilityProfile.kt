package dev.fujitransfer.core.protocol.profile

import dev.fujitransfer.core.protocol.ptp.MediaKind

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
) {
    fun supportsWifiOriginal(kind: MediaKind): Boolean = kind in wifiOriginalKinds
    fun supportsUsbOriginal(kind: MediaKind): Boolean = kind in usbOriginalKinds
}
