package com.guardian.grenergy.evidence

import org.json.JSONArray
import org.json.JSONObject

/** A nearby Bluetooth device seen at the moment of an incident (candidate attacker). */
data class NearbyDevice(
    val address: String,
    val name: String?,
    val rssi: Int
) {
    fun toJson(): JSONObject = JSONObject()
        .put("address", address)
        .put("name", name ?: "")
        .put("rssi", rssi)

    companion object {
        fun fromJson(o: JSONObject) = NearbyDevice(
            o.optString("address"), o.optString("name").ifEmpty { null }, o.optInt("rssi")
        )
    }
}

/**
 * One recorded shutdown incident — the forensic record that turns
 * "the battery just died" into a timestamped, located, witnessed event.
 */
data class Incident(
    val timestampMs: Long,
    val isoTime: String,
    val reason: String,          // e.g. "DISCHARGE_MOSFET_OFF while moving"
    val movingKmh: Double,       // vehicle speed at the instant power was cut
    val latitude: Double?,
    val longitude: Double?,
    val gpsAccuracyM: Float?,
    val bmsMac: String?,
    val voltage: Double,
    val current: Double,
    val soc: Int,
    val dischargeMosOn: Boolean,
    val chargeMosOn: Boolean,
    val softwareLocked: Boolean,
    val activeProtections: List<String>,
    val nearbyDevices: List<NearbyDevice>
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("timestampMs", timestampMs)
        put("isoTime", isoTime)
        put("reason", reason)
        put("movingKmh", movingKmh)
        put("latitude", latitude ?: JSONObject.NULL)
        put("longitude", longitude ?: JSONObject.NULL)
        put("gpsAccuracyM", gpsAccuracyM ?: JSONObject.NULL)
        put("bmsMac", bmsMac ?: "")
        put("voltage", voltage)
        put("current", current)
        put("soc", soc)
        put("dischargeMosOn", dischargeMosOn)
        put("chargeMosOn", chargeMosOn)
        put("softwareLocked", softwareLocked)
        put("activeProtections", JSONArray(activeProtections))
        put("nearbyDevices", JSONArray().apply { nearbyDevices.forEach { put(it.toJson()) } })
    }

    companion object {
        fun fromJson(o: JSONObject): Incident {
            val prot = ArrayList<String>()
            o.optJSONArray("activeProtections")?.let { for (i in 0 until it.length()) prot.add(it.getString(i)) }
            val near = ArrayList<NearbyDevice>()
            o.optJSONArray("nearbyDevices")?.let { for (i in 0 until it.length()) near.add(NearbyDevice.fromJson(it.getJSONObject(i))) }
            return Incident(
                timestampMs = o.optLong("timestampMs"),
                isoTime = o.optString("isoTime"),
                reason = o.optString("reason"),
                movingKmh = o.optDouble("movingKmh", 0.0),
                latitude = if (o.isNull("latitude")) null else o.optDouble("latitude"),
                longitude = if (o.isNull("longitude")) null else o.optDouble("longitude"),
                gpsAccuracyM = if (o.isNull("gpsAccuracyM")) null else o.optDouble("gpsAccuracyM").toFloat(),
                bmsMac = o.optString("bmsMac").ifEmpty { null },
                voltage = o.optDouble("voltage", 0.0),
                current = o.optDouble("current", 0.0),
                soc = o.optInt("soc"),
                dischargeMosOn = o.optBoolean("dischargeMosOn"),
                chargeMosOn = o.optBoolean("chargeMosOn"),
                softwareLocked = o.optBoolean("softwareLocked"),
                activeProtections = prot,
                nearbyDevices = near
            )
        }
    }
}
