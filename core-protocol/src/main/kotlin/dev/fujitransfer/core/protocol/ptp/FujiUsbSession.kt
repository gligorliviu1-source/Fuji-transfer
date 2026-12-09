package dev.fujitransfer.core.protocol.ptp

import dev.fujitransfer.core.protocol.profile.CameraCapabilityProfile
import kotlin.time.TimeSource

class FujiUsbSession(
    transport: PtpByteTransport,
    profile: CameraCapabilityProfile = CameraCapabilityProfile(),
    clock: TimeSource = TimeSource.Monotonic,
) : FujiCardSession(transport, profile, wifi = false, clock = clock) {

    override suspend fun setup() {
        openOnWire(transactionStart = 0u)
        channel.transact(Op.STORAGE_IDS, timeoutMs = 5_000).checked()
    }

    override suspend fun enumerate(): List<UInt> {
        val reply = channel.transact(
            Op.OBJECT_HANDLES,
            listOf(0xFFFF_FFFFu, 0u, 0u),
            timeoutMs = 10_000,
        ).checked()
        if (reply.bytes.isEmpty()) return emptyList()
        return decodeHandles(reply.bytes).sorted()
    }
}
