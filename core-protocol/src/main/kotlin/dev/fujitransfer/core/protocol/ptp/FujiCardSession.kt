package dev.fujitransfer.core.protocol.ptp

import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.metadata.FujiExifSummary
import dev.fujitransfer.core.protocol.metadata.FujiMakerNoteParser
import dev.fujitransfer.core.protocol.profile.CameraCapabilityProfile
import dev.fujitransfer.core.protocol.profile.CameraModelRegistry
import dev.fujitransfer.core.protocol.transfer.MediaValidation
import dev.fujitransfer.core.protocol.transfer.RafPreviewExtractor
import java.io.Closeable
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

abstract class FujiCardSession(
    protected var transport: PtpByteTransport,
    initialProfile: CameraCapabilityProfile,
    val wifi: Boolean,
    protected val clock: TimeSource = TimeSource.Monotonic,
) : Closeable {
    var profile: CameraCapabilityProfile = initialProfile
        protected set
    protected var channel = PtpChannel(transport, clock)
    protected val wire = Mutex()

    private var open = false
    private var opened = false
    private var closed = false
    private var primedHandle: UInt? = null
    protected var objectPropsDisabled = initialProfile.disableObjectProps
    private var datePropDisabled = false

    var deviceInfo: PtpDeviceInfo? = null
        protected set

    var storageIds: List<UInt> = emptyList()
        protected set

    var handleStorageMap: Map<UInt, UInt> = emptyMap()
        protected set

    suspend fun <T> useSession(block: suspend (FujiCardSession) -> T): T {
        open()
        return preservingFailure(
            block = { whileReady { block(this) } },
            cleanup = { withContext(NonCancellable) { closeSession() } },
        )
    }

    suspend fun open() = wire.withLock {
        if (open) return@withLock
        check(!closed) { "Session already closed" }
        setup()
        open = true
        opened = true
    }

    protected abstract suspend fun setup()
    protected abstract suspend fun enumerate(): List<UInt>
    protected open suspend fun <T> whileReady(block: suspend () -> T): T = block()
    protected open suspend fun enterCatalog() {}
    protected open suspend fun preparePartial(handle: UInt, offset: Long, length: Int) {}
    protected open suspend fun beforeClose() {}
    protected open suspend fun afterClose() {}

    protected fun requireOpen() {
        check(open && !closed) { "PTP session is not open" }
    }

    protected fun invalidateCursor() {
        primedHandle = null
    }

    protected suspend fun openOnWire(transactionStart: UInt = 1u, fetchDeviceInfo: Boolean = true) {
        channel.resetTransactions(transactionStart)
        val first = channel.transact(Op.OPEN_SESSION, listOf(1u), timeoutMs = 5_000)
        if (first.code == PTP_SESSION_ALREADY_OPEN) {
            channel.transact(Op.CLOSE_SESSION, timeoutMs = 2_000)
            channel.resetTransactions(0u)
            channel.transact(Op.OPEN_SESSION, listOf(1u), timeoutMs = 5_000).checked()
        } else {
            first.checked()
        }
        if (fetchDeviceInfo) {
            val infoReply = channel.transact(Op.GET_DEVICE_INFO, timeoutMs = 5_000)
            if (infoReply.code == PTP_OK && infoReply.bytes.isNotEmpty()) {
                deviceInfo = runCatching { parseDeviceInfo(infoReply.bytes) }.getOrNull()
                profile = CameraModelRegistry.resolve(deviceInfo, profile)
                if (profile.disableObjectProps) {
                    objectPropsDisabled = true
                }
            }
        }
    }

    protected fun replaceTransport(next: PtpByteTransport) {
        transport = next
        channel = PtpChannel(next, clock)
        invalidateCursor()
    }

    protected fun releaseTransport() {
        runCatching { transport.close() }
    }

    suspend fun listHandles(): List<UInt> = wire.withLock {
        requireOpen()
        enterCatalog()
        invalidateCursor()
        enumerate()
    }

    suspend fun listHandlesByStorage(): Map<UInt, List<UInt>> = wire.withLock {
        requireOpen()
        enterCatalog()
        invalidateCursor()
        enumerateByStorage()
    }

    protected open suspend fun enumerateByStorage(): Map<UInt, List<UInt>> {
        val all = enumerate()
        return if (storageIds.size == 1) mapOf(storageIds.first() to all) else emptyMap()
    }

    suspend fun describe(handle: UInt): PtpObjectInfo = wire.withLock {
        requireOpen()
        enterCatalog()
        describeInternal(handle)
    }

    private suspend fun describeInternal(handle: UInt): PtpObjectInfo {
        if (!objectPropsDisabled) {
            val sizeReply = channel.transact(Op.GET_OBJECT_PROP_VALUE, listOf(handle, Prop.OBJECT_SIZE), timeoutMs = 5_000)
            val nameReply = channel.transact(Op.GET_OBJECT_PROP_VALUE, listOf(handle, Prop.OBJECT_FILE_NAME), timeoutMs = 5_000)
            if (sizeReply.code == PTP_OK && nameReply.code == PTP_OK) {
                val size = when (sizeReply.bytes.size) {
                    4 -> sizeReply.bytes.u32(0).toLong()
                    8 -> sizeReply.bytes.u64(0)
                    else -> throw badPacket()
                }
                val filename = nameReply.bytes.ptpString(0).first
                val dateStr = if (!datePropDisabled) {
                    val dateReply = channel.transact(Op.GET_OBJECT_PROP_VALUE, listOf(handle, Prop.DATE_CREATED), timeoutMs = 5_000)
                    if (dateReply.code == PTP_OK && dateReply.bytes.isNotEmpty()) {
                        val raw = dateReply.bytes.ptpString(0).first
                        // Fujifilm fw 1.10 returns placeholder "2" for DC08; stop asking once seen
                        if (raw.length <= 2) {
                            datePropDisabled = true
                            ""
                        } else {
                            raw
                        }
                    } else {
                        datePropDisabled = true
                        ""
                    }
                } else {
                    ""
                }
                return PtpObjectInfo(
                    handle = handle,
                    filename = filename,
                    sizeBytes = size,
                    captureTimeRaw = dateStr,
                )
            }
            if (sizeReply.code == PTP_PROP_NOT_SUPPORTED || sizeReply.code == PTP_GENERAL_ERROR ||
                nameReply.code == PTP_PROP_NOT_SUPPORTED || nameReply.code == PTP_GENERAL_ERROR
            ) {
                objectPropsDisabled = true
            }
        }
        return objectInfo(handle)
    }

    protected suspend fun objectInfo(handle: UInt): PtpObjectInfo {
        val reply = channel.transact(Op.OBJECT_INFO, listOf(handle), timeoutMs = 5_000).checked()
        primedHandle = handle
        return parseObjectInfo(handle, reply.bytes)
    }

    suspend fun thumbnail(handle: UInt): ByteArray = wire.withLock {
        requireOpen()
        enterCatalog()
        primeHandle(handle)
        val reply = channel.transact(Op.GET_THUMB, listOf(handle), timeoutMs = 10_000).checked()
        MediaValidation.jpeg(reply.bytes)
    }

    suspend fun partialObject(handle: UInt, offset: Long, length: Int): ByteArray = wire.withLock {
        requireOpen()
        preparePartial(handle, offset, length)
        primeHandle(handle)
        partial(handle, offset, length).bytes
    }

    suspend fun probeExifAndRecipe(info: PtpObjectInfo): FujiExifSummary = wire.withLock {
        requireOpen()
        val kind = info.kind ?: return@withLock FujiExifSummary()
        return@withLock when (kind) {
            MediaKind.JPEG -> {
                enterCatalog()
                primeHandle(info.handle)
                val head = partial(info.handle, 0L, 64 * 1024).bytes
                FujiMakerNoteParser.parseJpegHeader(head)
            }
            MediaKind.RAF -> {
                if (wifi) return@withLock FujiExifSummary()
                enterCatalog()
                primeHandle(info.handle)
                val rafHeader = partial(info.handle, 0L, 512).bytes
                val span = runCatching { RafPreviewExtractor.parsePreviewLocation(rafHeader) }.getOrNull()
                    ?: return@withLock FujiExifSummary()
                val alignedStart = (span.offset / 512L) * 512L
                val delta = (span.offset - alignedStart).toInt()
                val slice = partial(info.handle, alignedStart, delta + minOf(span.length, 64 * 1024)).bytes
                if (slice.size <= delta) return@withLock FujiExifSummary()
                FujiMakerNoteParser.parseJpegHeader(slice.copyOfRange(delta, slice.size))
            }
            else -> FujiExifSummary()
        }
    }

    suspend fun usbRafEmbeddedJpeg(handle: UInt): ByteArray = wire.withLock {
        requireOpen()
        if (wifi) throw ProtocolFailure(FailureReason.UNSUPPORTED_MEDIA)
        enterCatalog()
        primeHandle(handle)
        val rafHeader = partial(handle, 0L, 512).bytes
        val span = RafPreviewExtractor.parsePreviewLocation(rafHeader)
        if (span.length > profile.usbHighResJpegLimitBytes) {
            throw ProtocolFailure(FailureReason.UNSUPPORTED_MEDIA, message = "Embedded RAF preview exceeds 32 MiB limit")
        }
        val alignedStart = (span.offset / 512L) * 512L
        val delta = (span.offset - alignedStart).toInt()
        val totalNeed = delta + span.length
        val out = java.io.ByteArrayOutputStream(totalNeed)
        var cursor = alignedStart
        val step = profile.usbPartialChunkBytes
        while (out.size() < totalNeed) {
            val need = minOf(step, totalNeed - out.size())
            val chunk = partial(handle, cursor, need).bytes
            if (chunk.isEmpty()) break
            out.write(chunk)
            cursor += chunk.size
        }
        val all = out.toByteArray()
        if (all.size < delta + span.length) throw ProtocolFailure(FailureReason.BAD_MEDIA)
        MediaValidation.jpeg(all.copyOfRange(delta, delta + span.length))
    }

    private suspend fun primeHandle(handle: UInt) {
        if (primedHandle == handle) return
        objectInfo(handle)
    }

    protected suspend fun partial(handle: UInt, offset: Long, length: Int): PtpReply {
        require(offset >= 0L && offset <= UInt.MAX_VALUE.toLong())
        require(length > 0)
        return channel.transact(
            Op.GET_PARTIAL_OBJECT,
            listOf(handle, offset.toUInt(), length.toUInt()),
            timeoutMs = 30_000,
        ).checked()
    }

    suspend fun closeSession() = wire.withLock {
        if (closed) return@withLock
        closed = true
        val wasOpen = open || opened
        open = false
        try {
            if (wasOpen && !channel.desynchronized) {
                preservingFailure(
                    block = { beforeClose() },
                    cleanup = {
                        if (!channel.desynchronized) {
                            runCatching { channel.transact(Op.CLOSE_SESSION, timeoutMs = 2_000) }
                            afterClose()
                        }
                    },
                )
            }
        } finally {
            releaseTransport()
        }
    }

    override fun close() {
        closed = true
        open = false
        releaseTransport()
    }

    protected fun badPacket(): ProtocolFailure = ProtocolFailure(FailureReason.BAD_PACKET)

    protected suspend inline fun <T> preservingFailure(
        block: () -> T,
        crossinline cleanup: suspend () -> Unit,
    ): T {
        var primary: Throwable? = null
        return try {
            block()
        } catch (t: Throwable) {
            primary = t
            throw t
        } finally {
            try {
                cleanup()
            } catch (secondary: Throwable) {
                if (primary != null && secondary !== primary && secondary !is CancellationException) {
                    primary.addSuppressed(secondary)
                } else if (primary == null) {
                    throw secondary
                }
            }
        }
    }
}
