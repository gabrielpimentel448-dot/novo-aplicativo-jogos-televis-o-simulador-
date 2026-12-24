package com.philco.ps5livedb.tv

import android.widget.Toast

import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

/**
 * Interface 10-foot (Philco 40" Android TV) — atualiza jogos automaticamente a partir do Banco Ao Vivo do Celular,
 * mantem configuracoes dos simuladores editaveis na TV e inicia jogos com controle PS4 Bluetooth pareado.
 */
class TvMainActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var lastVersion = -1
    private var games: List<TvGameItem> = emptyList()
    private var activeConfig = JSONObject()
    private var padBridge: GamepadBridgeV8Pro? = null

    private lateinit var phoneUrlInput: EditText
    private lateinit var pcIpInput: EditText
    private lateinit var statusView: TextView
    private lateinit var listView: ListView
    private lateinit var spQuality: Spinner
    private lateinit var spDlss: Spinner

    private val livePoller = object : Runnable {
        override fun run() {
            val baseUrl = phoneUrlInput.text.toString().trim().ifEmpty { "http://192.168.1.105:8766" }
            LiveLibraryClient.fetchLibrary(baseUrl) { ver, list, cfg ->
                if (ver > lastVersion) {
                    lastVersion = ver
                    games = list
                    if (cfg != null) activeConfig = cfg
                    runOnUiThread {
                        listView.adapter = ArrayAdapter(
                            this@TvMainActivity,
                            android.R.layout.simple_list_item_1,
                            games.map { "[${it.system.uppercase()}]  ${it.name}  (${it.sizeMb} MB)  ▶ PLAY" }
                        )
                        statusView.text = "🟢 Sincronizado Ao Vivo (v$ver) · ${games.size} jogos prontos na TV Philco 40\""
                    }
                }
            }
            handler.postDelayed(this, 3000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        TvHubBridgeService.start(this)
        TvBluetoothHelper.requestPermissions(this)
        Toast.makeText(this, "TV-40 Hub ativo • Codigo: ${TvHubBridgeService.currentPairCode}", Toast.LENGTH_LONG).show()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0C10"))
            setPadding(40, 28, 40, 28)
        }

        val header = TextView(this).apply {
            text = "🎮 PHILCO 40\" PS5 GAMEHUB TV — BANCO AO VIVO + STREAMING"
            textSize = 22f
            setTextColor(Color.parseColor("#7DD3FC"))
        }

        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        phoneUrlInput = EditText(this).apply { setText("http://192.168.1.105:8766"); setTextColor(Color.WHITE); hint = "URL Celular LiveDB" }
        pcIpInput = EditText(this).apply { setText("192.168.1.100"); setTextColor(Color.WHITE); hint = "IP PC Streaming" }
        spQuality = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf("1080p60 HEVC", "4K60 HDR10", "720p60 AV1"))
        }
        spDlss = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf("DLSS 4.5 M (13)", "DLSS 4.5 L (12)", "FSR 2.2"))
        }
        val btnSaveSimCfg = Button(this).apply { text = "⚙ Salvar Config Simulador" }
        listOf(phoneUrlInput, pcIpInput, spQuality, spDlss, btnSaveSimCfg).forEach { bar.addView(it) }

        statusView = TextView(this).apply {
            text = "Aguardando pareamento com Celular LiveDB (porta 8766)..."
            setTextColor(Color.parseColor("#CBD5E1"))
            setPadding(0, 12, 0, 12)
        }

        listView = ListView(this).apply {
            setBackgroundColor(Color.parseColor("#111827"))
            setOnItemClickListener { _, _, pos, _ ->
                val g = games.getOrNull(pos) ?: return@setOnItemClickListener
                val pcIp = pcIpInput.text.toString().trim()
                padBridge?.close()
                padBridge = GamepadBridgeV8Pro(pcIp, 5000)
                statusView.text = "▶ Iniciando ${g.name} (${g.system.uppercase()}) no servidor $pcIp..."
                LiveLibraryClient.launchOnPc(pcIp, g) { ok, msg ->
                    runOnUiThread { statusView.text = if (ok) "🎮 Rodando ${g.name} (Controle PS4 BT ativo!)" else "Erro: $msg" }
                }
            }
        }

        btnSaveSimCfg.setOnClickListener {
            activeConfig.put("quality", spQuality.selectedItem.toString().substringBefore(" "))
            activeConfig.put("overscanPct", 2)
            activeConfig.put("touchOverlay", false)
            val pcUrl = "http://${pcIpInput.text.toString().trim()}:8765"
            LiveLibraryClient.pushConfigUpdate(pcUrl, activeConfig) { ok ->
                runOnUiThread { statusView.text = if (ok) "✅ Config dos simuladores salva e sincronizada!" else "Aviso: PC offline" }
            }
        }

        listOf(header, bar, statusView, listView).forEach { root.addView(it) }
        setContentView(root)
        handler.post(livePoller)
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val lx = (event.getAxisValue(MotionEvent.AXIS_X) * 32767).toInt().toShort()
        val ly = (event.getAxisValue(MotionEvent.AXIS_Y) * 32767).toInt().toShort()
        val rx = (event.getAxisValue(MotionEvent.AXIS_Z) * 32767).toInt().toShort()
        val ry = (event.getAxisValue(MotionEvent.AXIS_RZ) * 32767).toInt().toShort()
        val l2 = (event.getAxisValue(MotionEvent.AXIS_LTRIGGER) * 255).toInt()
        val r2 = (event.getAxisValue(MotionEvent.AXIS_RTRIGGER) * 255).toInt()
        padBridge?.sendState(0, lx, ly, rx, ry, l2, r2)
        return super.onGenericMotionEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val bit = when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> 1
            KeyEvent.KEYCODE_BUTTON_B -> 2
            KeyEvent.KEYCODE_BUTTON_X -> 4
            KeyEvent.KEYCODE_BUTTON_Y -> 8
            KeyEvent.KEYCODE_BUTTON_L1 -> 16
            KeyEvent.KEYCODE_BUTTON_R1 -> 32
            else -> 0
        }
        if (bit != 0) padBridge?.sendState(bit, 0, 0, 0, 0, 0, 0)
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        handler.removeCallbacks(livePoller)
        padBridge?.close()
        super.onDestroy()
    }
}
