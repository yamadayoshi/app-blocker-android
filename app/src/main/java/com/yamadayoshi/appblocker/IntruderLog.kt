package com.yamadayoshi.appblocker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One intruder record: when it happened, the front-camera photo and the location, if available. */
data class IntruderRecord(
    val time: Long,
    val photo: String? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val accuracyMeters: Float? = null,
    /** Location was turned off on the device when this was recorded. */
    val locationOff: Boolean = false,
    /** Telegram alert progress: the photo (or text) message, and the location. */
    val alertPhotoSent: Boolean = false,
    val alertLocationSent: Boolean = false,
) {
    val alertDone: Boolean get() = alertPhotoSent && alertLocationSent
}

/**
 * Intruder records, stored only on this device (app-private storage, outside
 * the gallery, excluded from backups). Records older than [RETENTION_MS] are
 * deleted, along with their photos.
 */
object IntruderLog {
    private const val PREFS = "intruders"
    private const val KEY = "records"
    private const val RETENTION_MS = 30L * 24 * 60 * 60 * 1000

    fun photoDir(ctx: Context): File = File(ctx.filesDir, "intruders").apply { mkdirs() }

    fun photoFile(ctx: Context, record: IntruderRecord): File? =
        record.photo?.let { File(photoDir(ctx), it) }?.takeIf { it.exists() }

    /** All records, newest first (old ones are pruned first). */
    @Synchronized
    fun all(ctx: Context): List<IntruderRecord> {
        val cutoff = System.currentTimeMillis() - RETENTION_MS
        val (keep, expired) = read(ctx).partition { it.time >= cutoff }
        if (expired.isNotEmpty()) {
            expired.forEach { photoFile(ctx, it)?.delete() }
            write(ctx, keep)
        }
        return keep.sortedByDescending { it.time }
    }

    @Synchronized
    fun add(ctx: Context, record: IntruderRecord) = write(ctx, read(ctx) + record)

    /** Updates the record created at [time] (e.g. when its photo or location arrives). */
    @Synchronized
    fun update(ctx: Context, time: Long, change: (IntruderRecord) -> IntruderRecord) =
        write(ctx, read(ctx).map { if (it.time == time) change(it) else it })

    @Synchronized
    fun delete(ctx: Context, record: IntruderRecord) {
        photoFile(ctx, record)?.delete()
        write(ctx, read(ctx).filter { it.time != record.time })
    }

    /** Marks every record as already alerted (used when Telegram is first connected). */
    @Synchronized
    fun markAllAlerted(ctx: Context) =
        write(ctx, read(ctx).map { it.copy(alertPhotoSent = true, alertLocationSent = true) })

    @Synchronized
    fun deleteAll(ctx: Context) {
        photoDir(ctx).listFiles()?.forEach { it.delete() }
        write(ctx, emptyList())
    }

    private fun read(ctx: Context): List<IntruderRecord> {
        val json = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            IntruderRecord(
                time = o.getLong("time"),
                photo = o.optString("photo").ifEmpty { null },
                lat = if (o.has("lat")) o.getDouble("lat") else null,
                lon = if (o.has("lon")) o.getDouble("lon") else null,
                accuracyMeters = if (o.has("acc")) o.getDouble("acc").toFloat() else null,
                locationOff = o.optBoolean("locOff", false),
                // Records from before Telegram alerts existed count as already handled
                alertPhotoSent = o.optBoolean("tgPhoto", !o.has("tgPhoto")),
                alertLocationSent = o.optBoolean("tgLoc", !o.has("tgLoc")),
            )
        }
    }

    private fun write(ctx: Context, records: List<IntruderRecord>) {
        val array = JSONArray()
        records.forEach { r ->
            array.put(JSONObject().apply {
                put("time", r.time)
                r.photo?.let { put("photo", it) }
                r.lat?.let { put("lat", it) }
                r.lon?.let { put("lon", it) }
                r.accuracyMeters?.let { put("acc", it.toDouble()) }
                if (r.locationOff) put("locOff", true)
                put("tgPhoto", r.alertPhotoSent)
                put("tgLoc", r.alertLocationSent)
            })
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, array.toString()).commit()
    }
}
