package dev.fujitransfer.data.transport

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import dev.fujitransfer.core.protocol.ble.BleAdvertisement
import dev.fujitransfer.core.protocol.ble.BleAdvertisementParser
import dev.fujitransfer.core.protocol.ble.FujiGatt
import dev.fujitransfer.core.protocol.ble.GattSubscription
import dev.fujitransfer.core.protocol.ble.GattTransport
import dev.fujitransfer.core.protocol.error.FailureReason
import dev.fujitransfer.core.protocol.error.ProtocolFailure
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

data class DiscoveredFujiBleCamera(
    val address: String,
    val name: String,
    val rssi: Int,
    val advertisement: BleAdvertisement?,
)

class AndroidBleScanner(private val context: Context) {
    private val manager = context.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? get() = manager?.adapter

    @SuppressLint("MissingPermission")
    fun scanCameras(): Flow<DiscoveredFujiBleCamera> = callbackFlow {
        val scanner = adapter?.bluetoothLeScanner
        if (scanner == null) {
            close(ProtocolFailure(FailureReason.BLE_SCAN_FAILED, message = "Bluetooth LE scanner unavailable"))
            return@callbackFlow
        }

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val record = result.scanRecord ?: return
                val mfg = record.getManufacturerSpecificData(FujiGatt.MANUFACTURER_ID)
                val parsed = mfg?.let { BleAdvertisementParser.parseManufacturerData(it) }
                val deviceName = record.deviceName ?: result.device.name ?: "FUJIFILM"
                val isFuji = parsed != null || deviceName.contains("FUJI", ignoreCase = true)
                if (!isFuji) return
                trySend(
                    DiscoveredFujiBleCamera(
                        address = result.device.address,
                        name = deviceName,
                        rssi = result.rssi,
                        advertisement = parsed,
                    ),
                )
            }

            override fun onScanFailed(errorCode: Int) {
                close(ProtocolFailure(FailureReason.BLE_SCAN_FAILED, message = "BLE scan failed ($errorCode)"))
            }
        }

        val filter = ScanFilter.Builder()
            .setManufacturerData(FujiGatt.MANUFACTURER_ID, byteArrayOf())
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanner.startScan(listOf(filter), settings, callback)
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    @SuppressLint("MissingPermission")
    fun connectGatt(address: String): AndroidGattTransport {
        val device = adapter?.getRemoteDevice(address)
            ?: throw ProtocolFailure(FailureReason.BLE_GATT_FAILED, message = "Invalid BLE address")
        return AndroidGattTransport(context, device)
    }
}

@SuppressLint("MissingPermission")
class AndroidGattTransport(
    private val context: Context,
    private val device: BluetoothDevice,
) : GattTransport {
    private val opMutex = Mutex()
    private val charsByUuid = ConcurrentHashMap<UUID, BluetoothGattCharacteristic>()
    private val indications = ConcurrentHashMap<UUID, Channel<ByteArray>>()

    private var gatt: BluetoothGatt? = null
    private var connectDeferred = CompletableDeferred<Unit>()
    private var servicesDeferred: CompletableDeferred<Unit>? = null
    private var mtuDeferred: CompletableDeferred<Int>? = null
    private var readDeferred: CompletableDeferred<Pair<Int, ByteArray>>? = null
    private var writeDeferred: CompletableDeferred<Int>? = null
    private var descriptorDeferred: CompletableDeferred<Int>? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectDeferred.completeExceptionally(IOException("GATT disconnected ($status)"))
                return
            }
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                connectDeferred.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                connectDeferred.completeExceptionally(IOException("GATT disconnected"))
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                charsByUuid.clear()
                gatt.services.forEach { service ->
                    service.characteristics.forEach { ch ->
                        charsByUuid[ch.uuid] = ch
                    }
                }
                servicesDeferred?.complete(Unit)
            } else {
                servicesDeferred?.completeExceptionally(IOException("Service discovery failed ($status)"))
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            mtuDeferred?.complete(mtu)
        }

        @Deprecated("Required for API < 33")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            @Suppress("DEPRECATION")
            readDeferred?.complete(status to (characteristic.value?.copyOf() ?: ByteArray(0)))
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            readDeferred?.complete(status to value.copyOf())
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            writeDeferred?.complete(status)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int,
        ) {
            descriptorDeferred?.complete(status)
        }

        @Deprecated("Required for API < 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
        ) {
            @Suppress("DEPRECATION")
            val bytes = characteristic.value?.copyOf() ?: return
            indications.getOrPut(characteristic.uuid) { Channel(Channel.UNLIMITED) }.trySend(bytes)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            indications.getOrPut(characteristic.uuid) { Channel(Channel.UNLIMITED) }.trySend(value.copyOf())
        }
    }

    suspend fun connect() {
        opMutex.withLock {
            if (gatt != null) return
            connectDeferred = CompletableDeferred()
            gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
            withTimeout(15_000) { connectDeferred.await() }
        }
    }

    override suspend fun discoverServices() {
        connect()
        opMutex.withLock {
            val g = gatt ?: throw IOException("GATT closed")
            val def = CompletableDeferred<Unit>()
            servicesDeferred = def
            if (!g.discoverServices()) throw IOException("discoverServices returned false")
            withTimeout(10_000) { def.await() }
        }
    }

    override suspend fun requestMtu(mtu: Int) {
        opMutex.withLock {
            val g = gatt ?: throw IOException("GATT closed")
            val def = CompletableDeferred<Int>()
            mtuDeferred = def
            if (g.requestMtu(mtu)) {
                withTimeoutOrNull(3_000) { def.await() }
            }
        }
    }

    override fun has(characteristic: UUID): Boolean = charsByUuid.containsKey(characteristic)

    override fun subscriptionMode(characteristic: UUID): GattSubscription? {
        val ch = charsByUuid[characteristic] ?: return null
        val props = ch.properties
        return when {
            (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0 -> GattSubscription.INDICATION
            (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0 -> GattSubscription.NOTIFICATION
            else -> null
        }
    }

    override suspend fun read(characteristic: UUID): ByteArray = opMutex.withLock {
        val g = gatt ?: throw IOException("GATT closed")
        val ch = charsByUuid[characteristic] ?: throw IOException("Missing characteristic $characteristic")
        // Allow retry when OS LE bonding prompts the user ("encryption is insufficient")
        repeat(15) { attempt ->
            val def = CompletableDeferred<Pair<Int, ByteArray>>()
            readDeferred = def
            if (!g.readCharacteristic(ch)) throw IOException("readCharacteristic false")
            val (status, bytes) = withTimeout(10_000) { def.await() }
            if (status == BluetoothGatt.GATT_SUCCESS) return@withLock bytes
            if (status == BluetoothGatt.GATT_INSUFFICIENT_AUTHENTICATION ||
                status == BluetoothGatt.GATT_INSUFFICIENT_ENCRYPTION
            ) {
                if (attempt < 14) kotlinx.coroutines.delay(500)
            } else {
                throw IOException("GATT read status $status")
            }
        }
        throw ProtocolFailure(FailureReason.BLE_BOND_REQUIRED)
    }

    override suspend fun write(characteristic: UUID, value: ByteArray) {
        opMutex.withLock {
            val g = gatt ?: throw IOException("GATT closed")
            val ch = charsByUuid[characteristic] ?: throw IOException("Missing characteristic $characteristic")
            val def = CompletableDeferred<Int>()
            writeDeferred = def
            val initiated = if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(ch, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) ==
                    android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    ch.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    ch.value = value
                    g.writeCharacteristic(ch)
                }
            }
            if (!initiated) throw IOException("writeCharacteristic failed")
            val status = withTimeout(10_000) { def.await() }
            if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("GATT write status $status")
        }
    }

    override suspend fun subscribe(characteristic: UUID, mode: GattSubscription) {
        opMutex.withLock {
            val g = gatt ?: throw IOException("GATT closed")
            val ch = charsByUuid[characteristic] ?: throw IOException("Missing characteristic $characteristic")
            val cccd = ch.getDescriptor(FujiGatt.CCCD) ?: throw IOException("Missing CCCD for $characteristic")
            g.setCharacteristicNotification(ch, true)
            val payload = when (mode) {
                GattSubscription.NOTIFICATION -> BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                GattSubscription.INDICATION -> BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            }
            val def = CompletableDeferred<Int>()
            descriptorDeferred = def
            val initiated = if (Build.VERSION.SDK_INT >= 33) {
                g.writeDescriptor(cccd, payload) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    cccd.value = payload
                    g.writeDescriptor(cccd)
                }
            }
            if (!initiated) throw IOException("writeDescriptor failed")
            val status = withTimeout(10_000) { def.await() }
            if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("CCCD write status $status")
        }
    }

    override fun drain(characteristic: UUID) {
        val ch = indications[characteristic] ?: return
        while (ch.tryReceive().isSuccess) {
            // drain
        }
    }

    override suspend fun nextIndication(characteristic: UUID, timeoutMs: Long): ByteArray? {
        val ch = indications.getOrPut(characteristic) { Channel(Channel.UNLIMITED) }
        return withTimeoutOrNull(timeoutMs) { ch.receive() }
    }

    override fun close() {
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
    }
}
