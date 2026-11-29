package com.yamadayoshi.appblocker

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.Looper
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
    private const val LOCATION_TIMEOUT_MS = 25_000L

    /** First capture at this many consecutive failures, then every [REPEAT_EVERY] more. */
    const val FIRST_AT = 3
    private const val REPEAT_EVERY = 5

    /** Call after a failed attempt (PIN, pattern or recovery code). */
    fun onFailedAttempt(activity: AppCompatActivity, prefs: Prefs) {
        if (!prefs.intruderDetection) return
        val fails = prefs.failedAttempts
        val due = fails == FIRST_AT || (fails > FIRST_AT && (fails - FIRST_AT) % REPEAT_EVERY == 0)
        if (due) capture(activity)
    }

    private fun capture(activity: AppCompatActivity) {
        val ctx = activity.applicationContext
        val time = System.currentTimeMillis()
        IntruderLog.add(ctx, IntruderRecord(time))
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
            fetchLocation(ctx, time) {}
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
        // Never leave location on: turn it back off after a fix or at the latest after a timeout
        handler.postDelayed(restore, LOCATION_TIMEOUT_MS)
        // Give the providers a moment to start after turning location on
        handler.postDelayed({ fetchLocation(ctx, time) { handler.post(restore) } }, 1000)
    }

    @Suppress("DEPRECATION") // LOCATION_MODE is the switch the system Settings app uses
    private fun setLocationMode(ctx: Context, mode: Int): Boolean = runCatching {
        Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.LOCATION_MODE, mode)
    }.getOrDefault(false)

    /** Saves the last known position right away, then a fresh fix; calls [onFix] once a fresh fix arrives. */
    @SuppressLint("MissingPermission") // checked by the caller
    private fun fetchLocation(ctx: Context, time: Long, onFix: () -> Unit) {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        val providers = buildList {
            if (Build.VERSION.SDK_INT >= 31) add(LocationManager.FUSED_PROVIDER)
            add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
        }.filter { it in lm.allProviders && runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }

        fun save(loc: Location) = IntruderLog.update(ctx, time) {
            it.copy(lat = loc.latitude, lon = loc.longitude, accuracyMeters = loc.accuracy)
        }

        // Last known position right away (instant), then a fresh fix if possible
        providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.let(::save)
        if (Build.VERSION.SDK_INT >= 30) {
            providers.firstOrNull()?.let { provider ->
                runCatching {
                    lm.getCurrentLocation(provider, null, ContextCompat.getMainExecutor(ctx)) { loc ->
                        loc?.let(::save)
                        onFix()
                    }
                }
            }
        }
    }

    /** Whether location is turned on in the device settings. */
    fun isLocationOn(ctx: Context): Boolean {
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return false
        return if (Build.VERSION.SDK_INT >= 28) lm.isLocationEnabled
        else lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }

    private fun granted(ctx: Context, permission: String) =
        ContextCompat.checkSelfPermission(ctx, permission) == PackageManager.PERMISSION_GRANTED
}
