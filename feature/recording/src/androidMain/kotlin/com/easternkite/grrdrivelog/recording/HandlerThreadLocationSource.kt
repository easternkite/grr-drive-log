package com.easternkite.grrdrivelog.recording

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.HandlerThread
import android.os.Looper
import run.thespot.weft.sensor.gps.GpsLocation

/**
 * A location request that reports on its own thread, not on the main looper.
 *
 * The primary stream registers with `Looper.getMainLooper()`. That is fine for a healthy phone and
 * useless for the 12/13 drive: fixes stopped at 315 s while the recorder's background loops kept
 * running, which means the main thread — not the receiver, not the permission and not the battery
 * setting — was the thing that stopped, and every re-registration went to the same stalled queue.
 *
 * This source owns a [HandlerThread] and passes its looper to `requestLocationUpdates`, so its fixes
 * keep arriving while the main thread is stuck. It asks for the same two providers the plugin asks for,
 * at the same one-second interval, and converts the platform fix exactly as the plugin does, so
 * [DriveRecorder.ingestFix] cannot tell the two sources apart except by its `fromFallback` flag.
 *
 * A session that runs this for a while is a session the app kept recording through a main-thread
 * stall; [com.easternkite.grrdrivelog.core.GpsDiag.fallbackFixes] says how many points that was.
 */
public class HandlerThreadLocationSource(
    private val context: Context,
) : FallbackLocationSource {
    @Volatile
    private var running: Boolean = false
    private var thread: HandlerThread? = null
    private var manager: LocationManager? = null
    private var listener: LocationListener? = null

    override val isRunning: Boolean
        get() = running

    override fun start(onFix: (GpsLocation) -> Unit, onFailure: (String) -> Unit) {
        // A second start replaces the first: the recorder may re-ask after a failure, and two live
        // requests would double every fix.
        stop()
        if (!hasLocationPermission()) {
            onFailure("location permission is not granted")
            return
        }
        val service = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (service == null) {
            onFailure("LocationManager is unavailable")
            return
        }
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .filter { provider -> runCatching { service.isProviderEnabled(provider) }.getOrDefault(false) }
        if (providers.isEmpty()) {
            onFailure("no location provider is enabled")
            return
        }
        val handlerThread = HandlerThread(THREAD_NAME).apply { start() }
        val looper: Looper = handlerThread.looper
        val locationListener = LocationListener { location -> onFix(location.toGpsLocation()) }
        try {
            providers.forEach { provider ->
                service.requestLocationUpdates(provider, MIN_INTERVAL_MILLIS, 0f, locationListener, looper)
            }
        } catch (error: SecurityException) {
            handlerThread.quitSafely()
            onFailure("location permission was refused: ${error.message}")
            return
        } catch (error: Exception) {
            runCatching { service.removeUpdates(locationListener) }
            handlerThread.quitSafely()
            onFailure("location request failed: ${error.message}")
            return
        }
        manager = service
        listener = locationListener
        thread = handlerThread
        running = true
    }

    override fun stop() {
        val service = manager
        val locationListener = listener
        val handlerThread = thread
        manager = null
        listener = null
        thread = null
        running = false
        if (locationListener != null) runCatching { service?.removeUpdates(locationListener) }
        handlerThread?.quitSafely()
    }

    private fun hasLocationPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun Location.toGpsLocation(): GpsLocation = GpsLocation(
        latitude = latitude,
        longitude = longitude,
        altitudeMeters = altitude.takeIf { hasAltitude() },
        horizontalAccuracyMeters = accuracy.toDouble().takeIf { hasAccuracy() },
        speedMetersPerSecond = speed.toDouble().takeIf { hasSpeed() }?.coerceAtLeast(0.0),
        bearingDegrees = bearing.toDouble().takeIf { hasBearing() }?.let { ((it % 360.0) + 360.0) % 360.0 },
        timestampMillis = time.coerceAtLeast(0L),
    )

    private companion object {
        /** One fix a second, the same cadence the plugin asks the platform for. */
        const val MIN_INTERVAL_MILLIS: Long = 1_000L

        /** The thread shows up in a `dumpsys` or a thread dump as this. */
        const val THREAD_NAME: String = "grr-location-fallback"
    }
}
