package com.philco.ps5livedb.phone

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {
    private val liveDbServer = LiveDbServer(8766)
    private var selectedDir: File? = null
    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        liveDbServer.start()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 36, 36, 36)
        }
        val title = TextView(this).apply { text = "PS5 LiveDB Celular (Banco Ao Vivo → TV Philco 40\")"; textSize = 19f }
        val ipInput = EditText(this).apply { hint = "IP do PC Servidor (ex: 192.168.1.100)"; setText("192.168.1.100") }
        val spProfile = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf("jogo1080", "cinema4k", "comp120", "wifi24"))
        }
        val spDlss = Spinner(this).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf("13 (DLSS 4.5 M)", "12 (DLSS 4.5 L)", "11 (DLSS 4 K)", "0 (Auto)"))
        }
        val btnDir = Button(this).apply { text = "📂 Escolher Pasta de Jogos (/PSGames)" }
        val btnSync = Button(this).apply { text = "🔄 Escanear Jogos + Atualizar TV & PC Ao Vivo" }
        val btnExportTv = Button(this).apply { text = "📺 Gerar Bundle de Config para App TV" }
        statusText = TextView(this).apply { text = "Banco Ao Vivo ativo na porta 8766. Pronto para parear com a TV." }

        listOf(title, ipInput, spProfile, spDlss, btnDir, btnSync, btnExportTv, statusText).forEach { layout.addView(it) }
        setContentView(layout)

        btnDir.setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 1001)
        }

        btnSync.setOnClickListener {
            val baseDir = selectedDir ?: File(Environment.getExternalStorageDirectory(), "PSGames")
            val cfg = buildConfig(spProfile.selectedItem.toString(), spDlss.selectedItem.toString())
            statusText.text = "Escaneando ${baseDir.absolutePath}..."
            thread {
                val games = LibraryScanner.scan(baseDir)
                liveDbServer.updateConfig(cfg)
                liveDbServer.updateLibrary(games)
                val pcIp = ipInput.text.toString().trim()
                if (pcIp.isNotEmpty()) {
                    SyncClient.pushToPc(games, cfg, pcIp) { ok, msg ->
                        runOnUiThread {
                            statusText.text = "TV Ao Vivo (porta 8766): ${games.size} jogos | PC: ${if (ok) "OK" else msg}"
                        }
                    }
                } else {
                    runOnUiThread { statusText.text = "TV Ao Vivo atualizada com ${games.size} jogos (porta 8766)." }
                }
            }
        }

        btnExportTv.setOnClickListener {
            val out = File(getExternalFilesDir(null), "tv_profile_bundle.json")
            out.writeText(liveDbServer.currentBundleJson())
            statusText.text = "Bundle da TV salvo em: ${out.absolutePath}"
        }
    }

    private fun buildConfig(profile: String, dlssLabel: String): JSONObject {
        val preset = dlssLabel.substringBefore(" ").toIntOrNull() ?: 13
        return LiveDbServer.defaultPhilcoConfig().apply {
            put("profile", profile)
            put("quality", if (profile == "cinema4k") "4K60" else if (profile == "wifi24") "720p60" else "1080p60")
            put("codec", if (profile == "wifi24") "AV1" else "HEVC")
            getJSONObject("shadps4").put("SHADPS4_DLSS_PRESET", preset)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001 && resultCode == RESULT_OK && data?.data != null) {
            val doc = DocumentFile.fromTreeUri(this, data.data!!)
            val path = doc?.uri?.path?.replace("/tree/primary:", "/storage/emulated/0/")
            if (path != null) {
                selectedDir = File(path)
                statusText.text = "Pasta selecionada: ${selectedDir?.absolutePath}"
            }
        }
    }

    override fun onDestroy() {
        liveDbServer.stop()
        super.onDestroy()
    }
}
