package com.philco.ps5livedb.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import java.net.HttpURLConnection
import java.net.URL

object TvEmulatorPlayerHelper {

    private const val PREFS = "tv_emulator_prefs"
    private const val KEY_IP = "dados_games_ip"
    private const val KEY_PORT = "dados_games_port"

    private val LOCAL_EMULATORS = listOf(
        Triple("PS1 (DuckStation / ePSXe)", listOf("com.github.stenzek.duckstation", "com.epsxe.ePSXe"), "PS1"),
        Triple("PSP (PPSSPP / Gold)", listOf("org.ppsspp.ppssppgold", "org.ppsspp.ppsspp"), "PSP"),
        Triple("PS2 (NetherSX2 / AetherSX2)", listOf("xyz.aethersx2.android", "com.aethersx2.android"), "PS2"),
        Triple("Retrô (RetroArch)", listOf("com.retroarch.aarch64", "com.retroarch"), "RETRO")
    )

    fun showMenu(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val savedIp = prefs.getString(KEY_IP, "192.168.15.17") ?: "192.168.15.17"
        val savedPort = prefs.getInt(KEY_PORT, 8768)

        val items = mutableListOf(
            "📡 Conectar Auto (IP salvo / Localhost :$savedPort)",
            "🧪 Testar Conexão ($savedIp:$savedPort)",
            "⚙️ Definir IP e Porta"
        )
        val actions = mutableListOf<() -> Unit>(
            { autoConnect(activity, savedIp, savedPort) },
            { testStreamConnection(activity, savedIp, savedPort) },
            { promptIpPort(activity) }
        )

        for ((label, pkgs, _) in LOCAL_EMULATORS) {
            val found = findInstalled(activity, pkgs)
            items.add("${if (found != null) "✅" else "❌"} Abrir $label na TV")
            actions.add {
                if (found != null) {
                    try {
                        val intent = activity.packageManager.getLaunchIntentForPackage(found)
                        intent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        if (intent != null) activity.startActivity(intent)
                    } catch (e: Exception) {
                        Toast.makeText(activity, "Erro: ${e.message}", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(activity, "$label não instalado nesta TV.", Toast.LENGTH_LONG).show()
                }
            }
        }
        AlertDialog.Builder(activity).setTitle("📺 Emuladores MASTER v7")
            .setItems(items.toTypedArray()) { _, i -> actions[i].invoke() }
            .setNegativeButton("Fechar", null).show()
    }

    private fun autoConnect(activity: Activity, savedIp: String, port: Int) {
        Toast.makeText(activity, "Procurando stream em :$port...", Toast.LENGTH_SHORT).show()
        Thread {
            val candidates = listOf(savedIp, "127.0.0.1").distinct()
            var hit: String? = null
            for (ip in candidates) {
                try {
                    val conn = URL("http://$ip:$port/api/screen/status").openConnection() as HttpURLConnection
                    conn.connectTimeout = 1200; conn.readTimeout = 1200
                    val code = conn.responseCode
                    conn.disconnect()
                    if (code in 200..299) { hit = ip; break }
                } catch (_: Exception) {}
            }
            val finalIp = hit ?: savedIp
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (hit != null) {
                    activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_IP, hit).apply()
                }
                openLiveStreamOverlay(activity, finalIp, port)
            }
        }.start()
    }

    private fun testStreamConnection(activity: Activity, ip: String, port: Int) {
        Thread {
            val msg = try {
                val conn = URL("http://$ip:$port/api/screen/status").openConnection() as HttpURLConnection
                conn.connectTimeout = 2500; conn.readTimeout = 2500
                val code = conn.responseCode
                val body = conn.inputStream.bufferedReader().readText()
                conn.disconnect()
                "OK ($code) — $body"
            } catch (e: Exception) {
                "Sem resposta em $ip:$port (${e.message})."
            }
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                AlertDialog.Builder(activity).setTitle("🧪 Teste :$port").setMessage(msg)
                    .setPositiveButton("Abrir ao Vivo") { _, _ -> openLiveStreamOverlay(activity, ip, port) }
                    .setNegativeButton("Fechar", null).show()
            }
        }.start()
    }

    private fun promptIpPort(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 8) }
        val ipIn = EditText(activity).apply { setText(prefs.getString(KEY_IP, "192.168.15.17")); hint = "IP do Dados Games" }
        val portIn = EditText(activity).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(prefs.getInt(KEY_PORT, 8768).toString()); hint = "Porta (8768)" }
        box.addView(ipIn); box.addView(portIn)
        AlertDialog.Builder(activity).setTitle("IP e Porta (Dados Games)").setView(box)
            .setPositiveButton("Salvar e Conectar") { _, _ ->
                val ip = ipIn.text.toString().trim()
                val port = portIn.text.toString().toIntOrNull() ?: 8768
                prefs.edit().putString(KEY_IP, ip).putInt(KEY_PORT, port).apply()
                openLiveStreamOverlay(activity, ip, port)
            }.setNegativeButton("Cancelar", null).show()
    }

    fun openLiveStreamOverlay(activity: Activity, ip: String, port: Int = 8768) {
        val root = activity.window.decorView as ViewGroup
        root.findViewWithTag<FrameLayout>("tv_live_emu_overlay")?.let { root.removeView(it) }
        val streamUrl = "http://$ip:$port/api/screen/stream"
        val html = """
            <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
            <style>
              body{margin:0;background:#000;overflow:hidden;height:100vh;color:#e2e8f0;font-family:sans-serif;display:flex;align-items:center;justify-content:center}
              img{width:100vw;height:100vh;object-fit:contain;background:#000;transition:filter .2s}
              #hud{position:fixed;top:12px;left:14px;display:flex;flex-wrap:wrap;gap:6px;align-items:center;background:rgba(2,6,23,.82);padding:6px 10px;border-radius:10px;border:1px solid #38bdf8;font-size:11px;z-index:20}
              .btn{background:#0f172a;color:#e2e8f0;border:1px solid #475569;border-radius:6px;padding:4px 8px;font-size:11px}
              #msg{position:fixed;bottom:18px;left:50%;transform:translateX(-50%);background:rgba(2,6,23,.88);padding:8px 14px;border-radius:10px;font-size:12px;border:1px solid #38bdf8;z-index:20}
            </style></head><body>
            <div id="hud">
              <span id="stat">Conectando...</span>
              <button class="btn" onclick="setMode('auto')">Auto</button>
              <button class="btn" onclick="setMode('turbo')">Turbo</button>
              <button class="btn" onclick="setMode('balanced')">HD</button>
              <button class="btn" onclick="setMode('quality')">Qual.</button>
              <button class="btn" onclick="cycleAspect()" id="aspBtn">Fit</button>
              <button class="btn" onclick="cycleFilter()" id="fltBtn">Cor: Normal</button>
              <button class="btn" onclick="reconnect()">↻</button>
            </div>
            <div id="msg">Aguardando vídeo em $ip:$port...</div>
            <img id="v" src="$streamUrl" onload="ok()" onerror="err()" />
            <script>
              var t=null,ai=0,fi=0;
              var as=[['Fit','contain','100vw'],['16:9 Fill','cover','100vw'],['4:3 Clássico','contain','75vw']];
              var fs=[['Cor: Normal','none'],['Cor: Nitidez+','contrast(1.12) saturate(1.12)'],['Cor: HDR Pop','contrast(1.18) saturate(1.25) brightness(1.06)']];
              function ok(){document.getElementById('msg').style.display='none';if(t){clearTimeout(t);t=null;}}
              function err(){document.getElementById('msg').innerText='Reconectando em $ip:$port...';document.getElementById('msg').style.display='block';if(!t){t=setTimeout(reconnect,2500);}}
              function reconnect(){t=null;document.getElementById('v').src='$streamUrl?t='+Date.now();}
              function setMode(m){fetch('http://$ip:$port/api/screen/profile?mode='+m).catch(function(){});}
              function cycleAspect(){ai=(ai+1)%as.length;var a=as[ai],v=document.getElementById('v');v.style.objectFit=a[1];v.style.width=a[2];document.getElementById('aspBtn').innerText=a[0];}
              function cycleFilter(){fi=(fi+1)%fs.length;var f=fs[fi];document.getElementById('v').style.filter=f[1];document.getElementById('fltBtn').innerText=f[0];}
              setInterval(function(){fetch('http://$ip:$port/api/screen/status').then(function(r){return r.json();}).then(function(s){document.getElementById('stat').innerText=(s.profile||'auto').toUpperCase()+' • '+(s.fps||0)+' FPS • '+(s.kbps||0)+' kbps • '+(s.encode_ms||0)+'ms';}).catch(function(){document.getElementById('stat').innerText='Sem sinal';});},2000);
            </script></body></html>
        """.trimIndent()

        val overlay = FrameLayout(activity).apply { tag = "tv_live_emu_overlay"; setBackgroundColor(Color.BLACK) }
        val wv = WebView(activity).apply {
            settings.javaScriptEnabled = true; settings.loadWithOverviewMode = true; settings.useWideViewPort = true
            loadDataWithBaseURL("http://$ip:$port/", html, "text/html", "UTF-8", null)
        }
        val closeBtn = Button(activity).apply {
            text = "✖ Voltar PS5"; textSize = 11f; setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#CC991B1B"))
            setOnClickListener { wv.stopLoading(); wv.destroy(); root.removeView(overlay) }
        }
        overlay.addView(wv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        overlay.addView(closeBtn, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply { setMargins(0, 12, 16, 0) })
        root.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun findInstalled(context: Context, pkgs: List<String>): String? {
        for (p in pkgs) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.packageManager.getPackageInfo(p, PackageManager.PackageInfoFlags.of(0))
                else @Suppress("DEPRECATION") context.packageManager.getPackageInfo(p, 0)
                return p
            } catch (_: PackageManager.NameNotFoundException) {}
        }
        return null
    }
}
