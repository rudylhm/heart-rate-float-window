package com.heartrateflowwindow.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.heartrateflowwindow.ConnState
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * 标准 BLE 心率服务客户端(HR50 走标准 0x180D/0x2A37,无需配对绑定):
 * 扫描 → 连接 → 订阅心率通知 → 解析 BPM → 断线自动重连(5s→10s→…→30s 封顶)。
 * 所有回调统一抛回主线程。调用方需保证已授予 BLUETOOTH_SCAN / BLUETOOTH_CONNECT。
 *
 * 扫描策略:
 * - 已绑定:只连 MAC 匹配的那台(HR50 摘下会休眠停止广播,戴上后周期重启的扫描会重新找到它);
 * - 未绑定:接受“广播了心率服务”或“名字像 HR50/HRM”的设备,连上后若发现没有心率服务则拉黑继续找。
 */
@SuppressLint("MissingPermission")
class HrBleClient(private val context: Context, private val listener: Listener) {

    interface Listener {
        fun onConnectionStateChanged(state: ConnState, deviceName: String?)
        fun onHeartRate(bpm: Int)

        /** 首次成功订阅到心率服务时回调,用于记住这台设备 */
        fun onDeviceBound(address: String, name: String)

        /** 读到了设备电量(0~100)。设备不提供标准电池服务时不会被调用 */
        fun onBatteryLevel(percent: Int)
    }

    @Volatile var targetAddress: String? = null
    @Volatile private var displayName: String? = null
    private val reconnectAttempts = AtomicInteger(0)
    private val rejected: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val stopped = AtomicBoolean(true)

    private val handler = Handler(Looper.getMainLooper())
    private val adapter: BluetoothAdapter?
        get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
    private var gatt: BluetoothGatt? = null
    private var scanning = false

    fun start() {
        stopped.set(false)
        reconnectAttempts.set(0)
        beginScan()
    }

    fun stop() {
        stopped.set(true)
        handler.removeCallbacksAndMessages(null)
        stopScan()
        closeGatt()
        notifyState(ConnState.IDLE, displayName)
    }

    // ---------- 扫描 ----------

    private fun beginScan() {
        if (stopped.get()) return
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) { // 蓝牙关着:稍后重试
            notifyState(ConnState.RECONNECTING, displayName)
            handler.postDelayed(::beginScan, 3000)
            return
        }
        if (scanning) return
        scanning = true
        notifyState(if (targetAddress == null) ConnState.SCANNING else ConnState.RECONNECTING, displayName)
        try {
            // 不设系统过滤器、在回调里自己匹配:部分心率带不在广播包里带 0x180D
            scanner.startScan(
                null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                scanCallback
            )
        } catch (e: Exception) {
            Log.w(TAG, "startScan failed", e)
            scanning = false
            handler.postDelayed(::beginScan, 3000)
            return
        }
        // 心率带休眠时不会广播;周期性重启扫描,保证戴上后能被找到
        handler.postDelayed({ if (scanning) { stopScan(); beginScan() } }, 25_000)
    }

    private fun stopScan() {
        if (!scanning) return
        scanning = false
        try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (stopped.get() || !scanning) return
            val addr = result.device.address
            val name = result.device.name ?: result.scanRecord?.deviceName
            val hasHrService = result.scanRecord?.serviceUuids?.any { it.uuid == HR_SERVICE } == true
            val target = targetAddress
            val match = when {
                // 绑定设备不受 rejected 影响:服务发现偶发异常不应把已绑定的心率带永久拉黑
                target != null -> addr == target
                addr in rejected -> false
                hasHrService -> true
                name != null && name.uppercase().contains("HR") -> true
                else -> false
            }
            if (!match) return
            displayName = name ?: addr
            stopScan()
            connect(result.device)
        }

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan failed: $errorCode")
            scanning = false
            handler.postDelayed(::beginScan, 3000)
        }
    }

    // ---------- 连接 ----------

    private fun connect(device: BluetoothDevice) {
        notifyState(ConnState.CONNECTING, displayName ?: device.name)
        closeGatt()
        try {
            gatt = device.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) throw IllegalStateException("connectGatt 返回 null")
        } catch (e: Exception) {
            Log.w(TAG, "connectGatt failed", e)
            scheduleReconnect()
        }
    }

    private fun closeGatt() {
        try { gatt?.close() } catch (_: Exception) {}
        gatt = null
    }

    private fun scheduleReconnect() {
        if (stopped.get()) return
        val n = reconnectAttempts.incrementAndGet()
        val delay = (5_000L * n).coerceAtMost(30_000L)
        notifyState(ConnState.RECONNECTING, displayName)
        handler.postDelayed({ if (!stopped.get()) { stopScan(); beginScan() } }, delay)
    }

    private fun notifyState(state: ConnState, name: String?) {
        handler.post { listener.onConnectionStateChanged(state, name) }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (g !== gatt) return // 过期连接的迟到事件:丢弃,防止误关新连接
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    val ok = try { g.discoverServices() } catch (_: Exception) { false }
                    if (!ok) scheduleReconnect()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    closeGatt()
                    if (!stopped.get()) scheduleReconnect()
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g !== gatt) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                g.disconnect()
                return
            }
            val ch = g.getService(HR_SERVICE)?.getCharacteristic(HR_MEASUREMENT)
            if (ch == null) { // 不是标准心率设备:拉黑并继续找
                rejected.add(g.device.address)
                g.disconnect()
                return
            }
            g.setCharacteristicNotification(ch, true)
            val desc = ch.getDescriptor(CCC_DESCRIPTOR)
            if (desc == null ||
                g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) != BluetoothStatusCodes.SUCCESS
            ) {
                g.disconnect()
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (g !== gatt || descriptor.uuid != CCC_DESCRIPTOR) return
            if (status == BluetoothGatt.GATT_SUCCESS) {
                reconnectAttempts.set(0)
                rejected.clear()
                targetAddress = g.device.address
                val name = g.device.name ?: g.device.address
                handler.post { listener.onDeviceBound(g.device.address, name) }
                notifyState(ConnState.CONNECTED, name)
                readBattery(g) // 订阅完成后读一次电量;设备不提供就算了
            } else {
                g.disconnect()
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (g !== gatt) return
            if (characteristic.uuid == HR_MEASUREMENT) {
                parseBpm(value)?.let { bpm -> handler.post { listener.onHeartRate(bpm) } }
            }
        }

        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            if (g !== gatt || characteristic.uuid != BATTERY_LEVEL) return
            val level = if (status == BluetoothGatt.GATT_SUCCESS && value.isNotEmpty()) (value[0].toInt() and 0xFF) else -1
            if (level in 0..100) handler.post { listener.onBatteryLevel(level) }
        }
    }

    // ---------- 电量(标准电池服务 0x180F / Battery Level 0x2A19,一个字节,0~100) ----------

    @Suppress("DEPRECATION") // 读特征值目前只有这一个重载(API 33 起标记为过时,但没有替代的重载)
    private fun readBattery(g: BluetoothGatt) {
        val ch = try {
            g.getService(BATTERY_SERVICE)?.getCharacteristic(BATTERY_LEVEL)
        } catch (e: Exception) {
            null
        } ?: return
        try {
            g.readCharacteristic(ch)
        } catch (e: Exception) {
            Log.w(TAG, "readCharacteristic(battery) failed", e)
        }
    }

    // ---------- 解析 Heart Rate Measurement(0x2A37) ----------

    private fun parseBpm(v: ByteArray): Int? {
        if (v.isEmpty()) return null
        val flags = v[0].toInt()
        val bpm = if (flags and 0x01 != 0) { // bit0:心率字段是 UINT16
            if (v.size < 3) return null
            (v[1].toInt() and 0xFF) or ((v[2].toInt() and 0xFF) shl 8)
        } else {
            if (v.size < 2) return null
            v[1].toInt() and 0xFF
        }
        return if (bpm in 25..250) bpm else null // 过滤异常值(电极干燥时的 0 等)
    }

    companion object {
        private const val TAG = "HrBleClient"
        val HR_SERVICE: UUID = UUID.fromString("0000180d-0000-1000-8000-00805f9b34fb")
        val HR_MEASUREMENT: UUID = UUID.fromString("00002a37-0000-1000-8000-00805f9b34fb")
        private val BATTERY_SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
        private val BATTERY_LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")
        private val CCC_DESCRIPTOR: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    }
}
