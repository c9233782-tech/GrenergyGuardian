package com.guardian.grenergy.service

import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.guardian.grenergy.LocaleHelper
import com.guardian.grenergy.Prefs
import com.guardian.grenergy.R
import com.guardian.grenergy.alert.Alerter
import com.guardian.grenergy.ble.BleMonitor
import com.guardian.grenergy.ble.NearbyScanner
import com.guardian.grenergy.detect.ShutdownDetector
import com.guardian.grenergy.evidence.EvidenceStore
import com.guardian.grenergy.evidence.Incident
import com.guardian.grenergy.location.LocationTracker
import com.guardian.grenergy.protocol.BmsStatus
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * The always-on watchdog. Runs as a foreground service so Android won't kill it
 * while the rider is on the road. Purely observational: monitors the BMS read-only,
 * detects a dangerous cut, and records/alerts — it never controls the battery.
 */
class GuardianService : Service(), BleMonitor.Listener {

    companion object {
        // Live state the UI polls (kept simple + dependency-free).
        @Volatile var running = false; private set
        @Volatile var connected = false; private set
        @Volatile var lastStatus: BmsStatus? = null; private set
        @Volatile var speedKmh: Double = 0.0; private set
        @Volatile var lastLog: String = ""; private set
        @Volatile var holdingSlot = false; private set
        @Volatile var dropCount = 0; private set

        fun start(ctx: Context) {
            val i = Intent(ctx, GuardianService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ctx.startForegroundService(i)
            else ctx.startService(i)
        }
        fun stop(ctx: Context) = ctx.stopService(Intent(ctx, GuardianService::class.java))
    }

    private lateinit var alerter: Alerter
    private lateinit var store: EvidenceStore
    private lateinit var location: LocationTracker
    private lateinit var scanner: NearbyScanner
    private val detector = ShutdownDetector()
    private var monitor: BleMonitor? = null
    private val iso = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    /** Recover fast if Bluetooth is toggled/reset: re-take the slot the moment it returns. */
    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_OFF -> {
                    holdingSlot = false
                    updateStatus(getString(R.string.svc_bt_off))
                }
                BluetoothAdapter.STATE_ON -> {
                    updateStatus(getString(R.string.svc_bt_on))
                    restartMonitor()
                }
            }
        }
    }

    private fun restartMonitor() {
        val mac = Prefs(this).bmsMac
        if (mac.isNullOrBlank()) return
        monitor?.stop()
        detector.reset()
        monitor = BleMonitor(this, mac, defenseMode = Prefs(this).defenseMode, listener = this)
            .also { it.start() }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        alerter = Alerter(this).also { it.ensureChannels() }
        store = EvidenceStore(this)
        location = LocationTracker(this)
        scanner = NearbyScanner()
        ContextCompat.registerReceiver(
            this, btReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat(getString(R.string.svc_starting))
        val mac = Prefs(this).bmsMac
        if (mac.isNullOrBlank()) {
            updateStatus(getString(R.string.svc_no_battery))
            return START_STICKY
        }
        running = true
        location.start()
        scanner.start()
        detector.reset()
        monitor?.stop()
        monitor = BleMonitor(this, mac, defenseMode = Prefs(this).defenseMode, listener = this)
            .also { it.start() }
        updateStatus(getString(if (Prefs(this).defenseMode) R.string.svc_defense_on else R.string.svc_monitoring))
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        connected = false
        runCatching { unregisterReceiver(btReceiver) }
        monitor?.stop()
        location.stop()
        scanner.stop()
        super.onDestroy()
    }

    // ---- BleMonitor.Listener ----

    override fun onStatus(status: BmsStatus) {
        lastStatus = status
        speedKmh = location.speedKmh
        val trigger = detector.onSample(status, speedKmh, System.currentTimeMillis())
        if (trigger != null) recordIncident(status, trigger)
        val flag = if (status.dischargeMosOn) "OK" else "DISCHARGE OFF"
        val shield = if (Prefs(this).defenseMode) (if (holdingSlot) "🛡 " else "⚠ ") else ""
        updateStatus(shield + "V=%.1f I=%.1f SOC=%d%% [%s] %.0f km/h"
            .format(status.totalVoltage, status.current, status.soc, flag, speedKmh))
    }

    override fun onConnectionChange(connectedNow: Boolean) {
        connected = connectedNow
    }

    override fun onOccupationState(holding: Boolean, drops: Int, lastGapMs: Long) {
        holdingSlot = holding
        dropCount = drops
        if (!holding && Prefs(this).defenseMode)
            updateStatus("⚠ Slot lost — racing to re-grab it… (drops: $drops)")
    }

    override fun onIntrusionSuspected(reason: String) {
        alerter.raiseIntrusionAlarm(reason)
        recordIntrusion(reason)
    }

    override fun onLog(msg: String) { lastLog = msg }

    private fun recordIntrusion(reason: String) {
        val loc = location.lastLocation
        val s = lastStatus
        store.add(Incident(
            timestampMs = System.currentTimeMillis(),
            isoTime = iso.format(System.currentTimeMillis()),
            reason = "INTRUSION: $reason",
            movingKmh = speedKmh,
            latitude = loc?.latitude, longitude = loc?.longitude, gpsAccuracyM = loc?.accuracy,
            bmsMac = Prefs(this).bmsMac,
            voltage = s?.totalVoltage ?: 0.0, current = s?.current ?: 0.0, soc = s?.soc ?: 0,
            dischargeMosOn = s?.dischargeMosOn ?: false, chargeMosOn = s?.chargeMosOn ?: false,
            softwareLocked = s?.softwareLocked ?: false,
            activeProtections = s?.activeProtections ?: emptyList(),
            nearbyDevices = scanner.snapshot()
        ))
    }

    private fun recordIncident(status: BmsStatus, t: ShutdownDetector.Trigger) {
        val loc = location.lastLocation
        val incident = Incident(
            timestampMs = System.currentTimeMillis(),
            isoTime = iso.format(System.currentTimeMillis()),
            reason = t.reason,
            movingKmh = t.movingKmh,
            latitude = loc?.latitude,
            longitude = loc?.longitude,
            gpsAccuracyM = loc?.accuracy,
            bmsMac = Prefs(this).bmsMac,
            voltage = status.totalVoltage,
            current = status.current,
            soc = status.soc,
            dischargeMosOn = status.dischargeMosOn,
            chargeMosOn = status.chargeMosOn,
            softwareLocked = status.softwareLocked,
            activeProtections = status.activeProtections,
            nearbyDevices = scanner.snapshot()
        )
        store.add(incident)
        alerter.raiseShutdownAlarm(incident)
    }

    private fun startForegroundCompat(text: String) {
        val notif = alerter.statusNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            startForeground(Alerter.STATUS_NOTIF_ID, notif, type)
        } else {
            startForeground(Alerter.STATUS_NOTIF_ID, notif)
        }
    }

    private fun updateStatus(text: String) {
        getSystemService(android.app.NotificationManager::class.java)
            .notify(Alerter.STATUS_NOTIF_ID, alerter.statusNotification(text))
    }
}
