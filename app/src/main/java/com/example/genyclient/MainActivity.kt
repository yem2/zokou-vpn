package com.example.genyclient

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream

/**
 * Deux façons de se connecter :
 * 1. Coller directement une configuration .conf (comme avant).
 * 2. Entrer un code GENY-xxxx : l'app l'échange auprès du panel contre une configuration,
 *    comme le ferait l'app Geny officielle avec son propre serveur.
 */
class MainActivity : AppCompatActivity() {
    private val backend by lazy { GoBackend(applicationContext) }
    private val tunnel = object : Tunnel {
        override fun getName() = "geny"
        override fun onStateChange(newState: Tunnel.State) { runOnUiThread { status.text = "État : $newState" } }
    }
    private lateinit var status: TextView
    private lateinit var conf: EditText
    private lateinit var serverUrl: EditText
    private lateinit var codeInput: EditText
    private lateinit var quotaInfo: TextView
    private var pendingConfigText: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 48, 32, 32) }

        root.addView(TextView(this).apply { text = "Se connecter avec un code" })
        serverUrl = EditText(this).apply { hint = "Adresse du panel (ex. http://2.31.209.3:3000)" }
        codeInput = EditText(this).apply { hint = "Code GENY-xxxx" }
        quotaInfo = TextView(this)
        val redeemBtn = Button(this).apply { text = "Activer le code"; setOnClickListener { redeem() } }

        root.addView(TextView(this).apply { text = "\nOu coller une configuration .conf" })
        conf = EditText(this).apply { hint = "Colle ici la configuration .conf"; minLines = 6; gravity = android.view.Gravity.TOP }
        val on = Button(this).apply { text = "Connecter"; setOnClickListener { connect(conf.text.toString()) } }
        val off = Button(this).apply { text = "Déconnecter"; setOnClickListener { toggle(Tunnel.State.DOWN) } }
        status = TextView(this).apply { text = "État : DOWN" }

        listOf(serverUrl, codeInput, redeemBtn, quotaInfo, conf, on, off, status).forEach { root.addView(it) }
        setContentView(root)
    }

    private fun redeem() = lifecycleScope.launch {
        val base = serverUrl.text.toString().trim()
        val code = codeInput.text.toString().trim()
        if (base.isEmpty() || code.isEmpty()) {
            Toast.makeText(this@MainActivity, "Renseigne l'adresse du panel et le code", Toast.LENGTH_LONG).show(); return@launch
        }
        quotaInfo.text = "Vérification du code…"
        try {
            val result = withContext(Dispatchers.IO) { PanelApi.redeem(base, code, PanelApi.deviceId(this@MainActivity)) }
            quotaInfo.text = if (result.quotaGb > 0)
                "${result.label} — ${result.remainingGb} Go restants"
            else "${result.label} — données illimitées"
            connect(result.config)
        } catch (e: PanelApi.ApiException) {
            quotaInfo.text = "Code refusé : ${e.message}"
        } catch (e: Exception) {
            quotaInfo.text = "Erreur réseau : ${e.message}"
        }
    }

    private fun connect(configText: String) {
        if (configText.isBlank()) { Toast.makeText(this, "Configuration vide", Toast.LENGTH_LONG).show(); return }
        pendingConfigText = configText
        val intent = VpnService.prepare(this)
        if (intent != null) startActivityForResult(intent, 1) else toggle(Tunnel.State.UP)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 1 && res == Activity.RESULT_OK) toggle(Tunnel.State.UP)
    }

    private fun toggle(state: Tunnel.State) = lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) {
                val text = if (state == Tunnel.State.UP) (pendingConfigText ?: conf.text.toString()) else (pendingConfigText ?: conf.text.toString())
                val cfg = Config.parse(ByteArrayInputStream(text.toByteArray()))
                backend.setState(tunnel, state, cfg)
            }
        } catch (e: Exception) {
            Toast.makeText(this@MainActivity, "Erreur : ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
