package dev.fujitransfer.data

import dev.fujitransfer.core.protocol.ble.BleProfileKind
import dev.fujitransfer.core.protocol.ble.FujiBleWorkflow
import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.metadata.FilmSimulation
import dev.fujitransfer.core.protocol.metadata.FujiExifSummary
import dev.fujitransfer.core.protocol.metadata.MediaFrameGroup
import dev.fujitransfer.core.protocol.metadata.MediaPairGrouper
import dev.fujitransfer.core.protocol.profile.CameraCapabilityProfile
import dev.fujitransfer.core.protocol.profile.LegacyWifiStrategy
import dev.fujitransfer.core.protocol.ptp.CameraNetworkConnector
import dev.fujitransfer.core.protocol.ptp.CameraWifiNetwork
import dev.fujitransfer.core.protocol.ptp.FujiCardSession
import dev.fujitransfer.core.protocol.ptp.FujiUsbSession
import dev.fujitransfer.core.protocol.ptp.FujiWifiDirectLink
import dev.fujitransfer.core.protocol.ptp.FujiWifiLink
import dev.fujitransfer.core.protocol.ptp.FujiWifiSession
import dev.fujitransfer.core.protocol.ptp.MediaKind
import dev.fujitransfer.core.protocol.ptp.PtpObjectInfo
import dev.fujitransfer.core.protocol.transfer.PartFileTransfer
import dev.fujitransfer.data.db.CameraProfileEntity
import dev.fujitransfer.data.db.FujiTransferDatabase
import dev.fujitransfer.data.db.ImportedFileEntity
import dev.fujitransfer.data.db.TransferJobEntity
import dev.fujitransfer.data.db.TransferJobStatus
import dev.fujitransfer.data.diagnostics.RedactedDiagnostics
import dev.fujitransfer.data.media.MediaPublisher
import dev.fujitransfer.data.media.PublishContext
import dev.fujitransfer.data.prefs.SubfolderMode
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class TransportKind { WIFI_BLE, WIFI_DIRECT, USB_C }

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data class Connecting(val transport: TransportKind, val stage: String) : ConnectionState
    data class Ready(
        val profileKey: String,
        val cameraName: String,
        val transport: TransportKind,
        val handlesNewestFirst: List<UInt>,
        val storageIds: List<UInt> = emptyList(),
    ) : ConnectionState
    data class Error(val reason: FailureReason, val message: String) : ConnectionState
}

data class CatalogEntry(
    val info: PtpObjectInfo,
    val exif: FujiExifSummary = FujiExifSummary(),
    val alreadyImported: Boolean = false,
    val storageId: UInt = 0u,
)

data class FrameGroupItem(
    val group: MediaFrameGroup,
    val filmSimulation: FilmSimulation,
    val captureDateTime: String?,
    val jpegImported: Boolean,
    val rawImported: Boolean,
    val videoImported: Boolean,
    val exif: FujiExifSummary = FujiExifSummary(),
    val storageId: UInt = 0u,
)

data class TransferThroughputState(
    val activeJobId: Long? = null,
    val bytesPerSecond: Long = 0L,
    val etaSeconds: Long? = null,
    val batchRemainingBytes: Long = 0L,
    val batchEtaSeconds: Long? = null,
)

class FujiTransferRepository(
    private val db: FujiTransferDatabase,
    private val mediaPublisher: MediaPublisher,
    private val mediaCache: CameraMedia,
    private val diagnostics: RedactedDiagnostics,
    private val partsDir: File,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val queueMutex = Mutex()
    private val priorityMutex = Mutex()
    private val priorityHandles = ArrayDeque<UInt>()
    private val pauseRequested = AtomicBoolean(false)

    @Volatile
    private var subfolderMode: SubfolderMode = SubfolderMode.FLAT

    private var activeSession: FujiCardSession? = null
    private var activeProfileKey: String? = null
    private var activeCameraName: String? = null
    private var sessionJob: Job? = null
    private var transferJob: Job? = null

    private val _connectionState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _transferThroughput = MutableStateFlow(TransferThroughputState())
    val transferThroughput: StateFlow<TransferThroughputState> = _transferThroughput.asStateFlow()

    private val _catalogMap = MutableStateFlow<Map<UInt, CatalogEntry>>(emptyMap())
    private val _importedKeys = MutableStateFlow<Set<String>>(emptySet())

    val cameraProfiles: Flow<List<CameraProfileEntity>> = db.cameraProfiles().observeAll()
    val transferJobs: Flow<List<TransferJobEntity>> = db.transferJobs().observeAll()

    val frameGroups: StateFlow<List<FrameGroupItem>> = combine(
        _connectionState,
        _catalogMap,
        _importedKeys,
    ) { state, map, imported ->
        val ready = state as? ConnectionState.Ready ?: return@combine emptyList()
        val orderedInfos = ready.handlesNewestFirst.mapNotNull { map[it]?.info }
        MediaPairGrouper.group(orderedInfos).map { group ->
            val primaryEntry = map[group.primary.handle]
            val exif = primaryEntry?.exif ?: FujiExifSummary()
            val filmSim = exif.filmSimulation
            val date = exif.captureDateTime ?: group.primary.captureTimeRaw.ifBlank { null }
            val slot = primaryEntry?.storageId ?: 0u
            fun isImported(o: PtpObjectInfo?): Boolean =
                o != null && "${o.filename}:${o.sizeBytes}" in imported
            FrameGroupItem(
                group = group,
                filmSimulation = filmSim,
                captureDateTime = date,
                jpegImported = isImported(group.jpeg ?: group.heif),
                rawImported = isImported(group.raw),
                videoImported = isImported(group.video),
                exif = exif,
                storageId = slot,
            )
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun setSubfolderMode(mode: SubfolderMode) {
        subfolderMode = mode
    }

    fun requestMetadataPriority(handle: UInt) {
        if (handle in _catalogMap.value) return
        scope.launch {
            priorityMutex.withLock {
                if (handle !in priorityHandles) {
                    priorityHandles.addFirst(handle)
                }
            }
        }
    }

    fun connectWifi(
        profileKey: String,
        displayName: String,
        bleWorkflow: FujiBleWorkflow,
        networkConnector: CameraNetworkConnector,
        bleAddress: String? = null,
        bleProfileKind: BleProfileKind = BleProfileKind.BASIC,
        basicTokenHex: String? = null,
        reconnectWorkflowFactory: (() -> FujiBleWorkflow)? = null,
    ) {
        disconnect()
        sessionJob = scope.launch {
            var attempt = 0
            var currentWorkflow = bleWorkflow
            while (true) {
                val stageMsg = if (attempt == 0) {
                    "Waking camera via Bluetooth"
                } else {
                    "Reconnecting camera link (attempt ${attempt + 1})"
                }
                _connectionState.value = ConnectionState.Connecting(TransportKind.WIFI_BLE, stageMsg)
                diagnostics.log("wifi_connect_start", detail = "profile=$profileKey kind=$bleProfileKind attempt=$attempt")
                try {
                    val link = FujiWifiLink(
                        bleWorkflow = currentWorkflow,
                        networkConnector = networkConnector,
                        onTrace = { msg -> diagnostics.log("wifi_trace", detail = msg) },
                    )
                    link.useSession { wifiSession ->
                        db.cameraProfiles().upsert(
                            CameraProfileEntity(
                                profileKey = profileKey,
                                displayName = displayName,
                                bleAddress = bleAddress,
                                bleProfileKind = bleProfileKind.name,
                                basicTokenHex = basicTokenHex,
                            ),
                        )
                        runActiveSession(profileKey, displayName, TransportKind.WIFI_BLE, wifiSession)
                    }
                    _connectionState.value = ConnectionState.Disconnected
                    return@launch
                } catch (_: CancellationException) {
                    _connectionState.value = ConnectionState.Disconnected
                    return@launch
                } catch (failure: ProtocolFailure) {
                    val hasPending = db.transferJobs().pendingJobs().any { it.profileKey == profileKey }
                    val canReconnect = reconnectWorkflowFactory != null &&
                        hasPending &&
                        attempt < MAX_MID_QUEUE_RECONNECTS &&
                        failure.reason in RECONNECTABLE_REASONS
                    if (canReconnect) {
                        attempt++
                        diagnostics.log("wifi_auto_reconnect", detail = "reason=${failure.reason} attempt=$attempt")
                        delay(2_000)
                        currentWorkflow = reconnectWorkflowFactory!!.invoke()
                        continue
                    }
                    diagnostics.log("wifi_connect_error", detail = "${failure.reason}: ${failure.message}")
                    _connectionState.value = ConnectionState.Error(failure.reason, failure.message)
                    return@launch
                } catch (t: Throwable) {
                    diagnostics.log("wifi_connect_error", detail = t.message ?: "Unknown")
                    _connectionState.value = ConnectionState.Error(FailureReason.TCP_DISCONNECTED, t.message ?: "Connection failed")
                    return@launch
                }
            }
        }
    }

    fun connectDirectWifi(
        profileKey: String = "wifi:direct",
        displayName: String = "Fujifilm Wi-Fi",
        strategy: LegacyWifiStrategy = LegacyWifiStrategy.AUTO,
        openDirectNetwork: suspend () -> CameraWifiNetwork,
    ) {
        disconnect()
        sessionJob = scope.launch {
            _connectionState.value = ConnectionState.Connecting(TransportKind.WIFI_DIRECT, "Connecting to 192.168.0.1")
            diagnostics.log("wifi_direct_start", detail = "profile=$profileKey strategy=$strategy")
            try {
                val link = FujiWifiDirectLink(
                    openDirectNetwork = openDirectNetwork,
                    profile = CameraCapabilityProfile(legacyWifiStrategy = strategy),
                    onTrace = { msg -> diagnostics.log("wifi_trace", detail = msg) },
                )
                link.useSession { wifiSession ->
                    db.cameraProfiles().upsert(
                        CameraProfileEntity(
                            profileKey = profileKey,
                            displayName = displayName,
                        ),
                    )
                    runActiveSession(profileKey, displayName, TransportKind.WIFI_DIRECT, wifiSession)
                }
                _connectionState.value = ConnectionState.Disconnected
            } catch (_: CancellationException) {
                _connectionState.value = ConnectionState.Disconnected
            } catch (failure: ProtocolFailure) {
                diagnostics.log("wifi_direct_error", detail = "${failure.reason}: ${failure.message}")
                _connectionState.value = ConnectionState.Error(failure.reason, failure.message)
            } catch (t: Throwable) {
                diagnostics.log("wifi_direct_error", detail = t.message ?: "Unknown")
                _connectionState.value = ConnectionState.Error(FailureReason.TCP_DISCONNECTED, t.message ?: "Direct Wi-Fi failed")
            }
        }
    }

    fun connectUsb(
        profileKey: String,
        displayName: String,
        usbSession: FujiUsbSession,
    ) {
        disconnect()
        sessionJob = scope.launch {
            _connectionState.value = ConnectionState.Connecting(TransportKind.USB_C, "Opening USB PTP session")
            diagnostics.log("usb_connect_start", detail = "profile=$profileKey")
            try {
                usbSession.useSession { session ->
                    db.cameraProfiles().upsert(
                        CameraProfileEntity(
                            profileKey = profileKey,
                            displayName = displayName,
                        ),
                    )
                    runActiveSession(profileKey, displayName, TransportKind.USB_C, session)
                }
                _connectionState.value = ConnectionState.Disconnected
            } catch (_: CancellationException) {
                _connectionState.value = ConnectionState.Disconnected
            } catch (failure: ProtocolFailure) {
                diagnostics.log("usb_connect_error", detail = "${failure.reason}: ${failure.message}")
                _connectionState.value = ConnectionState.Error(failure.reason, failure.message)
            } catch (t: Throwable) {
                diagnostics.log("usb_connect_error", detail = t.message ?: "Unknown")
                _connectionState.value = ConnectionState.Error(FailureReason.USB_IO_FAILED, t.message ?: "USB error")
            }
        }
    }

    private suspend fun runActiveSession(
        profileKey: String,
        displayName: String,
        transport: TransportKind,
        session: FujiCardSession,
    ) {
        activeSession = session
        activeProfileKey = profileKey
        _catalogMap.value = emptyMap()
        priorityMutex.withLock { priorityHandles.clear() }

        val handles = session.listHandles().reversed()
        val cameraModel = session.deviceInfo?.model?.ifBlank { displayName } ?: displayName
        activeCameraName = cameraModel
        _connectionState.value = ConnectionState.Ready(
            profileKey = profileKey,
            cameraName = cameraModel,
            transport = transport,
            handlesNewestFirst = handles,
            storageIds = session.storageIds,
        )
        diagnostics.log("session_ready", detail = "model=$cameraModel handles=${handles.size} slots=${session.storageIds.size}")

        val importedObserver = scope.launch {
            db.importedFiles().observeImportedKeys(profileKey).collect { keys ->
                _importedKeys.value = keys.toSet()
            }
        }

        // Automatically resume any pending queued jobs if present
        if (db.transferJobs().pendingJobs().any { it.profileKey == profileKey }) {
            launchQueueWorker()
        }

        try {
            // Hydrate newest metadata first, honoring priority requests for visible tiles
            val remaining = ArrayDeque(handles)
            val hydrated = HashSet<UInt>(handles.size)
            while (hydrated.size < handles.size) {
                val nextHandle = priorityMutex.withLock {
                    while (priorityHandles.isNotEmpty()) {
                        val candidate = priorityHandles.removeFirst()
                        if (candidate !in hydrated) return@withLock candidate
                    }
                    null
                } ?: run {
                    var found: UInt? = null
                    while (remaining.isNotEmpty()) {
                        val candidate = remaining.removeFirst()
                        if (candidate !in hydrated) {
                            found = candidate
                            break
                        }
                    }
                    found
                } ?: break

                hydrated.add(nextHandle)
                val info = try {
                    session.describe(nextHandle)
                } catch (pf: ProtocolFailure) {
                    if (pf.ptpCode == 0x2009) {
                        diagnostics.log("describe_skip_2009", detail = "handle=$nextHandle")
                        continue
                    }
                    throw pf
                }
                val cachedExif = mediaCache.getExif("${profileKey}_$nextHandle")
                val exif = cachedExif ?: if (info.kind == MediaKind.JPEG || (!session.wifi && info.kind == MediaKind.RAF)) {
                    runCatching { session.probeExifAndRecipe(info) }.getOrDefault(FujiExifSummary()).also {
                        mediaCache.putExif("${profileKey}_$nextHandle", it)
                    }
                } else {
                    FujiExifSummary()
                }
                val slot = info.storageId.takeIf { it != 0u } ?: session.handleStorageMap[nextHandle] ?: 0u
                val dup = "${info.filename}:${info.sizeBytes}" in _importedKeys.value
                _catalogMap.value = _catalogMap.value + (nextHandle to CatalogEntry(info, exif, dup, slot))
            }

            // Keep session alive until cancelled/disconnected
            kotlinx.coroutines.awaitCancellation()
        } finally {
            importedObserver.cancel()
            activeSession = null
            activeProfileKey = null
            activeCameraName = null
        }
    }

    suspend fun loadThumbnail(handle: UInt): ByteArray? {
        val session = activeSession ?: return null
        val profileKey = activeProfileKey ?: return null
        return runCatching {
            mediaCache.getOrLoadThumbnail("${profileKey}_$handle") {
                session.thumbnail(handle)
            }
        }.getOrNull()
    }

    suspend fun loadFullPreview(handle: UInt): ByteArray? {
        val session = activeSession ?: return null
        return runCatching {
            when (session) {
                is FujiWifiSession -> session.resizedPreview(handle, resizeRate = 0)
                else -> {
                    val info = _catalogMap.value[handle]?.info ?: session.describe(handle)
                    if (info.kind == MediaKind.RAF) session.usbRafEmbeddedJpeg(handle)
                    else session.thumbnail(handle)
                }
            }
        }.getOrNull()
    }

    suspend fun enqueue(handles: Collection<UInt>, skipDuplicates: Boolean = true): Int = queueMutex.withLock {
        val session = activeSession ?: return@withLock 0
        val profileKey = activeProfileKey ?: return@withLock 0
        if (handles.isEmpty()) return@withLock 0

        val resolved: Map<UInt, PtpObjectInfo> = when (session) {
            is FujiWifiSession -> session.startOriginalReads(handles)
            else -> handles.distinct().associateWith { session.describe(it) }
        }

        var added = 0
        partsDir.mkdirs()
        for ((handle, info) in resolved) {
            val kind = info.kind ?: continue
            if (skipDuplicates && db.importedFiles().exists(profileKey, info.filename, info.sizeBytes)) {
                continue
            }
            val safeName = info.filename.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val partFile = File(partsDir, "${profileKey}_${handle}_$safeName.part")
            val filmSim = _catalogMap.value[handle]?.exif?.filmSimulation?.displayName
            db.transferJobs().insert(
                TransferJobEntity(
                    profileKey = profileKey,
                    handle = handle.toLong(),
                    filename = info.filename,
                    mediaKind = kind.name,
                    expectedBytes = info.sizeBytes,
                    bytesWritten = if (partFile.exists()) PartFileTransfer.alignDown512(partFile.length()) else 0L,
                    partPath = partFile.absolutePath,
                    status = TransferJobStatus.QUEUED.name,
                    filmSimulation = filmSim,
                ),
            )
            added++
        }
        if (added > 0) {
            pauseRequested.set(false)
            launchQueueWorker()
        }
        added
    }

    fun pauseQueue() {
        pauseRequested.set(true)
        transferJob?.cancel()
        _transferThroughput.value = TransferThroughputState()
        scope.launch { db.transferJobs().pauseActive() }
    }

    fun resumeQueue() {
        pauseRequested.set(false)
        scope.launch {
            db.transferJobs().requeuePausedAndFailed()
            launchQueueWorker()
        }
    }

    fun cancelAllJobs() {
        pauseRequested.set(true)
        transferJob?.cancel()
        _transferThroughput.value = TransferThroughputState()
        scope.launch { db.transferJobs().cancelAllActive() }
    }

    fun clearFinishedJobs() {
        scope.launch { db.transferJobs().clearFinished() }
    }

    private fun launchQueueWorker() {
        if (transferJob?.isActive == true) return
        transferJob = scope.launch {
            val session = activeSession ?: return@launch
            val profileKey = activeProfileKey ?: return@launch

            val pending = db.transferJobs().pendingJobs().filter { it.profileKey == profileKey }
            if (pending.isEmpty()) return@launch

            if (session is FujiWifiSession) {
                val handles = pending.mapNotNull { job ->
                    _catalogMap.value.values.firstOrNull { it.info.filename == job.filename }?.info?.handle
                        ?: job.handle.toUInt()
                }
                runCatching { session.startOriginalReads(handles) }
            }

            for ((index, job) in pending.withIndex()) {
                if (pauseRequested.get()) break
                val latest = db.transferJobs().findById(job.id) ?: continue
                if (latest.status == TransferJobStatus.CANCELLED.name ||
                    latest.status == TransferJobStatus.PAUSED.name
                ) continue

                val kind = runCatching { MediaKind.valueOf(job.mediaKind) }.getOrNull() ?: continue
                val catalogMatch = _catalogMap.value.values.firstOrNull {
                    it.info.filename == job.filename
                }?.info
                val targetHandle = catalogMatch?.handle ?: job.handle.toUInt()
                val expectedBytes = catalogMatch?.sizeBytes ?: job.expectedBytes
                val chunkBytes = if (session.wifi) session.profile.wifiPartialChunkBytes else session.profile.usbPartialChunkBytes
                val subsequentBytes = pending.drop(index + 1).sumOf { (it.expectedBytes - it.bytesWritten).coerceAtLeast(0L) }

                db.transferJobs().updateStatus(job.id, TransferJobStatus.IN_PROGRESS.name)
                try {
                    mediaPublisher.requirePublicationSpace(kind, expectedBytes)
                    val partFile = File(job.partPath)
                    var lastSampleTimeNs = System.nanoTime()
                    var lastSampleBytes = if (partFile.exists()) PartFileTransfer.alignDown512(partFile.length()) else 0L
                    var smoothedBps = _transferThroughput.value.bytesPerSecond.toDouble()

                    val transferResult = PartFileTransfer.download(
                        partFile = partFile,
                        kind = kind,
                        expectedSizeBytes = expectedBytes,
                        chunkSizeBytes = chunkBytes,
                        readSlice = { offset, length ->
                            if (pauseRequested.get()) throw CancellationException("Paused")
                            session.partialObject(targetHandle, offset, length)
                        },
                        onProgress = { written, total ->
                            db.transferJobs().updateProgress(job.id, written, TransferJobStatus.IN_PROGRESS.name)
                            val nowNs = System.nanoTime()
                            val dtNs = nowNs - lastSampleTimeNs
                            val delta = written - lastSampleBytes
                            if (dtNs >= 250_000_000L && delta > 0L) {
                                val instantBps = (delta.toDouble() * 1_000_000_000.0) / dtNs.toDouble()
                                smoothedBps = if (smoothedBps <= 0.0) instantBps else (smoothedBps * 0.6 + instantBps * 0.4)
                                lastSampleTimeNs = nowNs
                                lastSampleBytes = written
                                val bps = smoothedBps.toLong().coerceAtLeast(1L)
                                val jobRem = ((total ?: expectedBytes) - written).coerceAtLeast(0L)
                                val batchRem = jobRem + subsequentBytes
                                _transferThroughput.value = TransferThroughputState(
                                    activeJobId = job.id,
                                    bytesPerSecond = bps,
                                    etaSeconds = jobRem / bps,
                                    batchRemainingBytes = batchRem,
                                    batchEtaSeconds = batchRem / bps,
                                )
                            }
                        },
                    )
                    val entry = _catalogMap.value[targetHandle]
                    val publishCtx = PublishContext(
                        cameraModel = entry?.exif?.cameraModel ?: activeCameraName,
                        captureDateTime = entry?.exif?.captureDateTime ?: catalogMatch?.captureTimeRaw,
                        subfolderMode = subfolderMode,
                    )
                    val uri = mediaPublisher.publish(partFile, job.filename, kind, publishCtx)
                    db.transferJobs().markCompleted(job.id, transferResult.bytesTransferred, transferResult.sha256, uri)
                    db.importedFiles().upsert(
                        ImportedFileEntity(
                            profileKey = profileKey,
                            filename = job.filename,
                            sizeBytes = expectedBytes,
                            sha256 = transferResult.sha256,
                            publishedUri = uri,
                        ),
                    )
                    diagnostics.log("job_completed", detail = "file=${job.filename} bytes=${transferResult.bytesTransferred}")
                } catch (_: CancellationException) {
                    val curLen = File(job.partPath).let { if (it.exists()) PartFileTransfer.alignDown512(it.length()) else 0L }
                    db.transferJobs().updateProgress(job.id, curLen, TransferJobStatus.PAUSED.name)
                    break
                } catch (failure: ProtocolFailure) {
                    diagnostics.log("job_failed", detail = "file=${job.filename} reason=${failure.reason}")
                    db.transferJobs().updateStatus(job.id, TransferJobStatus.FAILED.name, failure.reason.name)
                } catch (t: Throwable) {
                    diagnostics.log("job_failed", detail = "file=${job.filename} err=${t.message}")
                    db.transferJobs().updateStatus(job.id, TransferJobStatus.FAILED.name, t.message)
                }
            }
            _transferThroughput.value = TransferThroughputState()
        }
    }

    fun disconnect() {
        transferJob?.cancel()
        sessionJob?.cancel()
        activeSession = null
        activeProfileKey = null
        activeCameraName = null
        _catalogMap.value = emptyMap()
        _transferThroughput.value = TransferThroughputState()
        _connectionState.value = ConnectionState.Disconnected
    }

    companion object {
        private const val MAX_MID_QUEUE_RECONNECTS = 2
        private val RECONNECTABLE_REASONS = setOf(
            FailureReason.TCP_DISCONNECTED,
            FailureReason.TCP_TIMEOUT,
            FailureReason.AP_NOT_READY,
            FailureReason.WIFI_ASSOCIATION_FAILED,
        )
    }
}
