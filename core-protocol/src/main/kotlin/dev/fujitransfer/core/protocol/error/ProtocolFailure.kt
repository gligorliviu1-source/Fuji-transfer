package dev.fujitransfer.core.protocol.error

enum class FailureReason(val retryable: Boolean) {
    BLE_PERMISSION_DENIED(false),
    BLE_SCAN_FAILED(true),
    BLE_BOND_REQUIRED(false),
    BLE_GATT_FAILED(true),
    BLE_PROFILE_UNSUPPORTED(false),
    AP_NOT_READY(true),
    WIFI_ASSOCIATION_FAILED(true),
    TCP_CONNECT_FAILED(true),
    TCP_TIMEOUT(true),
    TCP_DISCONNECTED(true),
    USB_PERMISSION_DENIED(false),
    USB_IO_FAILED(true),
    USB_DETACHED(false),
    CAMERA_APPROVAL_TIMEOUT(false),
    PTP_REFUSED(true),
    PTP_BUSY(true),
    PTP_ERROR(false),
    PTP_POLICY_BLOCKED(false),
    GATT_POLICY_BLOCKED(false),
    BAD_PACKET(true),
    DESYNCHRONIZED(true),
    UNSUPPORTED_MEDIA(false),
    ORIGINAL_READ_NOT_PREPARED(false),
    BAD_MEDIA(false),
    STORAGE_FULL(false),
    CHECKSUM_MISMATCH(true),
    CANCELLED(false),
}

class ProtocolFailure(
    val reason: FailureReason,
    val ptpCode: Int? = null,
    override val message: String = reason.name,
    cause: Throwable? = null,
) : Exception(message, cause)
