package com.example.genyclient

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID

/** Petit client HTTP pour parler au panel (sans dépendance externe). */
object PanelApi {

    /** Identifiant propre à cette installation : un même code renverra toujours le même accès. */
    fun deviceId(ctx: android.content.Context): String {
        val prefs = ctx.getSharedPreferences("geny", android.content.Context.MODE_PRIVATE)
        return prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("device_id", it).apply()
        }
    }

    class ApiException(message: String) : Exception(message)

    /** Tout ce que le panel sait dire sur un code : son forfait, sa consommation, son temps restant. */
    class ServerState(
        val config: String?,
        val label: String,
        val maxDevices: Int,
        val devicesUsed: Int,
        val quotaGb: Double,
        val usedGb: Double,
        val remainingGb: Double?,
        val percent: Int?,
        val remainingMs: Long?,
        val expired: Boolean,
        val overQuota: Boolean,
        val suspended: Boolean,
    )

    private fun parseState(json: JSONObject, config: String?): ServerState = ServerState(
        config = config,
        label = json.optString("label", "Accès"),
        maxDevices = json.optInt("maxDevices", 1),
        devicesUsed = json.optInt("devicesUsed", 1),
        quotaGb = json.optDouble("quotaGb", 0.0),
        usedGb = json.optDouble("usedGb", 0.0),
        remainingGb = if (json.isNull("remainingGb")) null else json.optDouble("remainingGb"),
        percent = if (json.isNull("percent")) null else json.optInt("percent"),
        remainingMs = if (json.isNull("remainingMs")) null else json.optLong("remainingMs"),
        expired = json.optBoolean("expired", false),
        overQuota = json.optBoolean("overQuota", false),
        suspended = json.optBoolean("suspended", false),
    )

    private fun request(baseUrl: String, path: String, method: String, body: JSONObject?): JSONObject {
        val url = URL("${baseUrl.trimEnd('/')}$path")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 10_000
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        if (body != null) OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }

        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val text = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        val json = JSONObject(text)
        if (conn.responseCode !in 200..299 || !json.optBoolean("ok", false)) {
            throw ApiException(json.optString("error", "Erreur inconnue (${conn.responseCode})"))
        }
        return json
    }

    /** Échange un code GENY-xxxx contre une configuration WireGuard. À appeler hors du thread principal. */
    fun redeem(baseUrl: String, code: String, deviceId: String): ServerState {
        val path = "/api/redeem/${URLEncoder.encode(code, "UTF-8")}"
        val json = request(baseUrl, path, "POST", JSONObject().put("deviceId", deviceId))
        return parseState(json, json.getString("config"))
    }

    /** Relit l'état d'un code (quota, temps restant) sans créer de nouvel accès. */
    fun status(baseUrl: String, code: String): ServerState {
        val path = "/api/redeem/${URLEncoder.encode(code, "UTF-8")}"
        val json = request(baseUrl, path, "GET", null)
        return parseState(json, null)
    }
}
