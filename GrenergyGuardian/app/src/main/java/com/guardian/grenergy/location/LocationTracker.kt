package com.guardian.grenergy.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper

/**
 * Lightweight GPS tracker using the built-in LocationManager (no Google Play Services).
 * Exposes the most recent fix and the vehicle speed, so the detector can tell
 * "power cut while moving" (dangerous) from "power cut while parked" (normal).
 */
class LocationTracker(context: Context) : LocationListener {

    private val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    @Volatile var lastLocation: Location? = null
        private set

    /** Best available speed in km/h (uses fused fix speed, with a distance/time fallback). */
    @Volatile var speedKmh: Double = 0.0
        private set

    private var prev: Location? = null

    @SuppressLint("MissingPermission")
    fun start() {
        // Seed with last-known so we aren't blind for the first few seconds.
        lastLocation = runCatching {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        }.getOrNull()

        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        for (p in providers) {
            if (lm.isProviderEnabled(p)) {
                runCatching {
                    lm.requestLocationUpdates(p, 1000L, 0f, this, Looper.getMainLooper())
                }
            }
        }
    }

    fun stop() = runCatching { lm.removeUpdates(this) }

    override fun onLocationChanged(location: Location) {
        lastLocation = location
        val fixSpeed = if (location.hasSpeed()) location.speed.toDouble() else 0.0  // m/s
        val computed = prev?.let { p ->
            val dt = (location.time - p.time) / 1000.0
            if (dt > 0.3) p.distanceTo(location) / dt else 0.0
        } ?: 0.0
        speedKmh = maxOf(fixSpeed, computed) * 3.6
        prev = location
    }

    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}
    @Deprecated("Deprecated in API 29")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
}
