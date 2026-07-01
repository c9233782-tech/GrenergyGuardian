package com.guardian.grenergy.ui

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.guardian.grenergy.LocaleHelper
import com.guardian.grenergy.Prefs
import com.guardian.grenergy.R
import com.guardian.grenergy.evidence.EvidenceStore
import com.guardian.grenergy.service.GuardianService

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var imgShield: ImageView
    private lateinit var tvBigStatus: TextView
    private lateinit var tvSubStatus: TextView
    private lateinit var tvLiveInfo: TextView
    private lateinit var tvDevice: TextView
    private lateinit var tvIncidents: TextView
    private lateinit var btnMain: MaterialButton
    private lateinit var btnDefense: Button

    private val ui = Handler(Looper.getMainLooper())
    private var scanDialog: AlertDialog? = null
    private var activeScanCb: ScanCallback? = null

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) onPermissionsReady()
            else toast(getString(R.string.allow_permissions))
        }
    private var pendingAction: (() -> Unit)? = null

    // Apply the chosen language to this Activity.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleHelper.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        prefs = Prefs(this)

        imgShield = findViewById(R.id.imgShield)
        tvBigStatus = findViewById(R.id.tvBigStatus)
        tvSubStatus = findViewById(R.id.tvSubStatus)
        tvLiveInfo = findViewById(R.id.tvLiveInfo)
        tvDevice = findViewById(R.id.tvDevice)
        tvIncidents = findViewById(R.id.tvIncidents)
        btnMain = findViewById(R.id.btnMain)
        btnDefense = findViewById(R.id.btnDefense)

        btnMain.setOnClickListener {
            if (GuardianService.running) { GuardianService.stop(this); toast(getString(R.string.protection_stopped)) }
            else withPermissions { startMonitoring() }
        }
        findViewById<Button>(R.id.btnScan).setOnClickListener { withPermissions { scanForDevices() } }
        findViewById<Button>(R.id.btnBattOpt).setOnClickListener { keepAliveSetup() }
        findViewById<Button>(R.id.btnPhone).setOnClickListener { setAlertPhone() }
        findViewById<Button>(R.id.btnView).setOnClickListener { viewIncidents() }
        findViewById<Button>(R.id.btnExport).setOnClickListener { exportEvidence() }
        findViewById<Button>(R.id.btnSelfTest).setOnClickListener { withPermissions { runSingleConnectionTest() } }
        findViewById<Button>(R.id.btnSettings).setOnClickListener { openSettings() }
        btnDefense.setOnClickListener {
            prefs.defenseMode = !prefs.defenseMode
            toast(getString(if (prefs.defenseMode) R.string.defense_on_toast else R.string.defense_off_toast))
        }

        refreshDeviceLabel()
        if (!prefs.languageChosen) promptLanguageFirstLaunch()
    }

    override fun onResume() { super.onResume(); ui.post(refresher) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(refresher) }
    override fun onDestroy() { stopActiveScan(); scanDialog?.dismiss(); super.onDestroy() }

    // ---- language ----

    private fun promptLanguageFirstLaunch() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.choose_language_title))
            .setMessage(getString(R.string.choose_language_msg))
            .setCancelable(false)
            .setPositiveButton(getString(R.string.lang_english)) { _, _ -> setLanguage("en") }
            .setNegativeButton(getString(R.string.lang_hindi)) { _, _ -> setLanguage("hi") }
            .show()
    }

    private fun setLanguage(lang: String) {
        prefs.language = lang
        recreate()
    }

    private fun openSettings() {
        val current = getString(if (prefs.language == "hi") R.string.lang_hindi else R.string.lang_english)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.settings_title))
            .setItems(arrayOf(getString(R.string.settings_language_current, current))) { _, _ -> showLanguagePicker() }
            .setNegativeButton(getString(R.string.close), null)
            .show()
    }

    private fun showLanguagePicker() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.settings_language))
            .setItems(arrayOf(getString(R.string.lang_english), getString(R.string.lang_hindi))) { _, which ->
                setLanguage(if (which == 0) "en" else "hi")
            }
            .show()
    }

    // ---- live status rendering ----

    private val refresher = object : Runnable {
        override fun run() {
            val running = GuardianService.running
            val connected = GuardianService.connected
            val s = GuardianService.lastStatus
            val defense = prefs.defenseMode

            var colorRes = R.color.grey
            var big = getString(R.string.status_off_title)
            var sub = getString(R.string.status_off_sub)
            var live: String? = null

            when {
                !running -> { /* defaults */ }
                s != null && (!s.dischargeMosOn || s.softwareLocked) -> {
                    colorRes = R.color.red
                    big = getString(R.string.status_powercut_title)
                    sub = getString(if (s.softwareLocked) R.string.status_locked_sub else R.string.status_cut_sub)
                    live = getString(R.string.live_battery_only, s.soc)
                }
                !connected -> {
                    colorRes = R.color.amber
                    big = getString(R.string.status_connecting_title)
                    sub = getString(R.string.status_connecting_sub)
                }
                defense && !GuardianService.holdingSlot -> {
                    colorRes = R.color.amber
                    big = getString(R.string.status_reconnecting_title)
                    sub = getString(R.string.status_reconnecting_sub)
                }
                s == null -> {
                    colorRes = R.color.green
                    big = getString(R.string.status_connected_title)
                    sub = getString(R.string.status_connected_sub)
                }
                else -> {
                    colorRes = R.color.green
                    big = getString(R.string.status_protected_title)
                    sub = getString(if (defense) R.string.status_protected_sub_defense else R.string.status_protected_sub_watch)
                    live = getString(if (defense) R.string.live_info_defense else R.string.live_info, s.soc)
                }
            }

            tvBigStatus.text = big
            tvSubStatus.text = sub
            imgShield.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, colorRes))
            if (live != null) { tvLiveInfo.text = live; tvLiveInfo.visibility = View.VISIBLE }
            else tvLiveInfo.visibility = View.GONE

            if (running) {
                btnMain.text = getString(R.string.btn_stop)
                btnMain.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.red))
            } else {
                btnMain.text = getString(R.string.btn_start)
                btnMain.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this@MainActivity, R.color.green))
            }

            refreshDeviceLabel()
            tvIncidents.text = getString(R.string.records_count, EvidenceStore(this@MainActivity).all().size)
            btnDefense.text = getString(if (prefs.defenseMode) R.string.defense_on else R.string.defense_off)

            ui.postDelayed(this, 1000)
        }
    }

    // ---- permissions ----

    private fun neededPermissions(): Array<String> {
        val p = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            p += Manifest.permission.BLUETOOTH_SCAN
            p += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            p += Manifest.permission.POST_NOTIFICATIONS
        if (prefs.smsEnabled) p += Manifest.permission.SEND_SMS
        return p.toTypedArray()
    }

    private fun withPermissions(action: () -> Unit) {
        val missing = neededPermissions().filter {
            checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) action()
        else { pendingAction = action; permissionLauncher.launch(missing.toTypedArray()) }
    }

    private fun onPermissionsReady() { pendingAction?.invoke(); pendingAction = null }

    // ---- live scanning box ----

    @SuppressLint("MissingPermission")
    private fun scanForDevices() {
        val scanner = BluetoothAdapter.getDefaultAdapter()?.bluetoothLeScanner
        if (scanner == null) { toast(getString(R.string.turn_on_bluetooth)); return }

        val macs = ArrayList<String>()
        val labels = ArrayList<String>()
        val listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        val view = layoutInflater.inflate(R.layout.dialog_scan, null)
        val listView = view.findViewById<ListView>(R.id.listDevices)
        listView.adapter = listAdapter
        listView.setOnItemClickListener { _, _, pos, _ ->
            prefs.bmsMac = macs[pos]
            prefs.bmsName = labels[pos].substringBefore("\n")
            stopActiveScan()
            scanDialog?.dismiss()
            refreshDeviceLabel()
            toast(getString(R.string.saved_press_start))
        }

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val mac = result.device.address ?: return
                if (macs.contains(mac)) return
                val name = runCatching { result.device.name }.getOrNull()
                    ?: result.scanRecord?.deviceName ?: "(unknown)"
                macs.add(mac)
                labels.add("$name\n$mac   ${result.rssi} dBm")
                ui.post { listAdapter.notifyDataSetChanged() }
            }
        }
        activeScanCb = cb
        runCatching { scanner.startScan(cb) }   // continuous — runs while the box is open

        scanDialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.select_battery_title))
            .setView(view)
            .setNegativeButton(getString(R.string.close)) { d, _ -> d.dismiss() }
            .setOnDismissListener { stopActiveScan() }
            .create()
        scanDialog?.show()
    }

    @SuppressLint("MissingPermission")
    private fun stopActiveScan() {
        val cb = activeScanCb ?: return
        runCatching { BluetoothAdapter.getDefaultAdapter()?.bluetoothLeScanner?.stopScan(cb) }
        activeScanCb = null
    }

    private fun refreshDeviceLabel() {
        val name = prefs.bmsName ?: prefs.bmsMac ?: getString(R.string.device_none)
        tvDevice.text = getString(R.string.device_label, name)
    }

    // ---- actions ----

    private fun startMonitoring() {
        if (prefs.bmsMac.isNullOrBlank()) { toast(getString(R.string.choose_battery_first)); return }
        GuardianService.start(this)
        toast(getString(R.string.protection_started))
    }

    private fun setAlertPhone() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_PHONE
            setText(prefs.alertPhone ?: "")
            hint = getString(R.string.sms_hint)
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.sms_title))
            .setMessage(getString(R.string.sms_msg))
            .setView(input)
            .setPositiveButton(getString(R.string.sms_save_enable)) { _, _ ->
                val num = input.text.toString().trim()
                prefs.alertPhone = num
                prefs.smsEnabled = num.isNotBlank()
                toast(getString(if (num.isNotBlank()) R.string.sms_enabled else R.string.sms_off))
            }
            .setNeutralButton(getString(R.string.sms_turn_off)) { _, _ -> prefs.smsEnabled = false; toast(getString(R.string.sms_off)) }
            .setNegativeButton(getString(R.string.cancel), null)
            .show()
    }

    private fun exportEvidence() {
        val report = EvidenceStore(this).buildReport()
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Rickshaw Guardian — evidence report")
            putExtra(Intent.EXTRA_TEXT, report)
        }
        startActivity(Intent.createChooser(share, getString(R.string.share_report)))
    }

    private fun viewIncidents() {
        val report = EvidenceStore(this).buildReport()
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.records_title))
            .setMessage(report)
            .setPositiveButton(getString(R.string.close), null)
            .setNeutralButton(getString(R.string.clear_all)) { _, _ ->
                AlertDialog.Builder(this)
                    .setMessage(getString(R.string.clear_confirm))
                    .setPositiveButton(getString(R.string.delete)) { _, _ -> EvidenceStore(this).clear(); toast(getString(R.string.cleared)) }
                    .setNegativeButton(getString(R.string.keep), null)
                    .show()
            }
            .show()
    }

    @SuppressLint("BatteryLife")
    private fun requestIgnoreBatteryOptimizations() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (pm.isIgnoringBatteryOptimizations(packageName)) { toast(getString(R.string.batt_already_allowed)); return }
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            .setData(Uri.parse("package:$packageName"))
        runCatching { startActivity(intent) }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun keepAliveSetup() {
        requestIgnoreBatteryOptimizations()
        val brand = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.keepalive_title, brand))
            .setMessage(getString(R.string.keepalive_msg, brand))
            .setPositiveButton(getString(R.string.open_guide)) { _, _ ->
                val b = Build.MANUFACTURER.lowercase()
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://dontkillmyapp.com/$b"))) }
                    .onFailure { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://dontkillmyapp.com"))) } }
            }
            .setNegativeButton(getString(R.string.close), null)
            .show()
    }

    @SuppressLint("MissingPermission")
    private fun runSingleConnectionTest() {
        val mac = prefs.bmsMac
        if (mac.isNullOrBlank()) { toast(getString(R.string.choose_battery_first)); return }
        if (!GuardianService.running || !GuardianService.connected) {
            toast(getString(R.string.lock_test_need_start)); return
        }
        val scanner = BluetoothAdapter.getDefaultAdapter()?.bluetoothLeScanner
        if (scanner == null) { toast(getString(R.string.turn_on_bluetooth)); return }
        var seen = false
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (result.device.address.equals(mac, ignoreCase = true)) seen = true
            }
        }
        toast(getString(R.string.lock_test_hint))
        scanner.startScan(cb)
        ui.postDelayed({
            runCatching { scanner.stopScan(cb) }
            AlertDialog.Builder(this@MainActivity)
                .setTitle(getString(R.string.lock_test_title))
                .setMessage(getString(if (!seen) R.string.lock_test_single else R.string.lock_test_multi))
                .setPositiveButton(getString(R.string.ok), null).show()
        }, 6000)
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
