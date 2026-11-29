package com.yamadayoshi.appblocker

import org.json.JSONObject
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Minimal Telegram Bot API client for the user's own bot. Calls are blocking:
 * run them off the main thread.
 *
 * Methods return false/null on any failure (no internet, invalid token, ...);
 * callers retry later.
 */
class Telegram(private val token: String, private val chatId: Long) {

    fun sendMessage(text: String): Boolean =
        call(token, "sendMessage", mapOf("chat_id" to chatId.toString(), "text" to text)) != null

    fun sendLocation(lat: Double, lon: Double, accuracyMeters: Float?): Boolean {
        val params = mutableMapOf("chat_id" to chatId.toString(), "latitude" to lat.toString(), "longitude" to lon.toString())
        // Telegram accepts 0..1500 m
        accuracyMeters?.let { params["horizontal_accuracy"] = it.coerceIn(0f, 1500f).toString() }
        return call(token, "sendLocation", params) != null
    }

    fun sendPhoto(photo: File, caption: String): Boolean = runCatching {
        val boundary = "----AppBlocker${System.currentTimeMillis()}"
        val conn = open(token, "sendPhoto").apply {
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        DataOutputStream(conn.outputStream).use { out ->
            fun field(name: String, value: String) {
                out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n")
                out.write(value.toByteArray())
                out.writeBytes("\r\n")
            }
            field("chat_id", chatId.toString())
            field("caption", caption)
            out.writeBytes("--$boundary\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"${photo.name}\"\r\n")
            out.writeBytes("Content-Type: image/jpeg\r\n\r\n")
            photo.inputStream().use { it.copyTo(out) }
            out.writeBytes("\r\n--$boundary--\r\n")
        }
        readResult(conn) != null
    }.getOrDefault(false)

    companion object {
        private const val API = "https://api.telegram.org/bot"

        /** The bot's @username if [token] is valid, null otherwise. Throws on network errors. */
        fun botUsername(token: String): String? {
            val result = callOrThrow(token, "getMe", emptyMap()) ?: return null
            return (result as? JSONObject)?.optString("username")?.ifEmpty { null }
        }

        /**
         * The private chat that most recently messaged the bot, i.e. the user who
         * just sent "hi" to it during setup. Null if nobody has.
         */
        fun findChatId(token: String): Long? {
            val updates = callOrThrow(token, "getUpdates", emptyMap()) as? org.json.JSONArray ?: return null
            for (i in updates.length() - 1 downTo 0) {
                val chat = updates.optJSONObject(i)?.optJSONObject("message")?.optJSONObject("chat") ?: continue
                if (chat.optString("type") == "private") return chat.getLong("id")
            }
            return null
        }

        private fun call(token: String, method: String, params: Map<String, String>): Any? =
            runCatching { callOrThrow(token, method, params) }.getOrNull()

        /** Returns the API "result" (or null if Telegram said not ok); throws IOException if unreachable. */
        private fun callOrThrow(token: String, method: String, params: Map<String, String>): Any? {
            val conn = open(token, method).apply {
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            val body = params.entries.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
            conn.outputStream.use { it.write(body.toByteArray()) }
            return readResult(conn)
        }

        private fun open(token: String, method: String): HttpURLConnection =
            (URL("$API$token/$method").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 30_000
            }

        private fun readResult(conn: HttpURLConnection): Any? {
            try {
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream ?: return null
                val json = JSONObject(stream.bufferedReader().use { it.readText() })
                return if (json.optBoolean("ok")) json.opt("result") else null
            } catch (e: IOException) {
                throw e
            } finally {
                conn.disconnect()
            }
        }
    }
}
