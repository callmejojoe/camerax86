package com.example.camerax86.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import com.example.camerax86.logging.CameraLog
import com.example.camerax86.logging.LogLevel

/** Older than this, and the phone may be somewhere else by now. */
private const val VALID_NS = 5 * 60 * 1_000_000_000L
private const val INTERVAL_MS = 10_000L
private const val DISTANCE_M = 5f

/**
 * Keeps track of where the phone is, but only between [start] and [stop]. The position never goes
 * into the log. Main thread only.
 */
class PlaceFinder(private val context: Context, private val log: CameraLog) {
    private val manager = context.getSystemService(LocationManager::class.java)
    private var latest: Location? = null
    private var running = false

    /** Approximate is enough. Without it nothing happens. */
    val isAllowed get() = Permissions.any { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    /** The switch in the phone's own settings. */
    val isTurnedOn get() = manager.isLocationEnabled

    /** Null if it isn't known, or not any more. */
    val current: Place?
        get() = latest?.takeIf { running && it.age() < VALID_NS }
            ?.let { Place(it.latitude, it.longitude, if (it.hasAltitude()) it.altitude else null) }

    // Android 10 calls all of these, and crashes if one is missing.
    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) = use(location)
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
        @Deprecated("Only called by Android 10")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    @SuppressLint("MissingPermission") // checked by isAllowed
    fun start() {
        if (running) return
        if (!isAllowed) return log(LogLevel.WARN, "Location", "Not allowed, so nothing gets a location")
        running = true
        val wanted = listOfNotNull(
            LocationManager.FUSED_PROVIDER.takeIf { Build.VERSION.SDK_INT >= 31 },
            LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER
        ).filter { it in manager.allProviders }
        // With only the approximate permission, some of them refuse.
        val working = wanted.filter { provider ->
            runCatching {
                manager.getLastKnownLocation(provider)?.let(::use)
                manager.requestLocationUpdates(provider, INTERVAL_MS, DISTANCE_M, listener, Looper.getMainLooper())
            }.onFailure { log(LogLevel.WARN, "Location", "Can't use $provider: $it") }.isSuccess
        }
        log(LogLevel.INFO, "Location", "Looking for the phone with $working, turned on=$isTurnedOn")
    }

    fun stop() {
        if (!running) return
        running = false
        manager.removeUpdates(listener)
        latest = null
    }

    /** A rough position shouldn't replace an exact one, unless that is old. */
    private fun use(new: Location) {
        if (new.age() >= VALID_NS) return
        val old = latest
        if (old == null) log(LogLevel.INFO, "Location", "Found by ${new.provider}, within ${new.accuracy.toInt()} m")
        if (old == null || new.accuracy <= old.accuracy ||
            new.elapsedRealtimeNanos - old.elapsedRealtimeNanos > 3 * INTERVAL_MS * 1_000_000
        ) latest = new
    }

    private fun Location.age() = SystemClock.elapsedRealtimeNanos() - elapsedRealtimeNanos

    companion object {
        /** Android 12 and newer only offer the exact one together with the other. */
        val Permissions = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    }
}
