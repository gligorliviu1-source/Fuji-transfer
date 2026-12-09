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
        val storagesReply = channel.transact(Op.STORAGE_IDS, timeoutMs = 5_000).checked()
        storageIds = if (storagesReply.bytes.size >= 4) {
            runCatching { decodeStorageIds(storagesReply.bytes) }.getOrDefault(emptyList())
        } else {
            emptyList()
        }
    }

    override suspend fun enumerate(): List<UInt> {
        if (storageIds.size > 1) {
            val map = enumerateByStorage()
            return map.values.flatten().distinct().sorted()
        }
        val reply = channel.transact(
            Op.OBJECT_HANDLES,
            listOf(0xFFFF_FFFFu, 0u, 0u),
            timeoutMs = 10_000,
        ).checked()
        if (reply.bytes.isEmpty()) return emptyList()
        val handles = decodeHandles(reply.bytes).sorted()
        if (storageIds.size == 1) {
            val id = storageIds.first()
            handleStorageMap = handles.associateWith { id }
        }
        return handles
    }

    override suspend fun enumerateByStorage(): Map<UInt, List<UInt>> {
        if (storageIds.isEmpty()) return emptyMap()
        val bySlot = LinkedHashMap<UInt, List<UInt>>()
        val flatMap = LinkedHashMap<UInt, UInt>()
        for (storageId in storageIds) {
            val reply = channel.transact(
                Op.OBJECT_HANDLES,
                listOf(storageId, 0u, 0u),
                timeoutMs = 10_000,
            )
            if (reply.code == PTP_OK && reply.bytes.isNotEmpty()) {
                val handles = decodeHandles(reply.bytes).sorted()
                bySlot[storageId] = handles
                handles.forEach { flatMap[it] = storageId }
            }
        }
        handleStorageMap = flatMap
        return bySlot
    }
}
