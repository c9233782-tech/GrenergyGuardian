package com.guardian.grenergy.evidence

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Append-only, tamper-evident-ish evidence log stored in the app's private files dir.
 * One JSON object per line (JSONL) so a corrupt tail never destroys earlier records.
 */
class EvidenceStore(context: Context) {

    private val file = File(context.filesDir, "incidents.jsonl")

    @Synchronized
    fun add(incident: Incident) {
        file.appendText(incident.toJson().toString() + "\n")
    }

    @Synchronized
    fun all(): List<Incident> {
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { line ->
            if (line.isBlank()) null
            else runCatching { Incident.fromJson(org.json.JSONObject(line)) }.getOrNull()
        }
    }

    @Synchronized
    fun clear() {
        if (file.exists()) file.delete()
    }

    /** Build a human-readable report suitable for attaching to an FIR / complaint. */
    fun buildReport(): String {
        val items = all().sortedByDescending { it.timestampMs }
        val sb = StringBuilder()
        sb.appendLine("RICKSHAW GUARDIAN — SHUTDOWN EVIDENCE REPORT")
        sb.appendLine("Generated: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(System.currentTimeMillis())}")
        sb.appendLine("Total incidents recorded: ${items.size}")
        sb.appendLine("=".repeat(60))
        items.forEachIndexed { i, e ->
            sb.appendLine()
            sb.appendLine("INCIDENT #${i + 1}")
            sb.appendLine("  Time            : ${e.isoTime}")
            sb.appendLine("  Reason          : ${e.reason}")
            sb.appendLine("  Vehicle speed   : ${"%.1f".format(e.movingKmh)} km/h (moving when power was cut)")
            sb.appendLine("  Location        : " +
                if (e.latitude != null) "${e.latitude}, ${e.longitude} (±${e.gpsAccuracyM?.toInt()}m)  " +
                    "https://maps.google.com/?q=${e.latitude},${e.longitude}" else "unavailable")
            sb.appendLine("  Battery (BMS)   : ${e.bmsMac ?: "?"}  |  ${"%.2f".format(e.voltage)}V  ${"%.2f".format(e.current)}A  SOC ${e.soc}%")
            sb.appendLine("  Discharge MOSFET: ${if (e.dischargeMosOn) "ON" else "OFF (motor power cut)"}")
            sb.appendLine("  Software lock   : ${if (e.softwareLocked) "YES — remote lock command took effect" else "no"}")
            if (e.activeProtections.isNotEmpty())
                sb.appendLine("  BMS flags       : ${e.activeProtections.joinToString(", ")}")
            sb.appendLine("  Bluetooth devices in range at that instant (nearest first = likely source):")
            if (e.nearbyDevices.isEmpty()) sb.appendLine("      (none captured)")
            else e.nearbyDevices.sortedByDescending { it.rssi }.forEach {
                sb.appendLine("      ${it.address}  ${it.name ?: ""}  signal ${it.rssi} dBm")
            }
        }
        sb.appendLine()
        sb.appendLine("=".repeat(60))
        sb.appendLine("Note: Bluetooth addresses may be randomised by the sender's phone.")
        sb.appendLine("A device address that recurs across multiple incidents is strong evidence of a repeat source.")
        return sb.toString()
    }
}
