package com.guardian.grenergy.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import com.guardian.grenergy.protocol.BmsStatus
import com.guardian.grenergy.protocol.FrameReassembler
import com.guardian.grenergy.protocol.JbdProtocol
import java.util.UUID

/**
 * Read-only BLE monitor with a research-hardened "Defense Mode" (connection occupation).
 *
 * The BMS BLE module (HM-10 / CC254x class, service 0xFFE0/0xFF00) is single-connection and
 * stops advertising while connected — so while Guardian holds the link, an attacker can't
 * connect and therefore can't send the lock/discharge-off command.
 *
 * Hardening applied (from the BLE engineering study):
 *  - ONE persistent, MAC-filtered, low-latency scan (never restarted) so we (a) never hit
 *    Android's 5-scans/30s throttle and (b) POUNCE the instant the BMS re-advertises =
 *    win the "first-to-connect-wins" race. Reconnect only fires from a scan sighting
 *    (autoConnect=false + active scan is the fastest reliable pattern).
 *  - GATT 133 / error disconnects get a ~600 ms settle before we retry (avoids 133 storms).
 *  - Intrusion/jamming heuristics: strong RSSI right before a drop, and >=3 drops in 60 s,
 *    are treated as a likely forced-disconnect attack.
 *  - HIGH connection priority + partial wakelock so Doze can't stall the link.
 * It NEVER writes control/lock/password commands.
 */
@SuppressLint("MissingPermission")
class BleMonitor(
    private val context: Context,
    private val mac: String,
    private val pollMs: Long = 1500,
    private val defenseMode: Boolean = false,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(status: BmsStatus)
        fun onConnectionChange(connected: Boolean)
        fun onLog(msg: String)
        fun onIntrusionSuspected(reason: String) {}
        fun onOccupationState(holding: Boolean, dropCount: Int, lastGapMs: Long) {}
    }

    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        val SERVICES = listOf(uuid("0000ffe0"), uuid("0000ff00"))
        val NOTIFY_CHARS = listOf(uuid("0000ffe1"), uuid("0000ff01"))
        val WRITE_CHARS = listOf(uuid("0000ffe1"), uuid("0000ff02"))
        fun uuid(prefix: String): UUID = UUID.fromString("$prefix-0000-1000-8000-00805f9b34fb")

        const val SETTLE_AFTER_ERROR_MS = 600L      // let the stack recover after GATT 133/timeout
        const val INTRUSION_UNREACHABLE_MS = 4000L  // gone this long while BT works => suspect takeover
        const val STRONG_RSSI = -70                 // dBm; stronger than this = not a range problem
        const val JAM_ALARM_COOLDOWN_MS = 30_000L
        const val FALLBACK_CONNECT_AFTER_MS = 6000L // if scan-pounce hasn't worked, try a direct connect
    }

    private val adapter: BluetoothAdapter? = BluetoothAdapter.getDefaultAdapter()
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val reassembler = FrameReassembler()

    private val thread = HandlerThread("ble-monitor").apply { start() }
    private val handler = Handler(thread.looper)
    @Volatile private var running = false
    private var wakeLock: PowerManager.WakeLock? = null

    // occupation / intrusion bookkeeping
    private var dropCount = 0
    private var disconnectedSinceMs = 0L
    private var intrusionFlagged = false
    private var scanning = false
    private var lastRssi = 0
    private var lastRssiMs = 0L
    private var lastJamAlarmMs = -JAM_ALARM_COOLDOWN_MS
    private val dropTimestamps = ArrayDeque<Long>()

    private var startMs = 0L
    private fun elapsed(): Long = System.currentTimeMillis() - startMs

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            requestBasicInfo()
            runCatching { gatt?.readRemoteRssi() }   // feeds the intrusion heuristic
            handler.postDelayed(this, pollMs)
        }
    }

    // Defense watchdog: takeover detection + recovery if the scan/link gets stuck.
    private val watchdog = object : Runnable {
        override fun run() {
            if (!running || !defenseMode) return
            if (gatt == null && disconnectedSinceMs > 0L) {
                val gone = elapsed() - disconnectedSinceMs
                val btOn = adapter?.isEnabled == true
                if (!scanning && btOn) startScan()                       // scan died? revive it
                if (!intrusionFlagged && btOn && gone > INTRUSION_UNREACHABLE_MS) {
                    intrusionFlagged = true
                    val strongBefore = lastRssi > STRONG_RSSI && (elapsed() - lastRssiMs) < 6000
                    val why = if (strongBefore)
                        "strong signal then sudden loss and can't reconnect"
                    else "battery unreachable while Bluetooth is working"
                    listener.onIntrusionSuspected("$why — the connection slot may be held by another device.")
                }
                if (btOn && gone > FALLBACK_CONNECT_AFTER_MS) connect(immediate = true) // fallback if scan missed it
            }
            handler.postDelayed(this, 1000)
        }
    }

    fun start() {
        running = true
        startMs = System.currentTimeMillis()
        acquireWakeLock()
        if (defenseMode) {
            startScan()                                   // ONE persistent scan; pounce handles all connects
            handler.postDelayed(watchdog, 1000)
        } else {
            connect(immediate = true)
        }
    }

    fun stop() {
        running = false
        handler.removeCallbacksAndMessages(null)
        stopScan()
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
        reassembler.reset()
        releaseWakeLock()
    }

    // ---------- connection ----------

    private fun connect(immediate: Boolean = false) {
        if (!running || gatt != null) return
        val dev = runCatching { adapter?.getRemoteDevice(mac) }.getOrNull() ?: return
        if (!immediate) listener.onLog("Connecting to BMS $mac …")
        reassembler.reset()
        gatt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            dev.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        else dev.connectGatt(context, false, callback)
    }

    private fun requestBasicInfo() {
        val g = gatt ?: return
        val ch = writeChar ?: return
        val data = JbdProtocol.REQUEST_BASIC_INFO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val type = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0)
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            else BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            g.writeCharacteristic(ch, data, type)
        } else {
            @Suppress("DEPRECATION") run { ch.value = data; g.writeCharacteristic(ch) }
        }
    }

    private fun recentDrops(): Int {
        val cutoff = elapsed() - 60_000
        while (dropTimestamps.isNotEmpty() && dropTimestamps.first() < cutoff) dropTimestamps.removeFirst()
        return dropTimestamps.size
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                val gap = if (disconnectedSinceMs > 0L) elapsed() - disconnectedSinceMs else 0L
                disconnectedSinceMs = 0L
                intrusionFlagged = false
                listener.onConnectionChange(true)
                listener.onOccupationState(true, dropCount, gap)
                listener.onLog(if (gap in 1..5000) "Re-took slot in ${gap}ms" else "Connected")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                    g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.discoverServices()
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                writeChar = null
                runCatching { g.close() }
                if (gatt === g) gatt = null
                handler.removeCallbacks(pollRunnable)
                if (disconnectedSinceMs == 0L) {
                    dropCount++
                    disconnectedSinceMs = elapsed()
                    dropTimestamps.addLast(elapsed())
                }
                listener.onConnectionChange(false)
                listener.onOccupationState(false, dropCount, 0)

                // Jamming/attack pattern: repeated drops in a short window.
                val recent = recentDrops()
                if (defenseMode && recent >= 3 && elapsed() - lastJamAlarmMs > JAM_ALARM_COOLDOWN_MS) {
                    lastJamAlarmMs = elapsed()
                    listener.onIntrusionSuspected(
                        "Repeated disconnects ($recent in 60s) — possible RF jamming or takeover attempts.")
                }

                if (defenseMode) {
                    // Persistent scan will pounce when the BMS re-advertises. On a GATT error,
                    // give the stack a moment before we let anything reconnect.
                    if (status == 133 || status == 8 /*link loss*/) {
                        stopScan()
                        handler.postDelayed({ if (running && !scanning) startScan() }, SETTLE_AFTER_ERROR_MS)
                    } else if (!scanning) startScan()
                } else {
                    handler.postDelayed({ connect() }, 4000)
                }
            }
        }

        override fun onReadRemoteRssi(g: BluetoothGatt, rssi: Int, status: Int) {
            if (status == BluetoothGatt.GATT_SUCCESS) { lastRssi = rssi; lastRssiMs = elapsed() }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) { listener.onLog("Service discovery failed"); return }
            for (i in SERVICES.indices) {
                val svc = g.getService(SERVICES[i]) ?: continue
                val notify = svc.getCharacteristic(NOTIFY_CHARS[i])
                val write = svc.getCharacteristic(WRITE_CHARS[i])
                if (notify != null && write != null) {
                    writeChar = write
                    enableNotifications(g, notify)
                    return
                }
            }
            listener.onLog("No known BMS service found")
        }

        private fun enableNotifications(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            g.setCharacteristicNotification(ch, true)
            val cccd = ch.getDescriptor(CCCD) ?: run { startPolling(); return }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            } else {
                @Suppress("DEPRECATION") run {
                    cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    g.writeDescriptor(cccd)
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            startPolling()
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray
        ) = handleIncoming(value)

        @Deprecated("Deprecated in API 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") handleIncoming(ch.value ?: ByteArray(0))
        }
    }

    private fun startPolling() {
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
    }

    private fun handleIncoming(bytes: ByteArray) {
        for (frame in reassembler.feed(bytes)) {
            JbdProtocol.parseBasicInfo(frame)?.let { listener.onStatus(it) }
        }
    }

    // ---------- defense: one persistent MAC-filtered scan that pounces ----------

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            // Filtered to our MAC, so any result IS the BMS advertising = slot is free.
            if (running && gatt == null) connect(immediate = true)
        }
    }

    private fun startScan() {
        val scanner = adapter?.bluetoothLeScanner ?: return
        runCatching {
            val filters = listOf(ScanFilter.Builder().setDeviceAddress(mac).build())
            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(filters, settings, scanCb)
        }.onSuccess { scanning = true }
    }

    private fun stopScan() {
        if (!scanning) return
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCb) }
        scanning = false
    }

    // ---------- wakelock ----------

    private fun acquireWakeLock() {
        if (wakeLock != null) return
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "guardian:ble-occupation").apply {
            setReferenceCounted(false)
            runCatching { acquire() }
        }
    }

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        wakeLock = null
    }
}
