package com.example.genyclient

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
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

    class RedeemResult(
        val config: String,
        val label: String,
        val remainingGb: Double?,
        val remainingMs: Long?,
        val quotaGb: Double,
    )

    class ApiException(message: String) : Exception(message)

    /** Échange un code GENY-xxxx contre une configuration WireGuard. À appeler hors du thread principal. */
    fun redeem(baseUrl: String, code: String, deviceId: String): RedeemResult {
        val url = URL("${baseUrl.trimEnd('/')}/api/redeem/$code")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Content-Type", "application/json")
        }
        OutputStreamWriter(conn.outputStream).use { it.write(JSONObject().put("deviceId", deviceId).toString()) }

        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val body = BufferedReader(InputStreamReader(stream)).use { it.readText() }
        val json = JSONObject(body)

        if (conn.responseCode !in 200..299 || !json.optBoolean("ok", false)) {
            throw ApiException(json.optString("error", "Erreur inconnue (${conn.responseCode})"))
        }
        return RedeemResult(
            config = json.getString("config"),
            label = json.optString("label", "Accès"),
            remainingGb = if (json.isNull("remainingGb")) null else json.optDouble("remainingGb"),
            remainingMs = if (json.isNull("remainingMs")) null else json.optLong("remainingMs"),
            quotaGb = json.optDouble("quotaGb", 0.0),
        )
    }
}
