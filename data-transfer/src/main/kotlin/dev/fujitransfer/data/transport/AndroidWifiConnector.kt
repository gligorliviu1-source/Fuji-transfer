package dev.fujitransfer.data.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import dev.fujitransfer.core.protocol.ble.CameraWifiCredentials
import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import dev.fujitransfer.core.protocol.ptp.CameraNetworkConnector
import dev.fujitransfer.core.protocol.ptp.CameraWifiNetwork
import dev.fujitransfer.core.protocol.ptp.PtpByteTransport
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

class AndroidWifiConnector(private val context: Context) : CameraNetworkConnector {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wifiManager = context.getSystemService(WifiManager::class.java)

    override suspend fun associate(credentials: CameraWifiCredentials): CameraWifiNetwork {
        val specifierBuilder = WifiNetworkSpecifier.Builder()
            .setSsid(credentials.ssid)
        credentials.passphrase?.let { passphrase ->
            specifierBuilder.setWpa2Passphrase(passphrase)
            specifierBuilder.setIsHiddenSsid(true)
        }
        credentials.bssid?.let { bssid ->
            runCatching { MacAddress.fromString(bssid) }.getOrNull()?.let {
                specifierBuilder.setBssid(it)
            }
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifierBuilder.build())
            .build()

        val ready = CompletableDeferred<Network>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                ready.complete(network)
            }

            override fun onUnavailable() {
                ready.completeExceptionally(
                    ProtocolFailure(FailureReason.WIFI_ASSOCIATION_FAILED, message = "Camera Wi-Fi unavailable"),
                )
            }

            override fun onLost(network: Network) {
                ready.completeExceptionally(
                    ProtocolFailure(FailureReason.WIFI_ASSOCIATION_FAILED, message = "Camera Wi-Fi lost"),
                )
            }
        }

        connectivity.requestNetwork(request, callback, 25_000)
        val network = try {
            withTimeout(27_000) { ready.await() }
        } catch (t: Throwable) {
            runCatching { connectivity.unregisterNetworkCallback(callback) }
            if (t is ProtocolFailure) throw t
            throw ProtocolFailure(FailureReason.WIFI_ASSOCIATION_FAILED, cause = t)
        }

        @Suppress("DEPRECATION")
        val lockMode = if (Build.VERSION.SDK_INT >= 29) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        val wifiLock = wifiManager?.createWifiLock(lockMode, "FujiTransfer:CameraAp")?.apply {
            setReferenceCounted(false)
            acquire()
        }

        return BoundCameraWifiNetwork(
            connectivity = connectivity,
            callback = callback,
            network = network,
            wifiLock = wifiLock,
        )
    }

    /**
     * Binds to an already-connected no-internet Wi-Fi network (such as a manually joined Fujifilm AP)
     * without invoking WifiNetworkSpecifier or BLE wake.
     */
    suspend fun openCurrentWifiNetwork(): CameraWifiNetwork {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()

        val ready = CompletableDeferred<Pair<Network, String?>>()
        val lock = Any()
        var sawInternetWifi = false
        val capsByNet = mutableMapOf<Network, NetworkCapabilities>()
        val linksByNet = mutableMapOf<Network, LinkProperties>()

        fun maybeComplete(network: Network) {
            val gateway: String? = synchronized(lock) {
                val caps = capsByNet[network] ?: return
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                    sawInternetWifi = true
                    return
                }
                val lp = linksByNet[network] ?: return
                (lp.dhcpServerAddress as? Inet4Address)?.hostAddress
                    ?: lp.routes.firstOrNull { it.isDefaultRoute }
                        ?.let { it.gateway as? Inet4Address }
                        ?.hostAddress
            }
            ready.complete(network to gateway)
        }

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                synchronized(lock) { capsByNet[network] = networkCapabilities }
                maybeComplete(network)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                synchronized(lock) { linksByNet[network] = linkProperties }
                maybeComplete(network)
            }
        }

        connectivity.registerNetworkCallback(request, callback)
        val (network, gatewayIp) = try {
            withTimeoutOrNull(4_000) { ready.await() }
                ?: run {
                    runCatching { connectivity.unregisterNetworkCallback(callback) }
                    val hadInternet = synchronized(lock) { sawInternetWifi }
                    val msg = if (hadInternet) {
                        "Phone is still on an internet Wi-Fi network. Join the FUJIFILM camera AP in Android Wi-Fi settings and tap 'Keep / Use without internet'."
                    } else {
                        "Not connected to a camera Wi-Fi network. Join the camera AP in Android Wi-Fi settings first."
                    }
                    throw ProtocolFailure(FailureReason.WIFI_ASSOCIATION_FAILED, message = msg)
                }
        } catch (t: Throwable) {
            runCatching { connectivity.unregisterNetworkCallback(callback) }
            if (t is ProtocolFailure) throw t
            throw ProtocolFailure(FailureReason.WIFI_ASSOCIATION_FAILED, cause = t)
        }

        @Suppress("DEPRECATION")
        val lockMode = if (Build.VERSION.SDK_INT >= 29) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        val wifiLock = wifiManager?.createWifiLock(lockMode, "FujiTransfer:DirectWifi")?.apply {
            setReferenceCounted(false)
            acquire()
        }

        return BoundCameraWifiNetwork(
            connectivity = connectivity,
            callback = callback,
            network = network,
            wifiLock = wifiLock,
            overrideHost = gatewayIp,
        )
    }
}

private class BoundCameraWifiNetwork(
    private val connectivity: ConnectivityManager,
    private val callback: ConnectivityManager.NetworkCallback,
    private val network: Network,
    private val wifiLock: WifiManager.WifiLock?,
    private val overrideHost: String? = null,
) : CameraWifiNetwork {
    override suspend fun openSocket(host: String, port: Int, timeoutMs: Int): PtpByteTransport =
        withContext(Dispatchers.IO) {
            val targetHost = overrideHost ?: host
            val socket = network.socketFactory.createSocket()
            try {
                network.bindSocket(socket)
                socket.tcpNoDelay = true
                socket.keepAlive = true
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress(targetHost, port), timeoutMs)
                SocketPtpByteTransport(socket)
            } catch (_: SocketTimeoutException) {
                runCatching { socket.close() }
                throw ProtocolFailure(
                    FailureReason.TCP_TIMEOUT,
                    message = "Timed out connecting to $targetHost:$port",
                )
            } catch (io: IOException) {
                runCatching { socket.close() }
                throw ProtocolFailure(
                    FailureReason.TCP_CONNECT_FAILED,
                    message = "Failed connecting to $targetHost:$port: ${io.message}",
                    cause = io,
                )
            }
        }

    override fun close() {
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
        runCatching { connectivity.unregisterNetworkCallback(callback) }
    }
}

private class SocketPtpByteTransport(private val socket: Socket) : PtpByteTransport {
    private val input = socket.getInputStream()
    private val output = socket.getOutputStream()

    override val localIpv4: UInt
        get() {
            val addr = socket.localAddress as? Inet4Address ?: return 0u
            val b = addr.address
            return ((b[0].toInt() and 0xFF) or
                ((b[1].toInt() and 0xFF) shl 8) or
                ((b[2].toInt() and 0xFF) shl 16) or
                ((b[3].toInt() and 0xFF) shl 24)).toUInt()
        }

    override suspend fun writeAll(bytes: ByteArray, timeoutMs: Int) = withContext(Dispatchers.IO) {
        socket.soTimeout = timeoutMs
        output.write(bytes)
        output.flush()
    }

    override suspend fun readExact(length: Int, timeoutMs: Int): ByteArray = withContext(Dispatchers.IO) {
        if (length == 0) return@withContext ByteArray(0)
        socket.soTimeout = timeoutMs
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read < 0) break
            offset += read
        }
        if (offset == length) buf else buf.copyOf(offset)
    }

    override fun close() {
        runCatching { socket.close() }
    }
}
