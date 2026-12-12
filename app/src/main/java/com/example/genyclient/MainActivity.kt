package com.example.genyclient

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
import java.util.Locale

/**
 * Écran unique avec deux états :
 *  - ACTIVATION : aucun code enregistré sur cet appareil -> formulaire (serveur + code).
 *  - TABLEAU DE BORD : un code est enregistré -> bouton d'alimentation, pastille de code,
 *    statistiques de trafic, carte de forfait (quota / temps restant), comme l'app de référence.
 *
 * Le trafic (Réception/Envoi) vient de GoBackend.getStatistics(tunnel) : l'API exacte de cette
 * classe n'a pas pu être vérifiée hors ligne ici ; si elle diffère, seules ces deux chiffres
 * resteront à 0, le reste de l'écran continue de fonctionner normalement.
 */
class MainActivity : AppCompatActivity() {

    // ---- Couleurs (reprises du style sombre/violet de référence, pas du logo ni du texte) ----
    private val colBg = Color.parseColor("#0E0E16")
    private val colSurface = Color.parseColor("#181824")
    private val colSurfaceLight = Color.parseColor("#20202E")
    private val colPurple = Color.parseColor("#8B6FF8")
    private val colPurpleDim = Color.parseColor("#2A2140")
    private val colGreen = Color.parseColor("#22C55E")
    private val colGreenDim = Color.parseColor("#123420")
    private val colGray = Color.parseColor("#2B2B3A")
    private val colTextPrimary = Color.WHITE
    private val colTextSecondary = Color.parseColor("#9A9AAE")
    private val colRed = Color.parseColor("#F87171")

    private val backend by lazy { GoBackend(applicationContext) }
    private val tunnel = object : Tunnel {
        override fun getName() = "geny"
        override fun onStateChange(newState: Tunnel.State) {
            runOnUiThread { onTunnelStateChanged(newState) }
        }
    }
    private var tunnelState: Tunnel.State = Tunnel.State.DOWN
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private var statsRunnable: Runnable? = null
    private var statusRunnable: Runnable? = null
    private var lastState: PanelApi.ServerState? = null

    // Vues du tableau de bord, construites une fois et réutilisées
    private lateinit var root: FrameLayout
    private lateinit var powerCircle: TextView
    private lateinit var statusText: TextView
    private lateinit var codePill: TextView
    private lateinit var rxValue: TextView
    private lateinit var txValue: TextView
    private lateinit var passLabel: TextView
    private lateinit var passBadge: TextView
    private lateinit var passRemaining: TextView
    private lateinit var passProgressTrack: FrameLayout
    private lateinit var passProgressFill: View
    private lateinit var passMeta1: TextView
    private lateinit var passMeta2: TextView
    private lateinit var errorText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("geny", Context.MODE_PRIVATE)
        root = FrameLayout(this).apply { setBackgroundColor(colBg) }
        setContentView(root)
        renderCurrentScreen()
    }

    override fun onResume() {
        super.onResume()
        if (prefs.contains("code")) refreshStatus()
    }

    override fun onPause() {
        super.onPause()
        statsRunnable?.let { handler.removeCallbacks(it) }
        statusRunnable?.let { handler.removeCallbacks(it) }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeWidthDp: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(strokeWidthDp), strokeColor)
        }
    private fun circle(color: Int, strokeColor: Int? = null, strokeWidthDp: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (strokeColor != null) setStroke(dp(strokeWidthDp), strokeColor)
        }

    // ---------------------------------------------------------------------
    // Routage entre l'écran d'activation et le tableau de bord
    // ---------------------------------------------------------------------
    private fun renderCurrentScreen() {
        root.removeAllViews()
        if (prefs.contains("code") && prefs.contains("server_url") && prefs.contains("config")) {
            buildDashboard()
            refreshStatus()
            applyTunnelVisuals(tunnelState)
        } else {
            buildActivationScreen()
        }
    }

    // ---------------------------------------------------------------------
    // Écran d'activation (première utilisation, ou après "Changer de code")
    // ---------------------------------------------------------------------
    private fun buildActivationScreen() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }

        col.addView(badgeAndTitle())
        col.addView(spacer(28))

        col.addView(sectionLabel("Adresse du panel"))
        val serverInput = styledInput("http://2.31.209.3:3000")
        col.addView(serverInput)
        col.addView(spacer(16))

        col.addView(sectionLabel("Code d'accès"))
        val codeInput = styledInput("GENY-xxxx")
        col.addView(codeInput)
        col.addView(spacer(20))

        errorText = TextView(this).apply {
            setTextColor(colRed)
            textSize = 14f
            visibility = View.GONE
        }
        col.addView(errorText)

        val activateBtn = primaryButton("Activer le code") {
            val server = serverInput.text.toString().trim()
            val code = codeInput.text.toString().trim()
            if (server.isEmpty() || code.isEmpty()) {
                showError("Renseigne l'adresse du panel et le code")
                return@primaryButton
            }
            doRedeem(server, code)
        }
        col.addView(activateBtn)

        scroll.addView(col)
        root.addView(scroll, matchParent())
    }

    private fun doRedeem(server: String, code: String) = lifecycleScope.launch {
        errorText.visibility = View.GONE
        try {
            val state = withContext(Dispatchers.IO) { PanelApi.redeem(server, code, PanelApi.deviceId(this@MainActivity)) }
            prefs.edit()
                .putString("server_url", server)
                .putString("code", code)
                .putString("config", state.config)
                .apply()
            lastState = state
            renderCurrentScreen()
        } catch (e: PanelApi.ApiException) {
            showError("Code refusé : ${e.message}")
        } catch (e: Exception) {
            showError("Erreur réseau : ${e.message}")
        }
    }

    private fun showError(msg: String) {
        if (::errorText.isInitialized) { errorText.text = msg; errorText.visibility = View.VISIBLE }
    }

    // ---------------------------------------------------------------------
    // Tableau de bord (code déjà enregistré)
    // ---------------------------------------------------------------------
    private fun buildDashboard() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(40), dp(24), dp(32))
        }

        col.addView(badgeAndTitle())
        col.addView(spacer(24))

        col.addView(TextView(this).apply {
            text = "Votre connexion."
            setTextColor(colTextPrimary)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        })
        col.addView(TextView(this).apply {
            text = "Simple et privée."
            setTextColor(colPurple)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        })
        col.addView(spacer(28))

        // Bouton d'alimentation
        val powerWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(160), dp(160)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        powerCircle = TextView(this).apply {
            text = "⏻"
            textSize = 52f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setOnClickListener { onPowerPressed() }
        }
        powerWrap.addView(powerCircle)
        col.addView(powerWrap)
        col.addView(spacer(16))

        statusText = TextView(this).apply {
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        col.addView(statusText)
        col.addView(spacer(20))

        // Pastille de code
        val code = prefs.getString("code", "") ?: ""
        val masked = if (code.length > 14) code.take(9) + "…" + code.takeLast(4) else code
        val pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(colPurpleDim, 24, colPurple, 1)
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        codePill = TextView(this).apply {
            text = masked
            setTextColor(colTextPrimary)
            typeface = Typeface.MONOSPACE
            textSize = 15f
        }
        val copyBtn = TextView(this).apply {
            text = "Copier"
            setTextColor(colPurple)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
            setPadding(dp(16), 0, 0, 0)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("code", code))
                Toast.makeText(this@MainActivity, "Code copié", Toast.LENGTH_SHORT).show()
            }
        }
        pillRow.addView(codePill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pillRow.addView(copyBtn)
        col.addView(pillRow)
        col.addView(spacer(24))

        // Cartes Réception / Envoi
        val statsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        statsRow.addView(statCard("↓", colPurple, "Réception") { rxValue = it }, weight1())
        statsRow.addView(spacer(12, horizontal = true))
        statsRow.addView(statCard("↑", colGreen, "Envoi") { txValue = it }, weight1())
        col.addView(statsRow)
        col.addView(spacer(20))

        // Carte de forfait
        col.addView(buildPassCard())
        col.addView(spacer(28))

        val changeBtn = outlinedButton("Changer de code") {
            prefs.edit().remove("code").remove("server_url").remove("config").apply()
            if (tunnelState == Tunnel.State.UP) toggleTunnel(Tunnel.State.DOWN)
            renderCurrentScreen()
        }
        col.addView(changeBtn)
        col.addView(spacer(12))

        val advancedToggle = TextView(this).apply {
            text = "Options avancées (coller une configuration .conf)"
            setTextColor(colTextSecondary)
            textSize = 13f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val advancedBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val manualConf = EditText(this).apply {
            hint = "Colle ici la configuration .conf"
            setHintTextColor(colTextSecondary)
            setTextColor(colTextPrimary)
            minLines = 6
            gravity = Gravity.TOP
            background = rounded(colSurface, 12)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val manualConnectBtn = outlinedButton("Connecter cette configuration") {
            connect(manualConf.text.toString())
        }
        advancedBox.addView(spacer(12))
        advancedBox.addView(manualConf)
        advancedBox.addView(spacer(12))
        advancedBox.addView(manualConnectBtn)
        advancedToggle.setOnClickListener {
            advancedBox.visibility = if (advancedBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        col.addView(advancedToggle)
        col.addView(advancedBox)

        scroll.addView(col)
        root.addView(scroll, matchParent())
    }

    private fun buildPassCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colSurface, 16)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        passLabel = TextView(this).apply {
            setTextColor(colTextPrimary)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 16f
        }
        passBadge = TextView(this).apply {
            setTextColor(colPurple)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 13f
            background = rounded(colPurpleDim, 12)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        top.addView(passLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(passBadge)
        card.addView(top)
        card.addView(spacer(14))

        passRemaining = TextView(this).apply {
            setTextColor(colPurple)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 20f
        }
        card.addView(passRemaining)
        card.addView(spacer(10))

        passProgressTrack = FrameLayout(this).apply {
            background = rounded(colGray, 6)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10))
        }
        passProgressFill = View(this).apply {
            background = rounded(colPurple, 6)
            layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        passProgressTrack.addView(passProgressFill)
        card.addView(passProgressTrack)
        card.addView(spacer(10))

        passMeta1 = TextView(this).apply { setTextColor(colTextSecondary); textSize = 13f }
        passMeta2 = TextView(this).apply { setTextColor(colTextSecondary); textSize = 13f }
        card.addView(passMeta1)
        card.addView(passMeta2)
        return card
    }

    private fun statCard(glyph: String, glyphColor: Int, label: String, captureValue: (TextView) -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colSurface, 16)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val iconBadge = TextView(this).apply {
            text = glyph
            setTextColor(glyphColor)
            textSize = 16f
            gravity = Gravity.CENTER
            background = circle(colSurfaceLight)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
        }
        card.addView(iconBadge)
        card.addView(spacer(8))
        card.addView(TextView(this).apply { text = label; setTextColor(colTextSecondary); textSize = 13f })
        val value = TextView(this).apply {
            text = "0,0 Mo"
            setTextColor(colTextPrimary)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 20f
        }
        card.addView(value)
        captureValue(value)
        return card
    }

    // ---------------------------------------------------------------------
    // Connexion WireGuard
    // ---------------------------------------------------------------------
    private var pendingConfigText: String? = null

    private fun onPowerPressed() {
        if (tunnelState == Tunnel.State.UP) {
            toggleTunnel(Tunnel.State.DOWN)
        } else {
            val conf = prefs.getString("config", null)
            if (conf.isNullOrBlank()) {
                Toast.makeText(this, "Aucune configuration enregistrée", Toast.LENGTH_LONG).show()
                return
            }
            connect(conf)
        }
    }

    private fun connect(configText: String) {
        if (configText.isBlank()) { Toast.makeText(this, "Configuration vide", Toast.LENGTH_LONG).show(); return }
        pendingConfigText = configText
        val intent = VpnService.prepare(this)
        if (intent != null) startActivityForResult(intent, 1) else toggleTunnel(Tunnel.State.UP)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 1 && res == Activity.RESULT_OK) toggleTunnel(Tunnel.State.UP)
    }

    private fun toggleTunnel(state: Tunnel.State) = lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) {
                val text = pendingConfigText ?: prefs.getString("config", "") ?: ""
                val cfg = Config.parse(ByteArrayInputStream(text.toByteArray()))
                backend.setState(tunnel, state, cfg)
            }
        } catch (e: Exception) {
            Toast.makeText(this@MainActivity, "Erreur : ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun onTunnelStateChanged(state: Tunnel.State) {
        tunnelState = state
        if (::powerCircle.isInitialized) applyTunnelVisuals(state)
        if (state == Tunnel.State.UP) startStatsLoop() else stopStatsLoop()
    }

    private fun applyTunnelVisuals(state: Tunnel.State) {
        val up = state == Tunnel.State.UP
        powerCircle.background = circle(if (up) colGreen else colGray, if (up) null else colTextSecondary, if (up) 0 else 1)
        statusText.text = if (up) "Vous êtes connecté" else "Déconnecté"
        statusText.setTextColor(if (up) colGreen else colTextSecondary)
    }

    // ---------------------------------------------------------------------
    // Rafraîchissement périodique : trafic (toutes les 5s) et quota (toutes les 30s)
    // ---------------------------------------------------------------------
    private fun startStatsLoop() {
        stopStatsLoop()
        val r = object : Runnable {
            override fun run() {
                updateStats()
                handler.postDelayed(this, 5000)
            }
        }
        statsRunnable = r
        handler.post(r)
    }
    private fun stopStatsLoop() { statsRunnable?.let { handler.removeCallbacks(it) } }

    private fun updateStats() {
        if (!::rxValue.isInitialized) return
        lifecycleScope.launch {
            try {
                val stats = withContext(Dispatchers.IO) { backend.getStatistics(tunnel) }
                // API de com.wireguard.android.backend.Statistics non vérifiée hors-ligne :
                // totalRx()/totalTx() d'après la bibliothèque officielle ; à ajuster si différent.
                val rx = stats.totalRx()
                val tx = stats.totalTx()
                rxValue.text = formatBytes(rx)
                txValue.text = formatBytes(tx)
            } catch (_: Exception) {
                // La bibliothèque WireGuard peut exposer une API légèrement différente ;
                // on laisse simplement les compteurs à leur dernière valeur connue.
            }
        }
    }

    private fun refreshStatus() {
        val server = prefs.getString("server_url", null)
        val code = prefs.getString("code", null)
        if (server == null || code == null) return
        lifecycleScope.launch {
            try {
                val state = withContext(Dispatchers.IO) { PanelApi.status(server, code) }
                lastState = state
                applyPassState(state)
            } catch (_: Exception) {
                // Pas de réseau ou serveur injoignable : on garde le dernier état affiché.
            }
        }
        statusRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { refreshStatus() }
        statusRunnable = r
        handler.postDelayed(r, 30_000)
    }

    private fun applyPassState(s: PanelApi.ServerState) {
        if (!::passLabel.isInitialized) return
        passLabel.text = s.label
        if (s.quotaGb > 0) {
            passBadge.text = "${s.percent ?: 0}%"
            passRemaining.text = "${fmt1(s.remainingGb ?: 0.0)} Go restants"
            val pct = (s.percent ?: 0).coerceIn(0, 100)
            passProgressTrack.post {
                val w = passProgressTrack.width
                passProgressFill.layoutParams = (passProgressFill.layoutParams as FrameLayout.LayoutParams).apply {
                    width = (w * pct / 100f).toInt()
                }
                passProgressFill.requestLayout()
            }
            passProgressFill.background = rounded(if (s.overQuota) colRed else colPurple, 6)
            passMeta1.text = "${fmt1(s.usedGb)} Go utilisés sur ${fmt1(s.quotaGb)} Go"
        } else {
            passBadge.text = "Illimité"
            passRemaining.text = "Données illimitées"
            passProgressFill.layoutParams = (passProgressFill.layoutParams as FrameLayout.LayoutParams).apply { width = 0 }
            passMeta1.text = "${fmt1(s.usedGb)} Go utilisés"
        }
        val etat = when {
            s.suspended -> "Suspendu"
            s.expired -> "Forfait expiré"
            s.overQuota -> "Quota atteint"
            else -> "Forfait actif · ${formatRemaining(s.remainingMs)}"
        }
        passMeta2.text = "$etat · ${s.devicesUsed}/${s.maxDevices} appareil${if (s.maxDevices > 1) "s" else ""}"
    }

    // ---------------------------------------------------------------------
    // Petits constructeurs de vues réutilisables
    // ---------------------------------------------------------------------
    private fun badgeAndTitle(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val badge = TextView(this).apply {
            text = "G"
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 18f
            gravity = Gravity.CENTER
            background = rounded(colPurple, 10)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        }
        val title = TextView(this).apply {
            text = "Geny Client"
            setTextColor(colTextPrimary)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 18f
            setPadding(dp(12), 0, 0, 0)
        }
        row.addView(badge)
        row.addView(title)
        return row
    }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(colTextSecondary)
        textSize = 13f
        setPadding(0, 0, 0, dp(6))
    }

    private fun styledInput(hint: String): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(colTextSecondary)
        setTextColor(colTextPrimary)
        background = rounded(colSurface, 12)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun primaryButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(colPurple, 14)
        setPadding(0, dp(14), 0, dp(14))
        setOnClickListener { onClick() }
    }

    private fun outlinedButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(colTextPrimary)
        isAllCaps = false
        background = rounded(Color.TRANSPARENT, 14, colGray, 1)
        setPadding(0, dp(12), 0, dp(12))
        setOnClickListener { onClick() }
    }

    private fun spacer(sizeDp: Int, horizontal: Boolean = false): View = View(this).apply {
        layoutParams = if (horizontal) LinearLayout.LayoutParams(dp(sizeDp), ViewGroup.LayoutParams.MATCH_PARENT)
        else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(sizeDp))
    }
    private fun weight1() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    private fun matchParent() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun fmt1(v: Double): String = String.format(Locale.FRANCE, "%.1f", v)
    private fun formatBytes(b: Long): String {
        val mo = b / 1_000_000.0
        return if (mo >= 1000) String.format(Locale.FRANCE, "%.2f Go", mo / 1000.0)
        else String.format(Locale.FRANCE, "%.1f Mo", mo)
    }
    private fun formatRemaining(ms: Long?): String {
        if (ms == null) return "sans limite de durée"
        val j = ms / 86_400_000; val h = (ms % 86_400_000) / 3_600_000
        return if (j > 0) "$j j $h h restants" else "$h h restantes"
    }
}package com.example.genyclient

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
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
import java.util.Locale

/**
 * Écran unique avec deux états :
 *  - ACTIVATION : aucun code enregistré sur cet appareil -> formulaire (serveur + code).
 *  - TABLEAU DE BORD : un code est enregistré -> bouton d'alimentation, pastille de code,
 *    statistiques de trafic, carte de forfait (quota / temps restant), comme l'app de référence.
 *
 * Le trafic (Réception/Envoi) vient de GoBackend.getStatistics(tunnel) : l'API exacte de cette
 * classe n'a pas pu être vérifiée hors ligne ici ; si elle diffère, seules ces deux chiffres
 * resteront à 0, le reste de l'écran continue de fonctionner normalement.
 */
class MainActivity : AppCompatActivity() {

    // ---- Couleurs (reprises du style sombre/violet de référence, pas du logo ni du texte) ----
    private val colBg = Color.parseColor("#0E0E16")
    private val colSurface = Color.parseColor("#181824")
    private val colSurfaceLight = Color.parseColor("#20202E")
    private val colPurple = Color.parseColor("#8B6FF8")
    private val colPurpleDim = Color.parseColor("#2A2140")
    private val colGreen = Color.parseColor("#22C55E")
    private val colGreenDim = Color.parseColor("#123420")
    private val colGray = Color.parseColor("#2B2B3A")
    private val colTextPrimary = Color.WHITE
    private val colTextSecondary = Color.parseColor("#9A9AAE")
    private val colRed = Color.parseColor("#F87171")

    private val backend by lazy { GoBackend(applicationContext) }
    private val tunnel = object : Tunnel {
        override fun getName() = "geny"
        override fun onStateChange(newState: Tunnel.State) {
            runOnUiThread { onTunnelStateChanged(newState) }
        }
    }
    private var tunnelState: Tunnel.State = Tunnel.State.DOWN
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private var statsRunnable: Runnable? = null
    private var statusRunnable: Runnable? = null
    private var lastState: PanelApi.ServerState? = null

    // Vues du tableau de bord, construites une fois et réutilisées
    private lateinit var root: FrameLayout
    private lateinit var powerCircle: TextView
    private lateinit var statusText: TextView
    private lateinit var codePill: TextView
    private lateinit var rxValue: TextView
    private lateinit var txValue: TextView
    private lateinit var passLabel: TextView
    private lateinit var passBadge: TextView
    private lateinit var passRemaining: TextView
    private lateinit var passProgressTrack: FrameLayout
    private lateinit var passProgressFill: View
    private lateinit var passMeta1: TextView
    private lateinit var passMeta2: TextView
    private lateinit var errorText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("geny", Context.MODE_PRIVATE)
        root = FrameLayout(this).apply { setBackgroundColor(colBg) }
        setContentView(root)
        renderCurrentScreen()
    }

    override fun onResume() {
        super.onResume()
        if (prefs.contains("code")) refreshStatus()
    }

    override fun onPause() {
        super.onPause()
        statsRunnable?.let { handler.removeCallbacks(it) }
        statusRunnable?.let { handler.removeCallbacks(it) }
    }

    private fun dp(v: Int): Int = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null, strokeWidthDp: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(strokeWidthDp), strokeColor)
        }
    private fun circle(color: Int, strokeColor: Int? = null, strokeWidthDp: Int = 0): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            if (strokeColor != null) setStroke(dp(strokeWidthDp), strokeColor)
        }

    // ---------------------------------------------------------------------
    // Routage entre l'écran d'activation et le tableau de bord
    // ---------------------------------------------------------------------
    private fun renderCurrentScreen() {
        root.removeAllViews()
        if (prefs.contains("code") && prefs.contains("server_url") && prefs.contains("config")) {
            buildDashboard()
            refreshStatus()
            applyTunnelVisuals(tunnelState)
        } else {
            buildActivationScreen()
        }
    }

    // ---------------------------------------------------------------------
    // Écran d'activation (première utilisation, ou après "Changer de code")
    // ---------------------------------------------------------------------
    private fun buildActivationScreen() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
        }

        col.addView(badgeAndTitle())
        col.addView(spacer(28))

        col.addView(sectionLabel("Adresse du panel"))
        val serverInput = styledInput("http://2.31.209.3:3000")
        col.addView(serverInput)
        col.addView(spacer(16))

        col.addView(sectionLabel("Code d'accès"))
        val codeInput = styledInput("GENY-xxxx")
        col.addView(codeInput)
        col.addView(spacer(20))

        errorText = TextView(this).apply {
            setTextColor(colRed)
            textSize = 14f
            visibility = View.GONE
        }
        col.addView(errorText)

        val activateBtn = primaryButton("Activer le code") {
            val server = serverInput.text.toString().trim()
            val code = codeInput.text.toString().trim()
            if (server.isEmpty() || code.isEmpty()) {
                showError("Renseigne l'adresse du panel et le code")
                return@primaryButton
            }
            doRedeem(server, code)
        }
        col.addView(activateBtn)

        scroll.addView(col)
        root.addView(scroll, matchParent())
    }

    private fun doRedeem(server: String, code: String) = lifecycleScope.launch {
        errorText.visibility = View.GONE
        try {
            val state = withContext(Dispatchers.IO) { PanelApi.redeem(server, code, PanelApi.deviceId(this@MainActivity)) }
            prefs.edit()
                .putString("server_url", server)
                .putString("code", code)
                .putString("config", state.config)
                .apply()
            lastState = state
            renderCurrentScreen()
        } catch (e: PanelApi.ApiException) {
            showError("Code refusé : ${e.message}")
        } catch (e: Exception) {
            showError("Erreur réseau : ${e.message}")
        }
    }

    private fun showError(msg: String) {
        if (::errorText.isInitialized) { errorText.text = msg; errorText.visibility = View.VISIBLE }
    }

    // ---------------------------------------------------------------------
    // Tableau de bord (code déjà enregistré)
    // ---------------------------------------------------------------------
    private fun buildDashboard() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(40), dp(24), dp(32))
        }

        col.addView(badgeAndTitle())
        col.addView(spacer(24))

        col.addView(TextView(this).apply {
            text = "Votre connexion."
            setTextColor(colTextPrimary)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        })
        col.addView(TextView(this).apply {
            text = "Simple et privée."
            setTextColor(colPurple)
            textSize = 24f
            typeface = Typeface.DEFAULT_BOLD
        })
        col.addView(spacer(28))

        // Bouton d'alimentation
        val powerWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(160), dp(160)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        }
        powerCircle = TextView(this).apply {
            text = "⏻"
            textSize = 52f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setOnClickListener { onPowerPressed() }
        }
        powerWrap.addView(powerCircle)
        col.addView(powerWrap)
        col.addView(spacer(16))

        statusText = TextView(this).apply {
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        col.addView(statusText)
        col.addView(spacer(20))

        // Pastille de code
        val code = prefs.getString("code", "") ?: ""
        val masked = if (code.length > 14) code.take(9) + "…" + code.takeLast(4) else code
        val pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = rounded(colPurpleDim, 24, colPurple, 1)
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        codePill = TextView(this).apply {
            text = masked
            setTextColor(colTextPrimary)
            typeface = Typeface.MONOSPACE
            textSize = 15f
        }
        val copyBtn = TextView(this).apply {
            text = "Copier"
            setTextColor(colPurple)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 14f
            setPadding(dp(16), 0, 0, 0)
            setOnClickListener {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("code", code))
                Toast.makeText(this@MainActivity, "Code copié", Toast.LENGTH_SHORT).show()
            }
        }
        pillRow.addView(codePill, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        pillRow.addView(copyBtn)
        col.addView(pillRow)
        col.addView(spacer(24))

        // Cartes Réception / Envoi
        val statsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        statsRow.addView(statCard("↓", colPurple, "Réception") { rxValue = it }, weight1())
        statsRow.addView(spacer(12, horizontal = true))
        statsRow.addView(statCard("↑", colGreen, "Envoi") { txValue = it }, weight1())
        col.addView(statsRow)
        col.addView(spacer(20))

        // Carte de forfait
        col.addView(buildPassCard())
        col.addView(spacer(28))

        val changeBtn = outlinedButton("Changer de code") {
            prefs.edit().remove("code").remove("server_url").remove("config").apply()
            if (tunnelState == Tunnel.State.UP) toggleTunnel(Tunnel.State.DOWN)
            renderCurrentScreen()
        }
        col.addView(changeBtn)
        col.addView(spacer(12))

        val advancedToggle = TextView(this).apply {
            text = "Options avancées (coller une configuration .conf)"
            setTextColor(colTextSecondary)
            textSize = 13f
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val advancedBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val manualConf = EditText(this).apply {
            hint = "Colle ici la configuration .conf"
            setHintTextColor(colTextSecondary)
            setTextColor(colTextPrimary)
            minLines = 6
            gravity = Gravity.TOP
            background = rounded(colSurface, 12)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val manualConnectBtn = outlinedButton("Connecter cette configuration") {
            connect(manualConf.text.toString())
        }
        advancedBox.addView(spacer(12))
        advancedBox.addView(manualConf)
        advancedBox.addView(spacer(12))
        advancedBox.addView(manualConnectBtn)
        advancedToggle.setOnClickListener {
            advancedBox.visibility = if (advancedBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        col.addView(advancedToggle)
        col.addView(advancedBox)

        scroll.addView(col)
        root.addView(scroll, matchParent())
    }

    private fun buildPassCard(): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colSurface, 16)
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        passLabel = TextView(this).apply {
            setTextColor(colTextPrimary)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 16f
        }
        passBadge = TextView(this).apply {
            setTextColor(colPurple)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 13f
            background = rounded(colPurpleDim, 12)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        top.addView(passLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(passBadge)
        card.addView(top)
        card.addView(spacer(14))

        passRemaining = TextView(this).apply {
            setTextColor(colPurple)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 20f
        }
        card.addView(passRemaining)
        card.addView(spacer(10))

        passProgressTrack = FrameLayout(this).apply {
            background = rounded(colGray, 6)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10))
        }
        passProgressFill = View(this).apply {
            background = rounded(colPurple, 6)
            layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        passProgressTrack.addView(passProgressFill)
        card.addView(passProgressTrack)
        card.addView(spacer(10))

        passMeta1 = TextView(this).apply { setTextColor(colTextSecondary); textSize = 13f }
        passMeta2 = TextView(this).apply { setTextColor(colTextSecondary); textSize = 13f }
        card.addView(passMeta1)
        card.addView(passMeta2)
        return card
    }

    private fun statCard(glyph: String, glyphColor: Int, label: String, captureValue: (TextView) -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(colSurface, 16)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val iconBadge = TextView(this).apply {
            text = glyph
            setTextColor(glyphColor)
            textSize = 16f
            gravity = Gravity.CENTER
            background = circle(colSurfaceLight)
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32))
        }
        card.addView(iconBadge)
        card.addView(spacer(8))
        card.addView(TextView(this).apply { text = label; setTextColor(colTextSecondary); textSize = 13f })
        val value = TextView(this).apply {
            text = "0,0 Mo"
            setTextColor(colTextPrimary)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 20f
        }
        card.addView(value)
        captureValue(value)
        return card
    }

    // ---------------------------------------------------------------------
    // Connexion WireGuard
    // ---------------------------------------------------------------------
    private var pendingConfigText: String? = null

    private fun onPowerPressed() {
        if (tunnelState == Tunnel.State.UP) {
            toggleTunnel(Tunnel.State.DOWN)
        } else {
            val conf = prefs.getString("config", null)
            if (conf.isNullOrBlank()) {
                Toast.makeText(this, "Aucune configuration enregistrée", Toast.LENGTH_LONG).show()
                return
            }
            connect(conf)
        }
    }

    private fun connect(configText: String) {
        if (configText.isBlank()) { Toast.makeText(this, "Configuration vide", Toast.LENGTH_LONG).show(); return }
        pendingConfigText = configText
        val intent = VpnService.prepare(this)
        if (intent != null) startActivityForResult(intent, 1) else toggleTunnel(Tunnel.State.UP)
    }

    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 1 && res == Activity.RESULT_OK) toggleTunnel(Tunnel.State.UP)
    }

    private fun toggleTunnel(state: Tunnel.State) = lifecycleScope.launch {
        try {
            withContext(Dispatchers.IO) {
                val text = pendingConfigText ?: prefs.getString("config", "") ?: ""
                val cfg = Config.parse(ByteArrayInputStream(text.toByteArray()))
                backend.setState(tunnel, state, cfg)
            }
        } catch (e: Exception) {
            Toast.makeText(this@MainActivity, "Erreur : ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun onTunnelStateChanged(state: Tunnel.State) {
        tunnelState = state
        if (::powerCircle.isInitialized) applyTunnelVisuals(state)
        if (state == Tunnel.State.UP) startStatsLoop() else stopStatsLoop()
    }

    private fun applyTunnelVisuals(state: Tunnel.State) {
        val up = state == Tunnel.State.UP
        powerCircle.background = circle(if (up) colGreen else colGray, if (up) null else colTextSecondary, if (up) 0 else 1)
        statusText.text = if (up) "Vous êtes connecté" else "Déconnecté"
        statusText.setTextColor(if (up) colGreen else colTextSecondary)
    }

    // ---------------------------------------------------------------------
    // Rafraîchissement périodique : trafic (toutes les 5s) et quota (toutes les 30s)
    // ---------------------------------------------------------------------
    private fun startStatsLoop() {
        stopStatsLoop()
        val r = object : Runnable {
            override fun run() {
                updateStats()
                handler.postDelayed(this, 5000)
            }
        }
        statsRunnable = r
        handler.post(r)
    }
    private fun stopStatsLoop() { statsRunnable?.let { handler.removeCallbacks(it) } }

    private fun updateStats() {
        if (!::rxValue.isInitialized) return
        lifecycleScope.launch {
            try {
                val stats = withContext(Dispatchers.IO) { backend.getStatistics(tunnel) }
                // API de com.wireguard.android.backend.Statistics non vérifiée hors-ligne :
                // totalRx()/totalTx() d'après la bibliothèque officielle ; à ajuster si différent.
                val rx = stats.totalRx()
                val tx = stats.totalTx()
                rxValue.text = formatBytes(rx)
                txValue.text = formatBytes(tx)
            } catch (_: Exception) {
                // La bibliothèque WireGuard peut exposer une API légèrement différente ;
                // on laisse simplement les compteurs à leur dernière valeur connue.
            }
        }
    }

    private fun refreshStatus() {
        val server = prefs.getString("server_url", null)
        val code = prefs.getString("code", null)
        if (server == null || code == null) return
        lifecycleScope.launch {
            try {
                val state = withContext(Dispatchers.IO) { PanelApi.status(server, code) }
                lastState = state
                applyPassState(state)
            } catch (_: Exception) {
                // Pas de réseau ou serveur injoignable : on garde le dernier état affiché.
            }
        }
        statusRunnable?.let { handler.removeCallbacks(it) }
        val r = Runnable { refreshStatus() }
        statusRunnable = r
        handler.postDelayed(r, 30_000)
    }

    private fun applyPassState(s: PanelApi.ServerState) {
        if (!::passLabel.isInitialized) return
        passLabel.text = s.label
        if (s.quotaGb > 0) {
            passBadge.text = "${s.percent ?: 0}%"
            passRemaining.text = "${fmt1(s.remainingGb ?: 0.0)} Go restants"
            val pct = (s.percent ?: 0).coerceIn(0, 100)
            passProgressTrack.post {
                val w = passProgressTrack.width
                passProgressFill.layoutParams = (passProgressFill.layoutParams as FrameLayout.LayoutParams).apply {
                    width = (w * pct / 100f).toInt()
                }
                passProgressFill.requestLayout()
            }
            passProgressFill.background = rounded(if (s.overQuota) colRed else colPurple, 6)
            passMeta1.text = "${fmt1(s.usedGb)} Go utilisés sur ${fmt1(s.quotaGb)} Go"
        } else {
            passBadge.text = "Illimité"
            passRemaining.text = "Données illimitées"
            passProgressFill.layoutParams = (passProgressFill.layoutParams as FrameLayout.LayoutParams).apply { width = 0 }
            passMeta1.text = "${fmt1(s.usedGb)} Go utilisés"
        }
        val etat = when {
            s.suspended -> "Suspendu"
            s.expired -> "Forfait expiré"
            s.overQuota -> "Quota atteint"
            else -> "Forfait actif · ${formatRemaining(s.remainingMs)}"
        }
        passMeta2.text = "$etat · ${s.devicesUsed}/${s.maxDevices} appareil${if (s.maxDevices > 1) "s" else ""}"
    }

    // ---------------------------------------------------------------------
    // Petits constructeurs de vues réutilisables
    // ---------------------------------------------------------------------
    private fun badgeAndTitle(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val badge = TextView(this).apply {
            text = "G"
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 18f
            gravity = Gravity.CENTER
            background = rounded(colPurple, 10)
            layoutParams = LinearLayout.LayoutParams(dp(36), dp(36))
        }
        val title = TextView(this).apply {
            text = "Geny Client"
            setTextColor(colTextPrimary)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 18f
            setPadding(dp(12), 0, 0, 0)
        }
        row.addView(badge)
        row.addView(title)
        return row
    }

    private fun sectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        setTextColor(colTextSecondary)
        textSize = 13f
        setPadding(0, 0, 0, dp(6))
    }

    private fun styledInput(hint: String): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(colTextSecondary)
        setTextColor(colTextPrimary)
        background = rounded(colSurface, 12)
        setPadding(dp(16), dp(14), dp(16), dp(14))
    }

    private fun primaryButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(Color.WHITE)
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        background = rounded(colPurple, 14)
        setPadding(0, dp(14), 0, dp(14))
        setOnClickListener { onClick() }
    }

    private fun outlinedButton(label: String, onClick: () -> Unit): Button = Button(this).apply {
        text = label
        setTextColor(colTextPrimary)
        isAllCaps = false
        background = rounded(Color.TRANSPARENT, 14, colGray, 1)
        setPadding(0, dp(12), 0, dp(12))
        setOnClickListener { onClick() }
    }

    private fun spacer(sizeDp: Int, horizontal: Boolean = false): View = View(this).apply {
        layoutParams = if (horizontal) LinearLayout.LayoutParams(dp(sizeDp), ViewGroup.LayoutParams.MATCH_PARENT)
        else LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(sizeDp))
    }
    private fun weight1() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
    private fun matchParent() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    private fun fmt1(v: Double): String = String.format(Locale.FRANCE, "%.1f", v)
    private fun formatBytes(b: Long): String {
        val mo = b / 1_000_000.0
        return if (mo >= 1000) String.format(Locale.FRANCE, "%.2f Go", mo / 1000.0)
        else String.format(Locale.FRANCE, "%.1f Mo", mo)
    }
    private fun formatRemaining(ms: Long?): String {
        if (ms == null) return "sans limite de durée"
        val j = ms / 86_400_000; val h = (ms % 86_400_000) / 3_600_000
        return if (j > 0) "$j j $h h restants" else "$h h restantes"
    }
}
