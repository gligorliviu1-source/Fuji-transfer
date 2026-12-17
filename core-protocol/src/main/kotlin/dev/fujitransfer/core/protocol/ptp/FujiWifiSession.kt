package dev.fujitransfer.core.protocol.ptp

import dev.fujitransfer.core.protocol.ble.FujiBleWorkflow
import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.profile.CameraCapabilityProfile
import dev.fujitransfer.core.protocol.profile.LegacyWifiStrategy
import dev.fujitransfer.core.protocol.transfer.MediaValidation
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class FujiWifiSession(
    transport: PtpByteTransport,
    profile: CameraCapabilityProfile = CameraCapabilityProfile(),
    private val clientName: String = FujiBleWorkflow.CLIENT_NAME,
    clock: TimeSource = TimeSource.Monotonic,
    private val reopenTransport: (suspend () -> PtpByteTransport)? = null,
    private val onTrace: (String) -> Unit = {},
    private val openAuxTransport: (suspend (Int) -> PtpByteTransport)? = null,
) : FujiCardSession(transport, profile, wifi = true, clock = clock) {
    private enum class Mode { UNKNOWN, CATALOG, ORIGINAL, PREVIEW }

    private var mode = Mode.UNKNOWN
    private var preparedHandles = emptySet<UInt>()
    private var legacyEventObjectCount: Int? = null
    private var ackCameraName: String? = null
    private val auxTransports = mutableListOf<PtpByteTransport>()
    private val auxJobs = mutableListOf<Job>()
    internal var runHeartbeat: suspend (suspend () -> Unit) -> Unit = { command -> command() }

    override suspend fun setup() {
        val strategy = profile.legacyWifiStrategy
        exchangeInit()
        delay(50)
        onTrace("open_session")
        openOnWire(transactionStart = 1u, fetchDeviceInfo = (strategy == LegacyWifiStrategy.AUTO))
        if (deviceInfo == null && !ackCameraName.isNullOrBlank()) {
            deviceInfo = PtpDeviceInfo("FUJIFILM", ackCameraName!!, "", "")
        }
        onTrace("device=${deviceInfo?.model ?: "unknown"} fw=${deviceInfo?.deviceVersion ?: "unknown"}")
        waitForApproval()
        onTrace("approval_ok")

        if (strategy != LegacyWifiStrategy.AUTO) {
            setupLegacyStrategy(strategy)
            return
        }

        for (prop in listOf(Prop.VERSION_DF22, Prop.VERSION_DF25, Prop.VERSION_DF21, Prop.VERSION_DF24)) {
            val r = channel.transact(Op.GET_PROP, listOf(prop))
            onTrace("get_0x${prop.toString(16)}=code=0x${r.code.toString(16)},hex=${r.bytes.toHex()}")
        }

        // Probe DF28 BEFORE setting DF01: newer XApp bodies return a 1..4 byte u32;
        // older Camera Remote bodies (e.g. X-T2) return 0 bytes or 0x200A.
        val df28Reply = channel.transact(Op.GET_PROP, listOf(Prop.VIEW_VERSION))
        onTrace("get_df28=code=0x${df28Reply.code.toString(16)},hex=${df28Reply.bytes.toHex()}")
        val hasViewVersion = df28Reply.code == PTP_OK && df28Reply.bytes.size in 1..4

        if (!hasViewVersion) {
            profile = profile.copy(
                legacyWifiGallery = true,
                disableObjectProps = true,
                wifiOriginalKinds = setOf(MediaKind.JPEG, MediaKind.HEIF),
            )
            objectPropsDisabled = true
            set(Prop.CLIENT_STATE, 2)
            onTrace("set_df01_2=ok")
            echoProps(listOf(Prop.VERSION_DF21, Prop.VERSION_DF22))
        } else {
            val stateReply = channel.transact(Op.SET_PROP, listOf(Prop.CLIENT_STATE), u16Bytes(20))
            onTrace("set_df01_20=0x${stateReply.code.toString(16)}")
            if (stateReply.code != PTP_OK) {
                set(Prop.CLIENT_STATE, 2)
                onTrace("set_df01_2=ok")
            }
            setProperty(Prop.VIEW_VERSION) { df28Reply.bytes }
            onTrace("set_df28=ok")
        }

        enterCatalog()
        onTrace("enter_catalog=ok")

        val storagesReply = channel.transact(Op.STORAGE_IDS)
        onTrace("storage_ids=0x${storagesReply.code.toString(16)},len=${storagesReply.bytes.size},hex=${storagesReply.bytes.toHex()}")
        if (storagesReply.code == PTP_OK && storagesReply.bytes.size >= 4) {
            storageIds = runCatching { decodeStorageIds(storagesReply.bytes) }.getOrDefault(emptyList())
        }

        if (!profile.legacyWifiGallery) {
            val extensionHandle = listOf(0x1000_0001u)
            val extensionInfo = transactReady(Op.FUJI_UNKNOWN_9054, extensionHandle, maxWaitMs = 1_000)
            transactReady(Op.FUJI_UNKNOWN_9055, extensionHandle, maxWaitMs = 500)
            val searchMode = transactReady(Op.FUJI_UNKNOWN_9050, emptyList(), maxWaitMs = 8_000)
            if (searchMode.code == PTP_OK && extensionInfo.code != PTP_OK) {
                transactReady(Op.FUJI_UNKNOWN_9054, extensionHandle, maxWaitMs = 1_000)
                transactReady(Op.FUJI_UNKNOWN_9055, extensionHandle, maxWaitMs = 500)
            }
            val d22b = channel.transact(Op.GET_PROP, listOf(Prop.UNKNOWN_D22B))
            onTrace("get_d22b=0x${d22b.code.toString(16)}")
            val r9053 = transactReady(Op.FUJI_UNKNOWN_9053, listOf(0u, 30_000u), maxWaitMs = 3_000)
            onTrace("9053=0x${r9053.code.toString(16)}")
        }
        onTrace("setup_complete")
    }

    private suspend fun setupLegacyStrategy(strategy: LegacyWifiStrategy) {
        profile = profile.copy(
            legacyWifiGallery = true,
            disableObjectProps = true,
            wifiOriginalKinds = setOf(MediaKind.JPEG, MediaKind.HEIF),
        )
        objectPropsDisabled = true

        when (strategy) {
            LegacyWifiStrategy.MODE_3 -> {
                val r = channel.transact(Op.SET_PROP, listOf(Prop.CLIENT_STATE), u16Bytes(3), timeoutMs = 10_000)
                onTrace("direct_df01_3=0x${r.code.toString(16)}")
                echoProps(listOf(Prop.VERSION_DF21, Prop.VERSION_DF22, Prop.VERSION_DF24, Prop.VERSION_DF25))
            }
            LegacyWifiStrategy.MODE_4 -> {
                val r = channel.transact(Op.SET_PROP, listOf(Prop.CLIENT_STATE), u16Bytes(3), timeoutMs = 10_000)
                onTrace("direct_df01_3=0x${r.code.toString(16)}")
                bumpLegacyVersions()
            }
            LegacyWifiStrategy.MODE_5_REMOTE -> {
                runRemoteHandshake(keepAuxOpenForSwitch = true)
            }
            LegacyWifiStrategy.MODE_2_BUMP -> {
                runRemoteHandshake(keepAuxOpenForSwitch = false)
            }
            LegacyWifiStrategy.MODE_6 -> {
                val r = channel.transact(Op.SET_PROP, listOf(Prop.CLIENT_STATE), u16Bytes(6), timeoutMs = 10_000)
                onTrace("direct_df01_6=0x${r.code.toString(16)}")
                echoProps(listOf(Prop.VERSION_DF21, Prop.VERSION_DF22, Prop.VERSION_DF24, Prop.VERSION_DF25))
            }
            LegacyWifiStrategy.AUTO -> Unit
        }

        val compReply = channel.transact(Op.SET_PROP, listOf(Prop.COMPRESSION), u16Bytes(0), timeoutMs = 3_000)
        onTrace("set_d226_0=0x${compReply.code.toString(16)}")
        val realReply = channel.transact(Op.SET_PROP, listOf(Prop.REAL_SIZE), u16Bytes(0), timeoutMs = 3_000)
        onTrace("set_d227_0=0x${realReply.code.toString(16)}")
        mode = Mode.CATALOG

        val storagesReply = channel.transact(Op.STORAGE_IDS, timeoutMs = 5_000)
        onTrace("storage_ids=0x${storagesReply.code.toString(16)},len=${storagesReply.bytes.size},hex=${storagesReply.bytes.toHex()}")
        if (storagesReply.code == PTP_OK && storagesReply.bytes.size >= 4) {
            storageIds = runCatching { decodeStorageIds(storagesReply.bytes) }.getOrDefault(emptyList())
        }

        if (storageIds.isNotEmpty()) {
            val extHandle = listOf(storageIds.first())
            val r9054 = runCatching { transactReady(Op.FUJI_UNKNOWN_9054, extHandle, maxWaitMs = 1_500) }.getOrNull()
            onTrace("9054=0x${r9054?.code?.toString(16) ?: "timeout"}")
            val r9055 = runCatching { transactReady(Op.FUJI_UNKNOWN_9055, extHandle, maxWaitMs = 1_500) }.getOrNull()
            onTrace("9055=0x${r9055?.code?.toString(16) ?: "timeout"}")
            val r9050 = runCatching { transactReady(Op.FUJI_UNKNOWN_9050, emptyList(), maxWaitMs = 2_000) }.getOrNull()
            onTrace("9050=0x${r9050?.code?.toString(16) ?: "timeout"}")
            val d22b = runCatching { channel.transact(Op.GET_PROP, listOf(Prop.UNKNOWN_D22B), timeoutMs = 2_000) }.getOrNull()
            onTrace("get_d22b=0x${d22b?.code?.toString(16) ?: "timeout"},hex=${d22b?.bytes?.toHex().orEmpty()}")
            val r9053 = runCatching { transactReady(Op.FUJI_UNKNOWN_9053, listOf(0u, 30_000u), maxWaitMs = 2_000) }.getOrNull()
            onTrace("9053=0x${r9053?.code?.toString(16) ?: "timeout"}")
        }
        onTrace("setup_complete")
    }

    private suspend fun bumpLegacyVersions() {
        for (prop in listOf(Prop.VERSION_DF21, Prop.VERSION_DF22, Prop.VERSION_DF24, Prop.VERSION_DF25)) {
            val readReply = channel.transact(Op.GET_PROP, listOf(prop), timeoutMs = 5_000)
            if (readReply.code == PTP_OK && readReply.bytes.size == 4) {
                val cur = readReply.bytes.u32(0)
                val next = if (prop == Prop.VERSION_DF24) (cur and 0xFFFF_0000u) or 0x0000_00FFu else 0x0000_00FFu
                val setReply = channel.transact(Op.SET_PROP, listOf(prop), u32Bytes(next), timeoutMs = 5_000)
                onTrace("bump_0x${prop.toString(16)}=${next.toString(16)}->0x${setReply.code.toString(16)}")
            }
        }
    }

    private suspend fun runRemoteHandshake(keepAuxOpenForSwitch: Boolean) = coroutineScope {
        val aux = openAuxTransport ?: return@coroutineScope
        val remoteReply = channel.transact(Op.SET_PROP, listOf(Prop.CLIENT_STATE), u16Bytes(5), timeoutMs = 30_000)
        onTrace("set_df01_5=0x${remoteReply.code.toString(16)}")

        if (remoteReply.code == PTP_OK) {
            echoProps(listOf(Prop.VERSION_DF24))
            val info902b = channel.transact(Op.FUJI_REMOTE_DEVICE_INFO, timeoutMs = 10_000)
            onTrace("902b=0x${info902b.code.toString(16)},len=${info902b.bytes.size}")

            val openCap = channel.transact(Op.INITIATE_OPEN_CAPTURE, listOf(0u, 0u), timeoutMs = 10_000)
            val capTxId = channel.lastTxId
            onTrace("101c=0x${openCap.code.toString(16)} tx=$capTxId")

            if (openCap.code == PTP_OK) {
                for (port in listOf(EVENT_PORT, STREAM_PORT)) {
                    runCatching { aux(port) }
                        .onSuccess { sock ->
                            auxTransports.add(sock)
                            onTrace("aux_$port=ok")
                            val drainJob = launch(Dispatchers.IO) {
                                var totalBytes = 0L
                                try {
                                    while (isActive) {
                                        val chunk = sock.readExact(4096, 1_000)
                                        if (chunk.isEmpty()) break
                                        totalBytes += chunk.size
                                    }
                                } catch (_: CancellationException) {
                                } catch (_: Throwable) {
                                } finally {
                                    onTrace("aux_${port}_drained=$totalBytes")
                                }
                            }
                            auxJobs.add(drainJob)
                        }
                        .onFailure { err ->
                            onTrace("aux_$port=err:${err.message}")
                        }
                }
                delay(150)
                val termReply = channel.transact(Op.TERMINATE_OPEN_CAPTURE, listOf(capTxId), timeoutMs = 5_000)
                onTrace("1018_tx=0x${termReply.code.toString(16)}")
                if (!keepAuxOpenForSwitch) {
                    closeAuxStreams()
                }
            }

            echoProps(listOf(Prop.VERSION_DF21, Prop.VERSION_DF22, Prop.VERSION_DF25))
            val r3 = channel.transact(Op.SET_PROP, listOf(Prop.CLIENT_STATE), u16Bytes(3), timeoutMs = 8_000)
            onTrace("remote_to_df01_3=0x${r3.code.toString(16)}")
            closeAuxStreams()
        }
    }

    private suspend fun closeAuxStreams() {
        auxJobs.forEach { it.cancel() }
        auxTransports.forEach { runCatching { it.close() } }
        auxJobs.forEach { runCatching { it.join() } }
        auxJobs.clear()
        auxTransports.clear()
    }

    private suspend fun echoProps(props: List<UInt>) {
        for (prop in props) {
            val readReply = channel.transact(Op.GET_PROP, listOf(prop), timeoutMs = 5_000)
            if (readReply.code == PTP_OK && readReply.bytes.size in 1..4) {
                val setReply = channel.transact(Op.SET_PROP, listOf(prop), readReply.bytes, timeoutMs = 5_000)
                onTrace("set_0x${prop.toString(16)}=0x${setReply.code.toString(16)}")
            } else {
                onTrace("skip_0x${prop.toString(16)}=code=0x${readReply.code.toString(16)},len=${readReply.bytes.size}")
            }
        }
    }

    private suspend fun waitForApproval() {
        val start = clock.markNow()
        var loggedEvents = false
        while (true) {
            val remaining = APPROVAL_MS - start.elapsedNow().inWholeMilliseconds
            if (remaining <= 0) throw ProtocolFailure(FailureReason.CAMERA_APPROVAL_TIMEOUT)
            val events = decodeEvents(get(Prop.EVENTS, timeoutMs = minOf(10_000, remaining).toInt()))
            if (!loggedEvents) {
                loggedEvents = true
                val summary = events.entries.joinToString(",") { "0x${it.key.toString(16)}=${it.value}" }
                onTrace("events=$summary")
            }
            extractEventObjectCount(events)?.let { count ->
                legacyEventObjectCount = count
            }
            if ((events[Prop.CAMERA_STATE] ?: 0u) != 0u) return
            delay(minOf(300, remaining))
        }
    }

    override suspend fun enumerate(): List<UInt> {
        val countReply = transactReady(Op.GET_PROP, listOf(Prop.OBJECT_COUNT), maxWaitMs = 1_500)
        val handlesReply = transactReady(Op.GET_PROP, listOf(Prop.OBJECT_HANDLES), maxWaitMs = 1_500)
        onTrace(
            "enum_props count=0x${countReply.code.toString(16)}(len=${countReply.bytes.size}) " +
                "handles=0x${handlesReply.code.toString(16)}(len=${handlesReply.bytes.size})",
        )

        val count = if (countReply.code == PTP_OK && (countReply.bytes.size == 2 || countReply.bytes.size == 4)) {
            countReply.bytes.smallUInt().toLong()
        } else {
            null
        }
        val propHandles = if (handlesReply.code == PTP_OK && handlesReply.bytes.size >= 4) {
            runCatching { decodeHandles(handlesReply.bytes) }.getOrNull()
        } else {
            null
        }

        if (propHandles != null && (propHandles.isNotEmpty() || (count == 0L && (legacyEventObjectCount ?: 0) == 0))) {
            if (count != null && count != propHandles.size.toLong()) {
                throw ProtocolFailure(
                    FailureReason.BAD_PACKET,
                    message = "Object count mismatch: count=$count handles=${propHandles.size}",
                )
            }
            return propHandles.sorted()
        }

        val std = channel.transact(Op.OBJECT_HANDLES, listOf(0xFFFF_FFFFu, 0u, 0u), timeoutMs = 10_000)
        onTrace("enum_std=0x${std.code.toString(16)},len=${std.bytes.size}")
        if (std.code == PTP_OK && std.bytes.size >= 4) {
            val stdHandles = decodeHandles(std.bytes)
            if (stdHandles.isNotEmpty() || (legacyEventObjectCount ?: 0) == 0) {
                return stdHandles.sorted()
            }
        }

        if (storageIds.isNotEmpty()) {
            val combined = mutableListOf<UInt>()
            for (id in storageIds) {
                val slotReply = channel.transact(Op.OBJECT_HANDLES, listOf(id, 0u, 0u), timeoutMs = 10_000)
                onTrace("enum_slot_0=0x${slotReply.code.toString(16)},len=${slotReply.bytes.size}")
                if (slotReply.code == PTP_OK && slotReply.bytes.size >= 4) {
                    combined.addAll(decodeHandles(slotReply.bytes))
                }
                if (combined.isEmpty()) {
                    val rootReply = channel.transact(Op.OBJECT_HANDLES, listOf(id, 0u, 0xFFFF_FFFFu), timeoutMs = 10_000)
                    onTrace("enum_slot_root=0x${rootReply.code.toString(16)},len=${rootReply.bytes.size},hex=${rootReply.bytes.toHex()}")
                    if (rootReply.code == PTP_OK && rootReply.bytes.size >= 4) {
                        val roots = decodeHandles(rootReply.bytes)
                        val queue = ArrayDeque(roots)
                        val seen = HashSet<UInt>()
                        while (queue.isNotEmpty()) {
                            val h = queue.removeFirst()
                            if (!seen.add(h)) continue
                            val info = runCatching { objectInfo(h) }.getOrNull()
                            if (info?.isFolder == true) {
                                val children = channel.transact(Op.OBJECT_HANDLES, listOf(id, 0u, h), timeoutMs = 10_000)
                                if (children.code == PTP_OK && children.bytes.size >= 4) {
                                    queue.addAll(decodeHandles(children.bytes))
                                }
                            } else if (info != null) {
                                combined.add(h)
                            }
                        }
                    }
                }
            }
            if (combined.isNotEmpty()) return combined.distinct().sorted()
        }

        val eventCount = legacyEventObjectCount ?: extractEventObjectCount(readEvents()) ?: 0
        onTrace("enum_legacy_event_count=$eventCount")
        if (eventCount > 0) {
            val r1 = channel.transact(Op.OBJECT_INFO, listOf(1u), timeoutMs = 5_000)
            val rN = if (eventCount > 1) {
                channel.transact(Op.OBJECT_INFO, listOf(eventCount.toUInt()), timeoutMs = 5_000)
            } else {
                r1
            }
            onTrace("probe_info h1=0x${r1.code.toString(16)} hN=0x${rN.code.toString(16)}")
            if (r1.code == PTP_OK) {
                return if (rN.code == PTP_OK) {
                    (1..eventCount).map { it.toUInt() }
                } else {
                    (1..eventCount).map { it.toUInt() }
                }
            }
            return emptyList()
        }
        if (handlesReply.code != PTP_OK && std.code != PTP_OK &&
            std.code != PTP_STORE_NOT_AVAILABLE && std.code != PTP_PROP_NOT_SUPPORTED
        ) {
            std.checked()
        }
        return emptyList()
    }

    suspend fun refreshCatalog(): List<UInt> = wire.withLock {
        requireOpen()
        enterCatalog()
        invalidateCursor()
        enumerate()
    }

    suspend fun startOriginalReads(selectedHandles: Collection<UInt>): Map<UInt, PtpObjectInfo> = wire.withLock {
        requireOpen()
        val selected = selectedHandles.toSet()
        preparedHandles = emptySet()
        if (selected.isEmpty()) {
            enterCatalog()
            return@withLock emptyMap()
        }
        enterOriginal()
        val originals = selected.associateWith { handle ->
            objectInfo(handle).also { info ->
                val kind = info.kind
                if (info.isFolder || kind == null || !profile.supportsWifiOriginal(kind)) {
                    throw ProtocolFailure(FailureReason.UNSUPPORTED_MEDIA)
                }
            }
        }
        preparedHandles = selected
        originals
    }

    override suspend fun preparePartial(handle: UInt, offset: Long, length: Int) {
        if (handle !in preparedHandles) throw ProtocolFailure(FailureReason.ORIGINAL_READ_NOT_PREPARED)
        enterOriginal()
    }

    override suspend fun enterCatalog() {
        if (mode == Mode.CATALOG) return
        invalidateCursor()
        val wasUnknown = (mode == Mode.UNKNOWN)
        mode = Mode.UNKNOWN
        if (!profile.legacyWifiGallery) {
            val compReply = channel.transact(Op.SET_PROP, listOf(Prop.COMPRESSION), u16Bytes(0))
            if (compReply.code != PTP_PROP_NOT_SUPPORTED) compReply.checked()
        }
        if (!profile.legacyWifiGallery || !wasUnknown) {
            val realReply = channel.transact(Op.SET_PROP, listOf(Prop.REAL_SIZE), u16Bytes(0))
            if (realReply.code != PTP_PROP_NOT_SUPPORTED) realReply.checked()
        }
        mode = Mode.CATALOG
    }

    private suspend fun enterOriginal() {
        if (mode == Mode.ORIGINAL) return
        invalidateCursor()
        mode = Mode.UNKNOWN
        val realReply = channel.transact(Op.SET_PROP, listOf(Prop.REAL_SIZE), u16Bytes(1))
        if (realReply.code != PTP_PROP_NOT_SUPPORTED) realReply.checked()
        if (!profile.legacyWifiGallery) {
            val compReply = channel.transact(Op.SET_PROP, listOf(Prop.COMPRESSION), u16Bytes(2))
            if (compReply.code != PTP_PROP_NOT_SUPPORTED) compReply.checked()
        }
        mode = Mode.ORIGINAL
    }

    suspend fun resizedPreview(handle: UInt, resizeRate: Int = 0): ByteArray = wire.withLock {
        requireOpen()
        require(resizeRate in 0..1)
        if (!profile.wifiResizedPreview) throw ProtocolFailure(FailureReason.UNSUPPORTED_MEDIA)
        enterCatalog()
        preservingFailure(
            block = {
                if (!profile.legacyWifiGallery) {
                    val resizeReply = channel.transact(Op.SET_PROP, listOf(Prop.RESIZE_RATE), u16Bytes(resizeRate))
                    if (resizeReply.code != PTP_PROP_NOT_SUPPORTED) resizeReply.checked()
                    mode = Mode.UNKNOWN
                    val compReply = channel.transact(Op.SET_PROP, listOf(Prop.COMPRESSION), u16Bytes(1))
                    if (compReply.code != PTP_PROP_NOT_SUPPORTED) compReply.checked()
                }
                mode = Mode.PREVIEW
                invalidateCursor()
                readResizedJpeg(handle)
            },
            cleanup = {
                if (!channel.desynchronized) withContext(NonCancellable) { enterCatalog() }
            },
        )
    }

    private suspend fun readResizedJpeg(handle: UInt): ByteArray {
        objectInfo(handle)
        val result = ByteArrayOutputStream()
        val step = profile.wifiPartialChunkBytes
        while (result.size() < MAX_PACKET_DATA) {
            val bytes = partial(handle, result.size().toLong(), step).bytes
            result.write(bytes)
            if (bytes.size < step) return MediaValidation.jpeg(result.toByteArray())
        }
        throw ProtocolFailure(FailureReason.BAD_MEDIA)
    }

    suspend fun keepAliveIfIdle(): Boolean = wire.withLock {
        requireOpen()
        if (channel.idleMs < KEEP_ALIVE_MS) return@withLock false
        readEvents()
        true
    }

    private suspend fun readEvents(): Map<Int, UInt> {
        invalidateCursor()
        return decodeEvents(get(Prop.EVENTS)).also { events ->
            extractEventObjectCount(events)?.let { count ->
                legacyEventObjectCount = count
            }
        }
    }

    private fun extractEventObjectCount(events: Map<Int, UInt>): Int? =
        (events[Prop.OBJECT_COUNT_EVENT] ?: events[0xD222] ?: events[0xD401])?.toInt()

    override suspend fun <T> whileReady(block: suspend () -> T): T = coroutineScope {
        val heartbeats = launch {
            while (true) {
                val wait = wire.withLock {
                    if (channel.desynchronized) return@launch
                    KEEP_ALIVE_MS - channel.idleMs
                }
                if (wait > 0) delay(wait)
                else runHeartbeat {
                    wire.withLock {
                        if (!channel.desynchronized && channel.idleMs >= KEEP_ALIVE_MS) {
                            requireOpen()
                            readEvents()
                        }
                    }
                }
            }
        }
        try {
            block()
        } finally {
            heartbeats.cancelAndJoin()
        }
    }

    override suspend fun beforeClose() {
        if (mode == Mode.CATALOG || profile.legacyWifiGallery) return
        preservingFailure(
            block = {
                val compReply = channel.transact(Op.SET_PROP, listOf(Prop.COMPRESSION), u16Bytes(0), timeoutMs = 2_000)
                if (compReply.code != PTP_PROP_NOT_SUPPORTED) compReply.checked()
            },
            cleanup = {
                if (!channel.desynchronized) {
                    val realReply = channel.transact(Op.SET_PROP, listOf(Prop.REAL_SIZE), u16Bytes(0), timeoutMs = 2_000)
                    if (realReply.code != PTP_PROP_NOT_SUPPORTED) realReply.checked()
                }
            },
        )
    }

    override suspend fun afterClose() {
        auxJobs.forEach { it.cancel() }
        auxTransports.forEach { runCatching { it.close() } }
        auxJobs.clear()
        auxTransports.clear()
        initIo { transport.writeAll(leBuffer(8).putInt(8).putInt(-1).array(), 2_000) }
    }

    private suspend fun get(prop: UInt, timeoutMs: Int = 10_000): ByteArray =
        channel.transact(Op.GET_PROP, listOf(prop), timeoutMs = timeoutMs).checked().bytes

    private suspend fun transactReady(opcode: Int, params: List<UInt>, maxWaitMs: Int): PtpReply {
        val start = clock.markNow()
        var remaining = maxWaitMs.toLong()
        while (true) {
            val reply = channel.transact(opcode, params, timeoutMs = remaining.toInt().coerceAtLeast(1))
            if (reply.code !in NOT_READY_CODES) return reply
            remaining = maxWaitMs - start.elapsedNow().inWholeMilliseconds
            if (remaining <= READY_POLL_MS) return reply
            delay(READY_POLL_MS)
            remaining = maxWaitMs - start.elapsedNow().inWholeMilliseconds
            if (remaining <= 0) return reply
        }
    }

    private suspend fun set(prop: UInt, value: Int, timeoutMs: Int = 10_000, retryOnBusy: Boolean = true) =
        setProperty(prop, timeoutMs, retryOnBusy) { u16Bytes(value) }

    private suspend fun setProperty(
        prop: UInt,
        timeoutMs: Int = 10_000,
        retryOnBusy: Boolean = true,
        payload: suspend () -> ByteArray,
    ) {
        repeat(if (retryOnBusy) 5 else 1) { attempt ->
            val value = payload()
            if (value.size !in 1..4) {
                throw ProtocolFailure(
                    FailureReason.BAD_PACKET,
                    message = "Unexpected prop 0x${prop.toString(16)} payload len=${value.size}",
                )
            }
            val reply = channel.transact(Op.SET_PROP, listOf(prop), value, timeoutMs)
            if (reply.code != PTP_BUSY || !retryOnBusy || attempt == 4) {
                reply.checked()
                return
            }
            delay(100)
        }
    }

    private suspend fun exchangeInit() {
        repeat(INIT_ATTEMPTS) { attempt ->
            try {
                if (attempt > 0) replaceTransport(initIo { checkNotNull(reopenTransport).invoke() })
                initIo { initializeSocket() }
                return
            } catch (failure: ProtocolFailure) {
                onTrace("init_attempt_${attempt}_fail=${failure.reason}:${failure.message}")
                try {
                    releaseTransport()
                } catch (cleanup: ProtocolFailure) {
                    if (cleanup !== failure) failure.addSuppressed(cleanup)
                }
                if (failure.reason !in INIT_RETRY_REASONS || reopenTransport == null ||
                    attempt == INIT_ATTEMPTS - 1
                ) throw failure
                delay(500)
            }
        }
    }

    private suspend fun initializeSocket() {
        transport.writeAll(initPacket(clientName, transport.localIpv4), 5_000)
        val header = transport.readExact(8, 5_000)
        if (header.isEmpty()) {
            throw ProtocolFailure(FailureReason.TCP_DISCONNECTED, message = "Init reply EOF (0 bytes)")
        }
        if (header.size != 8) {
            throw ProtocolFailure(
                FailureReason.BAD_PACKET,
                message = "Init header short (${header.size}/8): ${header.toHex()}",
            )
        }
        val length = header.u32(0)
        val type = header.u32(4)
        if (type == 2u && length in 28u..512u) {
            val bodyLen = (length - 8u).toInt()
            val body = transport.readExact(bodyLen, 5_000)
            if (body.size != bodyLen) {
                throw ProtocolFailure(
                    FailureReason.BAD_PACKET,
                    message = "Init Ack body short (${body.size}/$bodyLen)",
                )
            }
            val markerMatches = body.size >= 20 && body.copyOfRange(4, 20).contentEquals(RESPONDER_MARKER)
            val ackName = if (body.size > 20) {
                String(body, 20, body.size - 20, Charsets.UTF_16LE).substringBefore('\u0000').trim()
            } else {
                ""
            }
            ackCameraName = ackName.ifBlank { null }
            onTrace("init_ack len=$length name=$ackName markerMatch=$markerMatches")
            return
        }
        if (type == 5u && length in 12u..64u) {
            val bodyLen = (length - 8u).toInt()
            val reason = transport.readExact(bodyLen, 5_000)
            if (reason.size < 4) {
                throw ProtocolFailure(FailureReason.BAD_PACKET, message = "Init Fail body short (${reason.size}/$bodyLen)")
            }
            val code = reason.u32(0).toInt()
            if (code == PTP_BUSY) throw ProtocolFailure(FailureReason.PTP_BUSY, ptpCode = code, message = "Init Fail 0x2019 (Busy)")
            throw ProtocolFailure(FailureReason.PTP_REFUSED, ptpCode = code, message = "Init Fail code=0x${code.toString(16)}")
        }
        throw ProtocolFailure(
            FailureReason.BAD_PACKET,
            message = "Unexpected init packet len=$length type=$type raw=${header.toHex()}",
        )
    }

    private suspend inline fun <T> initIo(block: () -> T): T = try {
        block()
    } catch (failure: ProtocolFailure) {
        throw failure
    } catch (_: SocketTimeoutException) {
        throw ProtocolFailure(FailureReason.TCP_TIMEOUT)
    } catch (_: IOException) {
        throw ProtocolFailure(FailureReason.TCP_DISCONNECTED)
    }

    private fun ByteArray.toHex(): String =
        joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    companion object {
        const val PORT = 55740
        const val EVENT_PORT = 55741
        const val STREAM_PORT = 55742
        const val HOST = "192.168.0.1"
        const val KEEP_ALIVE_MS = 10_000L
        private const val APPROVAL_MS = 120_000L
        private const val INIT_ATTEMPTS = 6
        private const val READY_POLL_MS = 250L
        private val NOT_READY_CODES = setOf(PTP_BUSY, PTP_STORE_NOT_AVAILABLE, PTP_GENERAL_ERROR)
        private val INIT_RETRY_REASONS = setOf(
            FailureReason.TCP_TIMEOUT, FailureReason.TCP_DISCONNECTED, FailureReason.TCP_CONNECT_FAILED,
            FailureReason.BAD_PACKET, FailureReason.PTP_REFUSED, FailureReason.PTP_BUSY,
        )
        private val RESPONDER_MARKER = byteArrayOf(
            0x08, 0x70, 0xB0.toByte(), 0x61, 0x0A, 0x8B.toByte(), 0x45, 0x93.toByte(),
            0xB2.toByte(), 0xE7.toByte(), 0x93.toByte(), 0x57, 0xDD.toByte(), 0x36, 0xE0.toByte(), 0x50,
        )

        private fun initPacket(name: String, ipv4: UInt): ByteArray {
            val units = name.toByteArray(Charsets.UTF_16LE)
            require(units.size <= 52 && '\u0000' !in name)
            return leBuffer(82).putInt(82).putInt(1).putInt(0x8F53E4F2u.toInt())
                .putInt(0x5D48A5AD).putInt(0x0B7FB287).putInt(0xD0DED5D3u.toInt())
                .putInt(ipv4.toInt()).put(units).array()
        }
    }
}
