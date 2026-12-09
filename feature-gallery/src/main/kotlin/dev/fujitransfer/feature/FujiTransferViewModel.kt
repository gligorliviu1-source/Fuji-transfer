package dev.fujitransfer.feature

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.fujitransfer.core.protocol.ble.BleAdvertisement
import dev.fujitransfer.core.protocol.ble.BleProfileKind
import dev.fujitransfer.core.protocol.ble.FujiBleWorkflow
import dev.fujitransfer.core.protocol.metadata.FilmSimulation
import dev.fujitransfer.data.CameraMedia
import dev.fujitransfer.data.ConnectionState
import dev.fujitransfer.data.FrameGroupItem
import dev.fujitransfer.data.FujiTransferRepository
import dev.fujitransfer.data.db.CameraProfileEntity
import dev.fujitransfer.data.db.TransferJobEntity
import dev.fujitransfer.data.db.TransferJobStatus
import dev.fujitransfer.data.diagnostics.RedactedDiagnostics
import dev.fujitransfer.data.transport.AndroidBleScanner
import dev.fujitransfer.data.transport.AndroidWifiConnector
import dev.fujitransfer.data.transport.DiscoveredFujiBleCamera
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class PairImportChoice(val label: String) {
    JPEG_ONLY("JPEG"),
    RAW_ONLY("RAW"),
    BOTH("JPEG + RAW"),
}

data class GalleryFilterState(
    val unimportedOnly: Boolean = false,
    val rawOnly: Boolean = false,
    val filmSimulation: FilmSimulation? = null,
)

object GalleryFilterLogic {
    fun filter(groups: List<FrameGroupItem>, filter: GalleryFilterState): List<FrameGroupItem> =
        groups.filter { item ->
            if (filter.rawOnly && item.group.raw == null) return@filter false
            if (filter.filmSimulation != null && item.filmSimulation != filter.filmSimulation) return@filter false
            if (filter.unimportedOnly) {
                val anyPending = (item.group.jpeg != null && !item.jpegImported) ||
                    (item.group.heif != null && !item.jpegImported) ||
                    (item.group.raw != null && !item.rawImported) ||
                    (item.group.video != null && !item.videoImported)
                if (!anyPending) return@filter false
            }
            true
        }

    fun resolveHandles(
        groups: List<FrameGroupItem>,
        selectedKeys: Set<String>,
        choice: PairImportChoice,
    ): List<UInt> = groups
        .filter { it.group.baseName in selectedKeys }
        .flatMap { item ->
            val handles = mutableListOf<UInt>()
            when (choice) {
                PairImportChoice.JPEG_ONLY -> {
                    (item.group.jpeg ?: item.group.heif ?: item.group.video)?.let { handles.add(it.handle) }
                }
                PairImportChoice.RAW_ONLY -> {
                    (item.group.raw ?: item.group.video)?.let { handles.add(it.handle) }
                }
                PairImportChoice.BOTH -> {
                    item.group.allItems.forEach { handles.add(it.handle) }
                }
            }
            handles
        }
        .distinct()
}

class FujiTransferViewModel(
    private val repository: FujiTransferRepository,
    private val bleScanner: AndroidBleScanner,
    private val wifiConnector: AndroidWifiConnector,
    private val mediaCache: CameraMedia,
    private val diagnostics: RedactedDiagnostics,
) : ViewModel() {

    val connectionState: StateFlow<ConnectionState> = repository.connectionState

    val savedProfiles: StateFlow<List<CameraProfileEntity>> = repository.cameraProfiles
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val transferJobs: StateFlow<List<TransferJobEntity>> = repository.transferJobs
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeJobCount: StateFlow<Int> = transferJobs.map { list ->
        list.count {
            it.status == TransferJobStatus.QUEUED.name || it.status == TransferJobStatus.IN_PROGRESS.name
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private val _filterState = MutableStateFlow(GalleryFilterState())
    val filterState: StateFlow<GalleryFilterState> = _filterState.asStateFlow()

    val availableFilmSimulations: StateFlow<List<FilmSimulation>> = repository.frameGroups.map { groups ->
        groups.map { it.filmSimulation }.filter { it != FilmSimulation.UNKNOWN }.distinct()
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val filteredGroups: StateFlow<List<FrameGroupItem>> = combine(
        repository.frameGroups,
        _filterState,
    ) { groups, filter ->
        GalleryFilterLogic.filter(groups, filter)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _selectedBaseNames = MutableStateFlow<Set<String>>(emptySet())
    val selectedBaseNames: StateFlow<Set<String>> = _selectedBaseNames.asStateFlow()

    private val _importChoice = MutableStateFlow(PairImportChoice.JPEG_ONLY)
    val importChoice: StateFlow<PairImportChoice> = _importChoice.asStateFlow()

    private val _skipDuplicates = MutableStateFlow(true)
    val skipDuplicates: StateFlow<Boolean> = _skipDuplicates.asStateFlow()

    private val _discoveredCameras = MutableStateFlow<Map<String, DiscoveredFujiBleCamera>>(emptyMap())
    val discoveredCameras: StateFlow<List<DiscoveredFujiBleCamera>> = _discoveredCameras
        .map { it.values.sortedByDescending { cam -> cam.rssi } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private var scanJob: Job? = null

    fun startBleScan() {
        if (scanJob?.isActive == true) return
        _discoveredCameras.value = emptyMap()
        _isScanning.value = true
        scanJob = viewModelScope.launch {
            try {
                bleScanner.scanCameras().collect { cam ->
                    _discoveredCameras.value = _discoveredCameras.value + (cam.address to cam)
                }
            } catch (t: Throwable) {
                diagnostics.log("ble_scan_error", detail = t.message ?: "Scan stopped")
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun stopBleScan() {
        scanJob?.cancel()
        scanJob = null
        _isScanning.value = false
    }

    fun connectBleCamera(camera: DiscoveredFujiBleCamera) {
        stopBleScan()
        val adv = camera.advertisement
        val token = (adv as? BleAdvertisement.Basic)?.pairingToken
        val kind = adv?.profileKind ?: BleProfileKind.SECURE
        val tokenHex = token?.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
        val gatt = bleScanner.connectGatt(camera.address)
        val workflow = FujiBleWorkflow(gatt, basicToken = token)
        repository.connectWifi(
            profileKey = "ble:${camera.address}",
            displayName = camera.name,
            bleWorkflow = workflow,
            networkConnector = wifiConnector,
            bleAddress = camera.address,
            bleProfileKind = kind,
            basicTokenHex = tokenHex,
        )
    }

    fun connectSavedProfile(profile: CameraProfileEntity) {
        val address = profile.bleAddress ?: return
        val kind = runCatching { BleProfileKind.valueOf(profile.bleProfileKind) }.getOrDefault(BleProfileKind.BASIC)
        val token = profile.basicTokenHex?.chunked(2)?.map { it.toInt(16).toByte() }?.toByteArray()
        val gatt = bleScanner.connectGatt(address)
        val workflow = FujiBleWorkflow(gatt, basicToken = token)
        repository.connectWifi(
            profileKey = profile.profileKey,
            displayName = profile.displayName,
            bleWorkflow = workflow,
            networkConnector = wifiConnector,
            bleAddress = address,
            bleProfileKind = kind,
            basicTokenHex = profile.basicTokenHex,
        )
    }

    fun disconnect() {
        _selectedBaseNames.value = emptySet()
        repository.disconnect()
    }

    fun toggleSelect(baseName: String) {
        val cur = _selectedBaseNames.value
        _selectedBaseNames.value = if (baseName in cur) cur - baseName else cur + baseName
    }

    fun selectAllVisibleUnimported() {
        val unimported = filteredGroups.value
            .filter { !(it.jpegImported && (it.group.raw == null || it.rawImported)) }
            .map { it.group.baseName }
            .toSet()
        _selectedBaseNames.value = unimported
    }

    fun clearSelection() {
        _selectedBaseNames.value = emptySet()
    }

    fun setImportChoice(choice: PairImportChoice) {
        _importChoice.value = choice
    }

    fun setUnimportedOnly(value: Boolean) {
        _filterState.value = _filterState.value.copy(unimportedOnly = value)
    }

    fun setRawOnly(value: Boolean) {
        _filterState.value = _filterState.value.copy(rawOnly = value)
    }

    fun setFilmSimulationFilter(sim: FilmSimulation?) {
        _filterState.value = _filterState.value.copy(filmSimulation = sim)
    }

    fun setSkipDuplicates(skip: Boolean) {
        _skipDuplicates.value = skip
    }

    fun importSelected() {
        val handles = GalleryFilterLogic.resolveHandles(
            groups = filteredGroups.value,
            selectedKeys = _selectedBaseNames.value,
            choice = _importChoice.value,
        )
        if (handles.isEmpty()) return
        viewModelScope.launch {
            repository.enqueue(handles, skipDuplicates = _skipDuplicates.value)
            _selectedBaseNames.value = emptySet()
        }
    }

    fun importSingleGroup(item: FrameGroupItem, choice: PairImportChoice = _importChoice.value) {
        val handles = GalleryFilterLogic.resolveHandles(listOf(item), setOf(item.group.baseName), choice)
        if (handles.isEmpty()) return
        viewModelScope.launch {
            repository.enqueue(handles, skipDuplicates = _skipDuplicates.value)
        }
    }

    suspend fun loadThumbnail(handle: UInt): ByteArray? = repository.loadThumbnail(handle)
    suspend fun loadFullPreview(handle: UInt): ByteArray? = repository.loadFullPreview(handle)

    fun pauseQueue() = repository.pauseQueue()
    fun resumeQueue() = repository.resumeQueue()
    fun cancelAllJobs() = repository.cancelAllJobs()
    fun clearFinishedJobs() = repository.clearFinishedJobs()

    fun clearThumbnailCache() = mediaCache.clearDisk()
    fun diagnosticsFile() = diagnostics.exportFile()
    fun clearDiagnostics() = diagnostics.clear()

    class Factory(
        private val repository: FujiTransferRepository,
        private val bleScanner: AndroidBleScanner,
        private val wifiConnector: AndroidWifiConnector,
        private val mediaCache: CameraMedia,
        private val diagnostics: RedactedDiagnostics,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            FujiTransferViewModel(repository, bleScanner, wifiConnector, mediaCache, diagnostics) as T
    }
}
