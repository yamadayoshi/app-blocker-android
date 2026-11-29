package com.yamadayoshi.appblocker

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Size
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import java.io.File

/**
 * Takes a front-camera photo and records the location after repeated wrong
 * PIN/pattern attempts. Runs only while one of App Blocker's own screens is in
 * front (Android doesn't allow the camera otherwise), and only if the user
 * turned intruder detection on and granted the permissions.
 */
object IntruderCapture {
    @Suppress("DEPRECATION") private val LOCATION_ON = Settings.Secure.LOCATION_MODE_HIGH_ACCURACY
    @Suppress("DEPRECATION") private val LOCATION_OFF = Settings.Secure.LOCATION_MODE_OFF
    /** How long to look for a fix; stops earlier at [GOOD_ACCURACY_M]. */
    private const val LOCATION_TIMEOUT_MS = 60_000L
    private const val GOOD_ACCURACY_M = 50f
    private const val MAX_LAST_KNOWN_AGE_MS = 2 * 60_000L
    /** Fixes older than this are cached ones, not a fresh measurement. */
    private const val MAX_FIX_AGE_MS = 30_000L

    /** Call after a failed attempt (PIN, pattern or recovery code). */
    fun onFailedAttempt(activity: AppCompatActivity, prefs: Prefs) {
        if (!prefs.intruderDetection) return
        val fails = prefs.failedAttempts
        // One capture per cycle, together with the lockout it starts; the location
        // search (up to a minute) runs while the PIN screen waits out the lockout
        if (fails > 0 && fails % Prefs.ATTEMPTS_PER_CYCLE == 0) capture(activity)
    }

    private fun capture(activity: AppCompatActivity) {
        val ctx = activity.applicationContext
        val time = System.currentTimeMillis()
        IntruderLog.add(ctx, IntruderRecord(time))
        // Sends to Telegram (if set up) as soon as there's internet
        TelegramAlertWorker.schedule(ctx)
        if (granted(ctx, Manifest.permission.CAMERA)) takePhoto(activity, time)
        if (granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ||
            granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        ) recordLocation(ctx, time)
    }

    private fun takePhoto(activity: AppCompatActivity, time: Long) {
        val ctx = activity.applicationContext
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            runCatching {
                if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@runCatching
                val provider = future.get()
                if (!provider.hasCamera(CameraSelector.DEFAULT_FRONT_CAMERA)) return@runCatching
                // ~1280x960 is enough to recognize a face and keeps each photo small
                val imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(1280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                            )
                            .build()
                    )
                    .setJpegQuality(80)
                    .build()
                provider.bindToLifecycle(activity, CameraSelector.DEFAULT_FRONT_CAMERA, imageCapture)
                val file = File(IntruderLog.photoDir(ctx), "$time.jpg")
                imageCapture.takePicture(
                    ImageCapture.OutputFileOptions.Builder(file).build(),
                    ContextCompat.getMainExecutor(ctx),
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                            provider.unbind(imageCapture)
                            IntruderLog.update(ctx, time) { it.copy(photo = file.name) }
                        }

                        override fun onError(e: ImageCaptureException) {
                            provider.unbind(imageCapture)
                            file.delete()
                        }
                    },
                )
            }
        }, ContextCompat.getMainExecutor(ctx))
    }

    /**
     * Records the location. If location is turned off on the device and App
     * Blocker was granted WRITE_SECURE_SETTINGS (only possible via adb), it turns
     * location on just long enough to get a fix, then turns it back off.
     */
    private fun recordLocation(ctx: Context, time: Long) {
        if (isLocationOn(ctx)) {
            trackLocation(ctx, time) {}
            return
        }
        if (!granted(ctx, Manifest.permission.WRITE_SECURE_SETTINGS) || !setLocationMode(ctx, LOCATION_ON)) {
            IntruderLog.update(ctx, time) { it.copy(locationOff = true) }
            return
        }
        val handler = Handler(Looper.getMainLooper())
        var restored = false
        val restore = {
            if (!restored) {
                restored = true
                setLocationMode(ctx, LOCATION_OFF)
            }
        }
        // Never leave location on: turn it back off once tracking ends, and in any
        // case shortly after the tracking timeout
        handler.postDelayed(restore, LOCATION_TIMEOUT_MS + 5_000)
        // Give the providers a moment to start after turning location on
        handler.postDelayed({ trackLocation(ctx, time) { restore() } }, 1000)
    }

    @Suppress("DEPRECATION") // LOCATION_MODE is the switch the system Settings app uses
    private fun setLocationMode(ctx: Context, mode: Int): Boolean = runCatching {
        Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.LOCATION_MODE, mode)
    }.getOrDefault(false)

    /**
     * Listens to every enabled provider (GPS, network, fused) at once and keeps
     * the most accurate fix, saving each improvement. Stops at a good fix
     * ([GOOD_ACCURACY_M]) or after [LOCATION_TIMEOUT_MS], then calls [onDone].
     */
    @SuppressLint("MissingPermission") // checked by the caller
    private fun trackLocation(ctx: Context, time: Long, onDone: () -> Unit) {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return onDone()
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { it in lm.allProviders && runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

        var best: Location? = null
        fun consider(loc: Location, maxAgeMs: Long = MAX_FIX_AGE_MS) {
            // Providers may hand back a cached fix from earlier (even from another
            // place) that looks precise. Only accept fixes measured just now, judged
            // by the boot clock, which can't be changed by the user.
            if (fixAgeMs(loc) > maxAgeMs) return
            if (best != null && loc.accuracy >= best!!.accuracy) return
            best = loc
            IntruderLog.update(ctx, time) {
                it.copy(lat = loc.latitude, lon = loc.longitude, accuracyMeters = loc.accuracy)
            }
        }

        // A recent last-known position is saved right away; an old one would mislead
        providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { fixAgeMs(it) < MAX_LAST_KNOWN_AGE_MS }
            .minByOrNull { it.accuracy }
            ?.let { consider(it, MAX_LAST_KNOWN_AGE_MS) }

        val handler = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var listener: LocationListener
        val finish = {
            if (!finished) {
                finished = true
                runCatching { lm.removeUpdates(listener) }
                onDone()
            }
        }
        // All methods implemented: older Android versions have no defaults for them
        listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                consider(loc)
                if (loc.accuracy <= GOOD_ACCURACY_M) finish()
            }
            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        providers.forEach { provider ->
            runCatching { lm.requestLocationUpdates(provider, 0L, 0f, listener, Looper.getMainLooper()) }
        }
        handler.postDelayed({ finish() }, LOCATION_TIMEOUT_MS)
    }

    private fun fixAgeMs(loc: Location): Long =
        (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000

    /** Whether location is turned on in the device settings. */
    fun isLocationOn(ctx: Context): Boolean {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
        else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun granted(ctx: Context, permission: String) =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED
}
