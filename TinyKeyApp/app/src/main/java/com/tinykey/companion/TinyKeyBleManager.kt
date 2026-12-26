package com.tinykey.companion

import android.Manifest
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
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.TimeZone
import java.util.UUID

@SuppressLint("MissingPermission")
class TinyKeyBleManager(private val context: Context) {

    companion object {
        private const val TAG = "TinyKeyBLE"
        val SVC_SYNC: UUID = UUID.fromString("7a500001-1155-4a22-9b10-778899aabbcc")
        val CH_TIME: UUID  = UUID.fromString("7a500002-1155-4a22-9b10-778899aabbcc")
        val CH_FACE: UUID  = UUID.fromString("7a500003-1155-4a22-9b10-778899aabbcc")
        val CH_IMG: UUID   = UUID.fromString("7a500004-1155-4a22-9b10-778899aabbcc")
        val CH_REM: UUID   = UUID.fromString("7a500005-1155-4a22-9b10-778899aabbcc")
        val CH_GAMES: UUID = UUID.fromString("7a500006-1155-4a22-9b10-778899aabbcc")
        val CH_CMD: UUID   = UUID.fromString("7a500007-1155-4a22-9b10-778899aabbcc")
        val CH_NOTIF: UUID = UUID.fromString("7a500008-1155-4a22-9b10-778899aabbcc")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }

    enum class ConnState { DISCONNECTED, SCANNING, CONNECTING, CONNECTED }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val btManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    private val adapter: BluetoothAdapter? get() = btManager.adapter

    private val _connState = MutableStateFlow(ConnState.DISCONNECTED)
    val connState: StateFlow<ConnState> = _connState

    private val _statusLog = MutableStateFlow("Bluetooth idle")
    val statusLog: StateFlow<String> = _statusLog

    private val _bondedDevice = MutableStateFlow(false)
    val bondedDevice: StateFlow<Boolean> = _bondedDevice

    private val _findKeyRinging = MutableStateFlow(false)
    val findKeyRinging: StateFlow<Boolean> = _findKeyRinging

    private val _rssi = MutableStateFlow<Int?>(null)
    val rssi: StateFlow<Int?> = _rssi

    private val _tinyKeyRssi = MutableStateFlow<Int?>(null)
    val tinyKeyRssi: StateFlow<Int?> = _tinyKeyRssi

    private val _dualSignalActive = MutableStateFlow(false)
    val dualSignalActive: StateFlow<Boolean> = _dualSignalActive

    private var rssiPollingActive = false
    private val rssiPollRunnable = object : Runnable {
        override fun run() {
            if (!rssiPollingActive) return
            val g = gatt
            if (g != null && _connState.value == ConnState.CONNECTED) {
                g.readRemoteRssi()
            }
            mainHandler.postDelayed(this, 220L)
        }
    }

    private val _discoveredNames = MutableStateFlow<List<BluetoothDevice>>(emptyList())
    val discoveredNames: StateFlow<List<BluetoothDevice>> = _discoveredNames

    var onRemoteRemindersReceived: ((String) -> Unit)? = null
    var onCommandReceived: ((String) -> Unit)? = null
    var onReadyForSync: (() -> Unit)? = null

    private data class QueuedWrite(
        val ch: BluetoothGattCharacteristic,
        val payload: ByteArray,
        val successLabel: String? = null,
        var retries: Int = 0
    )

    private var gatt: BluetoothGatt? = null
    private var negotiatedMtu = 23
    private val writeQueue = ArrayDeque<QueuedWrite>()
    private val descriptorQueue = ArrayDeque<BluetoothGattDescriptor>()
    private var activeWrite: QueuedWrite? = null
    private var writeInFlight = false
    private var descriptorInFlight = false
    private var scanActive = false
    private var manualDisconnect = false

    private var pendingAutoSync: (() -> Unit)? = null

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val dev = result.device ?: return
            val name = dev.name ?: result.scanRecord?.deviceName ?: ""
            if (name.contains("TinyKey", ignoreCase = true) ||
                result.scanRecord?.serviceUuids?.any { it.uuid == SVC_SYNC } == true
            ) {
                val cur = _discoveredNames.value.toMutableList()
                if (cur.none { it.address == dev.address }) {
                    cur.add(dev)
                    _discoveredNames.value = cur
                }
                if (_connState.value == ConnState.SCANNING) {
                    stopScan()
                    connectDevice(dev)
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanActive = false
            _connState.value = ConnState.DISCONNECTED
            _statusLog.value = "Scan failed ($errorCode)"
        }
    }

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun tryAutoConnectIfPermitted() {
        if (manualDisconnect) return
        if (_connState.value != ConnState.DISCONNECTED) return
        if (!hasConnectPermission()) return
        val ad = adapter ?: return
        if (!ad.isEnabled) return
        val bonded = ad.bondedDevices?.firstOrNull { (it.name ?: "").contains("TinyKey", ignoreCase = true) } ?: return
        _bondedDevice.value = true
        connectDevice(bonded, autoConnect = true)
    }

    fun startScanAndConnect(onReadySync: (() -> Unit)? = null) {
        manualDisconnect = false
        pendingAutoSync = onReadySync
        val ad = adapter
        if (ad == null || !ad.isEnabled) {
            _statusLog.value = "Enable phone Bluetooth first"
            return
        }

        // Check already bonded TinyKey first
        val bonded = ad.bondedDevices?.firstOrNull { (it.name ?: "").contains("TinyKey", ignoreCase = true) }
        if (bonded != null) {
            _bondedDevice.value = true
            connectDevice(bonded)
            return
        }

        if (scanActive) return
        _discoveredNames.value = emptyList()
        _connState.value = ConnState.SCANNING
        _statusLog.value = "Scanning for TinyKey..."

        val scanner = ad.bluetoothLeScanner ?: run {
            _connState.value = ConnState.DISCONNECTED
            _statusLog.value = "BLE scanner unavailable"
            return
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val filters = listOf(ScanFilter.Builder().setDeviceName("TinyKey").build())
        try {
            scanner.startScan(filters, settings, scanCallback)
        } catch (_: Exception) {
            scanner.startScan(null, settings, scanCallback)
        }
        scanActive = true
        mainHandler.postDelayed({
            if (scanActive && _connState.value == ConnState.SCANNING) {
                stopScan()
                _connState.value = ConnState.DISCONNECTED
                _statusLog.value = "TinyKey not found (turn BT ON on TinyKey)"
            }
        }, 12_000)
    }

    fun stopScan() {
        if (!scanActive) return
        scanActive = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) { }
    }

    fun connectDevice(device: BluetoothDevice, autoConnect: Boolean = false) {
        stopScan()
        gatt?.close()
        writeQueue.clear()
        activeWrite = null
        writeInFlight = false
        descriptorInFlight = false
        _connState.value = ConnState.CONNECTING
        _statusLog.value = if (autoConnect) "Auto-connecting TinyKey..." else "Connecting to ${device.name ?: device.address}..."
        _bondedDevice.value = (device.bondState == BluetoothDevice.BOND_BONDED)

        // Bond automatically so Android activates system HID Input profile (works with app closed)
        if (device.bondState == BluetoothDevice.BOND_NONE) {
            try {
                device.createBond()
            } catch (e: Exception) {
                Log.w(TAG, "createBond note: ${e.message}")
            }
        }
        gatt = device.connectGatt(context, autoConnect, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    fun disconnect() {
        manualDisconnect = true
        stopScan()
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        writeQueue.clear()
        activeWrite = null
        writeInFlight = false
        descriptorInFlight = false
        _connState.value = ConnState.DISCONNECTED
        _findKeyRinging.value = false
        _dualSignalActive.value = false
        _rssi.value = null
        _tinyKeyRssi.value = null
        stopRssiPolling()
        _statusLog.value = "Disconnected"
    }

    private fun refreshDeviceCache(g: BluetoothGatt) {
        try {
            val refresh = g.javaClass.getMethod("refresh")
            val res = refresh.invoke(g) as? Boolean
            Log.d(TAG, "refreshDeviceCache -> $res")
        } catch (e: Exception) {
            Log.w(TAG, "refreshDeviceCache unavailable: ${e.message}")
        }
    }

    private fun runPendingAutoSync() {
        val cb = pendingAutoSync ?: return
        pendingAutoSync = null
        Log.d(TAG, "Running pendingAutoSync")
        cb.invoke()
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            Log.d(TAG, "onConnectionStateChange status=$status newState=$newState dev=${g.device.address}")
            mainHandler.post {
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    _statusLog.value = "Discovering TinyKey services..."
                    refreshDeviceCache(g)
                    val mtuReq = g.requestMtu(247)
                    Log.d(TAG, "requestMtu(247) -> $mtuReq")
                    if (!mtuReq) g.discoverServices()
                } else {
                    _connState.value = ConnState.DISCONNECTED
                    _findKeyRinging.value = false
                    _dualSignalActive.value = false
                    _rssi.value = null
                    _tinyKeyRssi.value = null
                    stopRssiPolling()
                    _statusLog.value = "Disconnected (status=$status)"
                    writeQueue.clear()
                    activeWrite = null
                    writeInFlight = false
                    descriptorInFlight = false
                    g.close()
                    if (gatt === g) gatt = null
                    if (!manualDisconnect) {
                        mainHandler.postDelayed({ tryAutoConnectIfPermitted() }, 1500)
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            Log.d(TAG, "onMtuChanged mtu=$mtu status=$status")
            negotiatedMtu = if (status == BluetoothGatt.GATT_SUCCESS && mtu > 23) mtu else 23
            mainHandler.post {
                val disc = g.discoverServices()
                Log.d(TAG, "discoverServices -> $disc")
            }
        }

        override fun onServiceChanged(g: BluetoothGatt) {
            Log.d(TAG, "onServiceChanged -> rediscovering")
            mainHandler.post { g.discoverServices() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            Log.d(TAG, "onServicesDiscovered status=$status services=${g.services.size}")
            g.services.forEach { s ->
                Log.d(TAG, "  svc=${s.uuid} chars=${s.characteristics.map { it.uuid.toString().take(8) }}")
            }
            mainHandler.post {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    _statusLog.value = "Service discovery failed ($status)"
                    return@post
                }
                val svc = g.getService(SVC_SYNC)
                if (svc == null) {
                    _statusLog.value = "Connected (HID only - sync service missing)"
                    _connState.value = ConnState.CONNECTED
                    return@post
                }
                _connState.value = ConnState.CONNECTED
                _bondedDevice.value = (g.device.bondState == BluetoothDevice.BOND_BONDED)
                _statusLog.value = "Connected & Ready"

                // Enable notifications on REM & CMD sequentially via descriptorQueue before auto-sync
                descriptorQueue.clear()
                listOfNotNull(svc.getCharacteristic(CH_REM), svc.getCharacteristic(CH_CMD)).forEach { c ->
                    g.setCharacteristicNotification(c, true)
                    c.getDescriptor(CCCD_UUID)?.let { descriptorQueue.addLast(it) }
                }
                pumpDescriptorQueue(g)
            }
        }

        private fun pumpDescriptorQueue(g: BluetoothGatt) {
            if (descriptorQueue.isEmpty()) {
                descriptorInFlight = false
                runPendingAutoSync()
                onReadyForSync?.invoke()
                pumpQueue()
                return
            }
            val desc = descriptorQueue.removeFirst()
            descriptorInFlight = true
            val ok = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == 0
            } else {
                @Suppress("DEPRECATION")
                desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                @Suppress("DEPRECATION")
                g.writeDescriptor(desc)
            }
            Log.d(TAG, "writeDescriptor(CCCD ${desc.characteristic.uuid.toString().take(8)}) -> $ok")
            if (!ok) {
                pumpDescriptorQueue(g)
            } else {
                mainHandler.postDelayed({
                    if (descriptorInFlight) {
                        Log.w(TAG, "Descriptor write timeout; continuing")
                        descriptorInFlight = false
                        descriptorQueue.clear()
                        runPendingAutoSync()
                        onReadyForSync?.invoke()
                        pumpQueue()
                    }
                }, 1200)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            Log.d(TAG, "onDescriptorWrite uuid=${descriptor.uuid} status=$status")
            mainHandler.post {
                pumpDescriptorQueue(g)
            }
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            val txt = value.toString(Charsets.UTF_8)
            when (characteristic.uuid) {
                CH_REM -> mainHandler.post { onRemoteRemindersReceived?.invoke(txt) }
                CH_CMD -> mainHandler.post { handleCmdNotify(txt) }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                @Suppress("DEPRECATION")
                val txt = characteristic.value?.toString(Charsets.UTF_8) ?: return
                when (characteristic.uuid) {
                    CH_REM -> mainHandler.post { onRemoteRemindersReceived?.invoke(txt) }
                    CH_CMD -> mainHandler.post { handleCmdNotify(txt) }
                }
            }
        }

        private fun handleCmdNotify(txt: String) {
            val clean = txt.trim()
            if (clean.startsWith("RSSI:", ignoreCase = true)) {
                Log.d(TAG, "Return $clean")
                clean.substringAfter(":").trim().toIntOrNull()?.let { _tinyKeyRssi.value = it }
                return
            }
            when (clean.uppercase()) {
                "KEY_RING" -> _findKeyRinging.value = true
                "KEY_STOP" -> _findKeyRinging.value = false
            }
            onCommandReceived?.invoke(txt)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            Log.d(TAG, "onCharacteristicWrite uuid=${characteristic.uuid} status=$status")
            mainHandler.post {
                val finished = activeWrite
                activeWrite = null
                writeInFlight = false
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    finished?.successLabel?.let { _statusLog.value = it }
                } else {
                    _statusLog.value = "BLE write failed (GATT $status)"
                }
                pumpQueue()
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post { _rssi.value = rssi }
            }
        }
    }

    fun startRssiPolling() {
        if (rssiPollingActive) return
        rssiPollingActive = true
        mainHandler.removeCallbacks(rssiPollRunnable)
        mainHandler.post(rssiPollRunnable)
    }

    fun stopRssiPolling() {
        rssiPollingActive = false
        mainHandler.removeCallbacks(rssiPollRunnable)
    }

    private fun enqueueWrite(charUuid: UUID, data: ByteArray, successLabel: String? = null) {
        val g = gatt
        if (g == null) {
            _statusLog.value = "Not connected to TinyKey"
            return
        }
        val svc = g.getService(SVC_SYNC)
        if (svc == null) {
            _statusLog.value = "TinyKey sync service missing"
            return
        }
        val ch = svc.getCharacteristic(charUuid)
        if (ch == null) {
            _statusLog.value = "Missing GATT char ${charUuid.toString().take(8)}"
            return
        }
        writeQueue.addLast(QueuedWrite(ch, data, successLabel))
        pumpQueue()
    }

    private fun pumpQueue() {
        val g = gatt ?: return
        if (writeInFlight || descriptorInFlight || writeQueue.isEmpty()) return
        val item = writeQueue.removeFirst()
        writeInFlight = true
        activeWrite = item

        val writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        val code: Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            g.writeCharacteristic(item.ch, item.payload, writeType)
        } else {
            @Suppress("DEPRECATION")
            run {
                item.ch.writeType = writeType
                item.ch.value = item.payload
                if (g.writeCharacteristic(item.ch)) 0 else -1
            }
        }
        Log.d(TAG, "writeCharacteristic uuid=${item.ch.uuid.toString().take(8)} len=${item.payload.size} code=$code")
        if (code != 0) {
            writeInFlight = false
            activeWrite = null
            if (item.retries < 5) {
                item.retries++
                writeQueue.addFirst(item)
                mainHandler.postDelayed({ pumpQueue() }, 120)
            } else {
                _statusLog.value = "BLE write error (code=$code)"
            }
        }
    }

    fun syncTime(silent: Boolean = false) {
        val nowSec = (System.currentTimeMillis() / 1000L).toInt()
        val tzMin = (TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000L).toInt()
        val buf = byteArrayOf(
            (nowSec and 0xFF).toByte(),
            ((nowSec shr 8) and 0xFF).toByte(),
            ((nowSec shr 16) and 0xFF).toByte(),
            ((nowSec shr 24) and 0xFF).toByte(),
            (tzMin and 0xFF).toByte(),
            ((tzMin shr 8) and 0xFF).toByte()
        )
        if (!silent) _statusLog.value = "Syncing time..."
        enqueueWrite(CH_TIME, buf, if (silent) null else "Time synced to TinyKey")
    }

    fun syncFaceConfig(face: WatchFaceStyle, anim: HomeAnimStyle, use24h: Boolean, gamesMask: Int) {
        val cleanMask = gamesMask and ALL_GAMES_MASK
        val buf = byteArrayOf(
            face.id.toByte(),
            anim.id.toByte(),
            (if (use24h) 1 else 0).toByte(),
            (cleanMask and 0xFF).toByte(),
            ((cleanMask ushr 8) and 0xFF).toByte(),
            ((cleanMask ushr 16) and 0xFF).toByte()
        )
        _statusLog.value = "Sending ${face.label} config..."
        enqueueWrite(CH_FACE, buf, "Applied ${face.label} face")
    }

    fun sendCustomImage128x64(bytes1024: ByteArray) {
        if (bytes1024.size != OledBitmapEngine.BYTE_COUNT) return
        val len = bytes1024.size
        val crc = OledBitmapEngine.crc16Ccitt(bytes1024)
        _statusLog.value = "Uploading 128x64 face..."
        // 1. Start packet
        enqueueWrite(
            CH_IMG,
            byteArrayOf(
                0x01,
                (len and 0xFF).toByte(), ((len shr 8) and 0xFF).toByte(),
                (crc and 0xFF).toByte(), ((crc shr 8) and 0xFF).toByte()
            )
        )
        // 2. Data chunks sized safely to negotiated MTU
        val chunkPayload = maxOf(16, minOf(180, negotiatedMtu - 6))
        var off = 0
        while (off < len) {
            val take = minOf(chunkPayload, len - off)
            val pkt = ByteArray(3 + take)
            pkt[0] = 0x02
            pkt[1] = (off and 0xFF).toByte()
            pkt[2] = ((off shr 8) and 0xFF).toByte()
            System.arraycopy(bytes1024, off, pkt, 3, take)
            enqueueWrite(CH_IMG, pkt)
            off += take
        }
        // 3. Commit packet
        enqueueWrite(CH_IMG, byteArrayOf(0x03), "Sent 128x64 image (CRC 0x%04X)".format(crc))
    }

    fun syncReminders(items: List<ReminderItem>) {
        val sb = StringBuilder()
        for (item in items.take(10)) {
            val cleanText = item.text.replace("|", " ").replace("\n", " ").take(80)
            val cleanTime = item.timeStr.replace("|", "").take(6)
            sb.append(if (item.done) '1' else '0')
                .append('|').append(cleanTime)
                .append('|').append(cleanText).append('\n')
        }
        val bytes = sb.toString().toByteArray(Charsets.UTF_8)
        enqueueWrite(CH_REM, bytes, "Synced ${items.size} reminders")
    }

    fun syncNotifications(items: List<NotifEntry>) {
        val sb = StringBuilder()
        for (item in items.take(8)) {
            val app = item.app.replace("|", " ").replace("\n", " ").take(12)
            val title = item.title.replace("|", " ").replace("\n", " ").take(24)
            val body = item.body.replace("|", " ").replace("\n", " ").take(80)
            sb.append(app).append('|').append(title).append('|').append(body).append('\n')
        }
        val bytes = sb.toString().toByteArray(Charsets.UTF_8)
        enqueueWrite(CH_NOTIF, bytes, "Synced ${items.size} notifications")
    }

    fun syncGamesMask(mask: Int) {
        val clean = mask and ALL_GAMES_MASK
        val buf = byteArrayOf(
            (clean and 0xFF).toByte(),
            ((clean ushr 8) and 0xFF).toByte(),
            ((clean ushr 16) and 0xFF).toByte(),
            0
        )
        enqueueWrite(CH_GAMES, buf, "Updated games (${Integer.bitCount(clean)}/24)")
    }

    fun sendFindKeyCommand(ring: Boolean) {
        _findKeyRinging.value = ring
        val cmd = if (ring) "KEY_RING" else "KEY_STOP"
        enqueueWrite(
            CH_CMD,
            cmd.toByteArray(Charsets.UTF_8),
            if (ring) "Ringing TinyKey" else "Stopped TinyKey"
        )
    }

    fun setDualFinderEnabled(enabled: Boolean) {
        _dualSignalActive.value = enabled
        if (!enabled) _tinyKeyRssi.value = null
        if (_connState.value == ConnState.CONNECTED) {
            val cmd = if (enabled) "RSSI_ON" else "RSSI_OFF"
            enqueueWrite(CH_CMD, cmd.toByteArray(Charsets.UTF_8))
        }
    }
}
