package com.philco.ps5livedb.phone

import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Banco de Dados Ao Vivo embarcado no Celular (porta 8766).
 * A TV Philco 40" consulta /api/library e /api/config em tempo real e atualiza a tela automaticamente.
 */
class LiveDbServer(private val port: Int = 8766) {
    @Volatile private var running = false
    private var serverSocket: ServerSocket? = null
    private val version = AtomicInteger(1)
    @Volatile private var games: List<GameEntry> = emptyList()
    @Volatile private var configJson: JSONObject = defaultPhilcoConfig()

    fun updateLibrary(newGames: List<GameEntry>) {
        games = newGames
        version.incrementAndGet()
    }

    fun updateConfig(newConfig: JSONObject) {
        configJson = newConfig
        version.incrementAndGet()
    }

    fun currentBundleJson(): String = JSONObject().apply {
        put("version", version.get())
        put("games", LibraryScanner.toJsonArray(games))
        put("config", configJson)
    }.toString(2)

    fun start() {
        if (running) return
        running = true
        thread(isDaemon = true, name = "PhoneLiveDbServer") {
            try {
                serverSocket = ServerSocket(port)
                while (running) {
                    val client = serverSocket?.accept() ?: break
                    thread(isDaemon = true) { handleClient(client) }
                }
            } catch (_: Exception) {
            }
        }
    }

    fun stop() {
        running = false
        try { serverSocket?.close() } catch (_: Exception) {}
    }

    private fun handleClient(socket: java.net.Socket) {
        socket.use { s ->
            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
            val reqLine = reader.readLine() ?: return
            val parts = reqLine.split(" ")
            val method = parts.getOrNull(0) ?: "GET"
            val path = parts.getOrNull(1) ?: "/"

            var contentLength = 0
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isBlank()) break
                if (h.lowercase().startsWith("content-length:")) {
                    contentLength = h.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }

            if (method == "POST" && path == "/api/config" && contentLength > 0) {
                val buf = CharArray(contentLength)
                reader.read(buf, 0, contentLength)
                try {
                    updateConfig(JSONObject(String(buf)))
                } catch (_: Exception) {}
            }

            val payload = when (path) {
                "/api/library" -> JSONObject().apply {
                    put("version", version.get())
                    put("games", LibraryScanner.toJsonArray(games))
                }.toString()
                "/api/config" -> JSONObject().apply {
                    put("version", version.get())
                    put("config", configJson)
                }.toString()
                else -> currentBundleJson()
            }
            val bytes = payload.toByteArray(Charsets.UTF_8)
            val resp = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: application/json; charset=utf-8\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Content-Length: ${bytes.size}\r\n\r\n")
            }
            s.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
            s.getOutputStream().write(bytes)
            s.getOutputStream().flush()
        }
    }

    companion object {
        fun defaultPhilcoConfig(): JSONObject = JSONObject().apply {
            put("profile", "jogo1080")
            put("tvModel", "Philco 40 Android TV")
            put("overscanPct", 2)
            put("touchOverlay", false)
            put("quality", "1080p60")
            put("codec", "HEVC")
            put("transport", "WiFi-UDP-5000")
            put("abr", true)
            put("fec", true)
            put("audioPipeline", "opus192")
            put("shadps4", JSONObject().apply {
                put("SHADPS4_DLSS", 1)
                put("SHADPS4_DLSS_PRESET", 13)
                put("SHADPS4_SCREEN_PERCENT", 100)
                put("SHADPS4_VSYNC_DIVIDER", 1)
                put("SHADPS4_PERF_MODE", "off")
            })
        }
    }
}
