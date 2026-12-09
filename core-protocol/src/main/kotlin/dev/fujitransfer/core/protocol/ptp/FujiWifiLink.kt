package dev.fujitransfer.core.protocol.ptp

import dev.fujitransfer.core.protocol.ble.CameraWifiCredentials
import dev.fujitransfer.core.protocol.ble.FujiBleWorkflow
import dev.fujitransfer.core.protocol.ble.GattTransport
import dev.fujitransfer.core.protocol.profile.CameraCapabilityProfile
import java.io.Closeable
import kotlin.time.TimeSource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

interface CameraWifiNetwork : Closeable {
    suspend fun openSocket(host: String, port: Int, timeoutMs: Int): PtpByteTransport
}

interface CameraNetworkConnector {
    suspend fun associate(credentials: CameraWifiCredentials): CameraWifiNetwork
}

class FujiWifiLink(
    private val bleWorkflow: FujiBleWorkflow,
    private val networkConnector: CameraNetworkConnector,
    private val profile: CameraCapabilityProfile = CameraCapabilityProfile(),
    private val clientName: String = FujiBleWorkflow.CLIENT_NAME,
    private val clock: TimeSource = TimeSource.Monotonic,
) {
    constructor(
        gatt: GattTransport,
        basicToken: ByteArray?,
        networkConnector: CameraNetworkConnector,
        profile: CameraCapabilityProfile = CameraCapabilityProfile(),
        clientName: String = FujiBleWorkflow.CLIENT_NAME,
        clock: TimeSource = TimeSource.Monotonic,
    ) : this(
        bleWorkflow = FujiBleWorkflow(gatt, basicToken, clientName, clock),
        networkConnector = networkConnector,
        profile = profile,
        clientName = clientName,
        clock = clock,
    )

    suspend fun <T> useSession(block: suspend (FujiWifiSession) -> T): T {
        var wifiNetwork: CameraWifiNetwork? = null
        var session: FujiWifiSession? = null
        return try {
            bleWorkflow.register()
            val credentials = bleWorkflow.wake()
            val net = networkConnector.associate(credentials)
            wifiNetwork = net
            val initialSocket = net.openSocket(FujiWifiSession.HOST, FujiWifiSession.PORT, 8_000)
            val wifiSession = FujiWifiSession(
                transport = initialSocket,
                profile = profile,
                clientName = clientName,
                clock = clock,
                reopenTransport = { net.openSocket(FujiWifiSession.HOST, FujiWifiSession.PORT, 8_000) },
            )
            session = wifiSession
            wifiSession.useSession { block(wifiSession) }
        } finally {
            withContext(NonCancellable) {
                runCatching { session?.close() }
                runCatching { wifiNetwork?.close() }
                runCatching { bleWorkflow.close() }
            }
        }
    }
}

class FujiWifiDirectLink(
    private val openDirectNetwork: suspend () -> CameraWifiNetwork,
    private val profile: CameraCapabilityProfile = CameraCapabilityProfile(),
    private val clientName: String = FujiBleWorkflow.CLIENT_NAME,
    private val clock: TimeSource = TimeSource.Monotonic,
) {
    suspend fun <T> useSession(block: suspend (FujiWifiSession) -> T): T {
        var wifiNetwork: CameraWifiNetwork? = null
        var session: FujiWifiSession? = null
        return try {
            val net = openDirectNetwork()
            wifiNetwork = net
            val initialSocket = net.openSocket(FujiWifiSession.HOST, FujiWifiSession.PORT, 8_000)
            val wifiSession = FujiWifiSession(
                transport = initialSocket,
                profile = profile,
                clientName = clientName,
                clock = clock,
                reopenTransport = { net.openSocket(FujiWifiSession.HOST, FujiWifiSession.PORT, 8_000) },
            )
            session = wifiSession
            wifiSession.useSession { block(wifiSession) }
        } finally {
            withContext(NonCancellable) {
                runCatching { session?.close() }
                runCatching { wifiNetwork?.close() }
            }
        }
    }
}
