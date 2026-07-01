package com.guardian.grenergy.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import com.guardian.grenergy.evidence.NearbyDevice

/**
 * Passive rolling scan of all nearby BLE devices. We never connect here — we only
 * remember address + name + signal strength + when last seen, so that the moment a
 * shutdown is detected we can snapshot every device that was physically close by.
 * Signal strength (RSSI) is a proxy for distance: higher = closer.
 */
class NearbyScanner {

    private data class Seen(val name: String?, var rssi: Int, var lastSeenMs: Long)
    private val seen = HashMap<String, Seen>()

    private val scanner = BluetoothAdapter.getDefaultAdapter()?.bluetoothLeScanner

    private val callback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val addr = result.device.address ?: return
            val name = runCatching { result.device.name }.getOrNull()
                ?: result.scanRecord?.deviceName
            synchronized(seen) {
                seen[addr] = Seen(name, result.rssi, System.currentTimeMillis())
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        runCatching { scanner?.startScan(null, settings, callback) }
    }

    @SuppressLint("MissingPermission")
    fun stop() = runCatching { scanner?.stopScan(callback) }

    /** Devices seen within the last [windowMs] milliseconds, nearest (strongest) first. */
    fun snapshot(windowMs: Long = 30_000): List<NearbyDevice> {
        val now = System.currentTimeMillis()
        return synchronized(seen) {
            seen.entries
                .filter { now - it.value.lastSeenMs <= windowMs }
                .map { NearbyDevice(it.key, it.value.name, it.value.rssi) }
                .sortedByDescending { it.rssi }
        }
    }
}
