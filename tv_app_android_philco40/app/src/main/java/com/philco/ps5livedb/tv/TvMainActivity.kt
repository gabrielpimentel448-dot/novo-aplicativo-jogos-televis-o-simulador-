package com.philco.ps5livedb.tv

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.wifi.WifiManager
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import java.net.URL
import java.net.HttpURLConnection
import android.util.Base64
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * TvMainActivity v3.0:
 * - Abre diretamente o Hub PS5 completo (ps5-philco40-tv-standalone.html embutido em assets/)
 * - Wi-Fi / Ethernet / IPv4 automaticos (sem tela manual de IP)
 * - Descoberta automatica do Dados Games (UDP 8767) e anuncio da TV-40 (UDP 5001)
 * - Bridge nativa @JavascriptInterface ("TvNative") + TvVpuWorkerPool (tv_bridge)
 * - Selo compacto no canto superior com logo neon |S| e status ao vivo
 */
class TvMainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var hudText: TextView
    private lateinit var hudPill: LinearLayout
    private val running = AtomicBoolean(true)
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile
    private var dadosGamesUrl: String = ""

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun pillBg(fill: String, stroke: String) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = 99f * resources.displayMetrics.density
        setColor(Color.parseColor(fill))
        setStroke(2, Color.parseColor(stroke))
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Inicia servico de ponte caso exista no repositorio
        try {
            val svcClass = Class.forName("com.philco.ps5livedb.tv.TvHubBridgeService")
            val companion = svcClass.getField("Companion").get(null)
            companion?.javaClass?.methods?.firstOrNull { it.name == "start" && it.parameterTypes.size == 1 }?.invoke(companion, this)
        } catch (_: Exception) {}

        acquireMulticastLock()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#04050E"))
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#04050E"))
            isFocusable = true
            isFocusableInTouchMode = true
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = true
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
            }
            addJavascriptInterface(TvNativeBridge(), "TvNative")
            webChromeClient = WebChromeClient()
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    pushAutoNetworkToWeb()
                    lastSyncedLibHash = 0
                }
            }
        }
        root.addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Selo discreto com Logo Neon |S| + status automatico (nao cobre o hub PS5)
        hudPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = pillBg("#D9060A18", "#38BDF8")
            setPadding(dp(8), dp(4), dp(12), dp(4))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                bottomMargin = dp(12)
                marginEnd = dp(14)
            }
        }
        hudPill.addView(TvBrandLogoView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginEnd = dp(8) }
        })
        hudText = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
        }
        hudPill.addView(hudText)
        hudPill.alpha = 0.86f
        hudPill.setOnClickListener { hudText.visibility = if (hudText.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        root.addView(hudPill)

        setContentView(root)
        updateHud()

        // Carrega a interface PS5 completa embutida em assets/
        val hasEmbeddedHtml = try { assets.list("")?.contains("ps5-philco40-tv-standalone.html") == true } catch (_: Exception) { false }
        if (hasEmbeddedHtml) {
            webView.loadUrl("file:///android_asset/ps5-philco40-tv-standalone.html")
        } else {
            webView.loadDataWithBaseURL(
                null,
                "<html><body style='background:#04050E;color:#fff;font-family:sans-serif;padding:32px'><h2>Philco 40\" PS5 GameHub TV</h2><p>Embutindo interface v3.0... Coloque o ZIP completo em Downloads e rode o script novamente.</p></body></html>",
                "text/html", "UTF-8", null
            )
        }

        // Threads VPU dedicadas para descoberta automatica
        TvVpuWorkerPool.vpuTv.execute { runDadosGamesAutoDiscovery() }
        TvVpuWorkerPool.vpuPad.execute { runTvBeaconLoop() }
        TvVpuWorkerPool.vpuSave.execute { syncDadosGamesLibraryLoop() }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && webView.canGoBack()) {
            webView.goBack()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        running.set(false)
        try { if (multicastLock?.isHeld == true) multicastLock?.release() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun acquireMulticastLock() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("philco_tv_v3_discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}
    }

    private fun updateHud() {
        val st = TvAutoWifiNetworkEngine.getStatus(this)
        val dg = if (dadosGamesUrl.isNotBlank()) "Dados OK" else "Buscando Dados"
        hudText.text = "● ${st.transport} (${st.ipAddress}) • TV-40 • $dg"
        hudPill.background = if (dadosGamesUrl.isNotBlank()) pillBg("#D9064E3B", "#34D399") else pillBg("#D9060A18", "#38BDF8")
    }

    private fun pushAutoNetworkToWeb() {
        val st = TvAutoWifiNetworkEngine.getStatus(this)
        val vpu = TvVpuWorkerPool.summaryJson()
        val js = """
            try {
              window.__TV_AUTO_NET__ = {connected:${st.connected},internet:${st.hasInternet},transport:'${st.transport}',ip:'${st.ipAddress}',dadosGamesUrl:'$dadosGamesUrl'};
              window.__TV_VPU__ = $vpu;
              if (typeof window.onTvAutoNetwork === 'function') window.onTvAutoNetwork(window.__TV_AUTO_NET__);
              if ('$dadosGamesUrl' && typeof window.onDadosGamesAutoFound === 'function') window.onDadosGamesAutoFound('$dadosGamesUrl');
            } catch(e) {}
        """.trimIndent()
        runOnUiThread { webView.evaluateJavascript(js, null) }
    }

    private fun httpGetText(urlStr: String, timeoutMs: Int = 2500): String? {
        return try {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
            }
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else null
        } catch (_: Exception) { null }
    }

    private fun runDadosGamesAutoDiscovery() {
        while (running.get()) {
            var foundUrl = ""
            val st = TvAutoWifiNetworkEngine.getStatus(this)
            // 1) Teste HTTP direto (funciona no mesmo celular e na mesma rede sem conflito UDP)
            val candidates = linkedSetOf("http://127.0.0.1:8766")
            if (st.ipAddress.isNotBlank() && st.ipAddress != "127.0.0.1") {
                candidates.add("http://${st.ipAddress}:8766")
            }
            for (cand in candidates) {
                val health = httpGetText("$cand/api/health", 1200)
                if (!health.isNullOrBlank() && health.contains("ok")) {
                    foundUrl = cand
                    break
                }
            }
            // 2) Fallback UDP broadcast usando porta efemera (nao da conflito com 8767 do Dados Games)
            if (foundUrl.isBlank()) {
                try {
                    DatagramSocket().use { sock ->
                        sock.broadcast = true
                        sock.soTimeout = 2000
                        val probe = "DISCOVER_DADOS_GAMES_V1".toByteArray(Charsets.UTF_8)
                        for (t in TvAutoWifiNetworkEngine.getBroadcastTargets(this)) {
                            runCatching { sock.send(DatagramPacket(probe, probe.size, t, 8767)) }
                        }
                        val buf = ByteArray(256)
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                        if (msg.startsWith("DADOS_GAMES_V1_OK|")) {
                            val parts = msg.split("|")
                            if (parts.size >= 3) foundUrl = "http://${parts[1]}:${parts[2]}"
                        }
                    }
                } catch (_: Exception) {}
            }
            if (foundUrl.isNotBlank() && foundUrl != dadosGamesUrl) {
                dadosGamesUrl = foundUrl
                runOnUiThread { updateHud() }
                pushAutoNetworkToWeb()
            }
            try { Thread.sleep(2500) } catch (_: InterruptedException) { break }
        }
    }

    @Volatile
    private var lastSyncedLibHash: Int = 0

    private fun syncDadosGamesLibraryLoop() {
        while (running.get()) {
            val base = dadosGamesUrl
            if (base.isNotBlank()) {
                val libJson = httpGetText("$base/api/library", 3500)
                if (!libJson.isNullOrBlank() && libJson.startsWith("{")) {
                    TvLightPanelCache.saveMetadataFromLibraryJson(this, libJson)
                    val h = libJson.hashCode()
                    if (h != lastSyncedLibHash) {
                        lastSyncedLibHash = h
                        injectLibraryIntoWebView(libJson, base)
                    }
                }
            }
            try { Thread.sleep(3000) } catch (_: InterruptedException) { break }
        }
    }

    private fun injectLibraryIntoWebView(libJson: String, baseUrl: String) {
        val b64 = Base64.encodeToString(libJson.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val safeBase = baseUrl.replace("'", "")
        val js = """
            (function(){
              try {
                const raw = decodeURIComponent(escape(atob('$b64')));
                const data = JSON.parse(raw);
                const list = Array.isArray(data.games) ? data.games : [];
                if (typeof appState !== 'undefined' && Array.isArray(appState.customGames)) {
                  const keep = appState.customGames.filter(g => !(g && g.source === 'dados_games'));
                  const mapped = list.map(item => ({
                    id: 'dg-' + item.id,
                    title: item.name || item.title || 'Jogo Dados Games',
                    platform: item.platform || item.system || 'PS5',
                    engine: 'stream',
                    url: item.streamUrl || ('$safeBase/api/games/' + item.id + '/stream'),
                    downloadUrl: item.downloadUrl || ('$safeBase/api/games/' + item.id + '/download'),
                    cover: item.coverUrl || ('$safeBase/api/games/' + item.id + '/cover'),
                    desc: 'Sincronizado ao vivo do Dados Games (' + (item.sizeMb || 0) + ' MB)',
                    dgSizeLabel: (item.sizeMb || 0) + ' MB',
                    source: 'dados_games',
                    custom: true
                  }));
                  appState.customGames = [...keep, ...mapped];
                  if (typeof sSet === 'function') sSet('ps5_custom_games', appState.customGames);
                  if (typeof dgWsConnected !== 'undefined') dgWsConnected = true;
                  if (typeof renderTilesAndHero === 'function') renderTilesAndHero();
                  if (typeof updateDadosGamesUI === 'function') updateDadosGamesUI();
                  if (typeof toast === 'function' && mapped.length) toast('Dados Games sincronizado: ' + mapped.length + ' jogo(s)!');
                }
              } catch(e) {}
            })();
        """.trimIndent()
        runOnUiThread {
            updateHud()
            webView.evaluateJavascript(js, null)
        }
    }

    private fun runTvBeaconLoop() {
        while (running.get()) {
            try {
                val st = TvAutoWifiNetworkEngine.getStatus(this)
                if (st.connected && st.ipAddress != "127.0.0.1") {
                    val reply = "PHILCO_TV_V8_PRO_OK|${st.ipAddress}|5000|TV-40|000000".toByteArray(Charsets.UTF_8)
                    DatagramSocket().use { sock ->
                        sock.broadcast = true
                        for (t in TvAutoWifiNetworkEngine.getBroadcastTargets(this)) {
                            runCatching { sock.send(DatagramPacket(reply, reply.size, t, 5001)) }
                        }
                    }
                }
            } catch (_: Exception) {}
            try { Thread.sleep(3000) } catch (_: InterruptedException) { break }
        }
    }

    inner class TvNativeBridge {
        @JavascriptInterface
        fun getNetworkStatusJson(): String {
            val st = TvAutoWifiNetworkEngine.getStatus(this@TvMainActivity)
            return JSONObject()
                .put("connected", st.connected)
                .put("hasInternet", st.hasInternet)
                .put("transport", st.transport)
                .put("ip", st.ipAddress)
                .put("dadosGamesUrl", dadosGamesUrl)
                .toString()
        }

        @JavascriptInterface
        fun getVpuSummaryJson(): String = TvVpuWorkerPool.summaryJson()

        @JavascriptInterface
        fun downloadGameFromPhone(name: String, url: String): Boolean {
            return GameDownloaderFromPhone.downloadIfUrl(this@TvMainActivity, name, url) { msg ->
                runOnUiThread {
                    hudText.text = msg
                    webView.evaluateJavascript("try{window.onTvDownloadStatus&&window.onTvDownloadStatus('${msg.replace("'", "")}');}catch(e){}", null)
                }
            }
        }
    
        @JavascriptInterface
        fun getLightPanelJson(): String = TvLightPanelCache.loadJson(this@TvMainActivity)

        @JavascriptInterface
        fun saveLightPanelJson(libraryJson: String): Int =
            TvLightPanelCache.saveMetadataFromLibraryJson(this@TvMainActivity, libraryJson)

        @JavascriptInterface
        fun openRemoteGameStream(gameId: String, name: String, streamUrl: String) {
            runOnUiThread {
                val safeName = name.replace("'", "")
                hudText.text = "Streaming remoto: $safeName"
                webView.evaluateJavascript(
                    "try{window.onRemoteGameReady&&window.onRemoteGameReady({id:'$gameId',name:'$safeName',streamUrl:'$streamUrl',mode:'remote_host'});}catch(e){}",
                    null
                )
            }
        }

        @JavascriptInterface
        fun syncStageSaveToPhone(gameId: String, stageLabel: String, stateJson: String): Boolean {
            if (dadosGamesUrl.isBlank()) return false
            TvVpuWorkerPool.vpuSave.execute {
                try {
                    val conn = (java.net.URL("$dadosGamesUrl/api/saves").openConnection() as java.net.HttpURLConnection).apply {
                        requestMethod = "POST"
                        doOutput = true
                        connectTimeout = 5000
                        readTimeout = 8000
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    }
                    val body = JSONObject()
                        .put("gameId", gameId)
                        .put("stage", stageLabel)
                        .put("state", stateJson)
                        .toString()
                        .toByteArray(Charsets.UTF_8)
                    conn.outputStream.use { it.write(body) }
                    val ok = conn.responseCode in 200..299
                    runOnUiThread {
                        if (ok) hudText.text = "Fase salva no celular: $stageLabel"
                    }
                } catch (_: Exception) {}
            }
            return true
        }

    }

    override fun onPostCreate(savedInstanceState: android.os.Bundle?) {
        super.onPostCreate(savedInstanceState)
        TvQuickBarHelper.attach(this)
    }

    private fun TvQuickBarHelper.attach(this) {
        try {
            val btn = android.widget.Button(this).apply {
                text = "📶 Wi-Fi"
                textSize = 11f
                setTextColor(android.graphics.Color.WHITE)
                setBackgroundColor(android.graphics.Color.parseColor("#B30A6E7A"))
                setOnClickListener { TvWifiSelectorHelper.showWifiDialog(this@TvMainActivity) }
            }
            val lp = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM or android.view.Gravity.START
            ).apply {
                setMargins(20, 0, 0, 20)
            }
            addContentView(btn, lp)
        } catch (_: Exception) {
        }
    }

}
