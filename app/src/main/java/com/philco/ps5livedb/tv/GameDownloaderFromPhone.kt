package com.philco.ps5livedb.tv

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object GameDownloaderFromPhone {
    fun downloadIfUrl(
        context: Context,
        gameName: String,
        urlOrPath: String,
        onStatus: (String) -> Unit
    ): Boolean {
        if (!urlOrPath.startsWith("http://") && !urlOrPath.startsWith("https://")) return false
        thread(name = "tv-game-download") {
            try {
                val outDir = File(context.getExternalFilesDir(null) ?: context.filesDir, "games_from_phone")
                outDir.mkdirs()
                val safeName = gameName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val dest = File(outDir, safeName)
                if (dest.exists() && dest.length() > 0L) {
                    onStatus("Jogo ja salvo na TV: ${dest.name} (${dest.length() / 1048576} MB)")
                    return@thread
                }
                onStatus("Baixando $gameName do celular Dados Games...")
                val conn = (URL(urlOrPath).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 60_000
                    requestMethod = "GET"
                }
                if (conn.responseCode != 200) {
                    onStatus("Erro HTTP ${conn.responseCode} ao baixar $gameName")
                    return@thread
                }
                val total = conn.contentLengthLong
                var downloaded = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(dest).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var lastPct = -1
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            downloaded += n
                            if (total > 0L) {
                                val pct = ((downloaded * 100L) / total).toInt()
                                if (pct != lastPct && pct % 10 == 0) {
                                    lastPct = pct
                                    onStatus("Baixando $gameName: $pct%")
                                }
                            }
                        }
                    }
                }
                onStatus("Jogo carregado na TV: ${dest.name} (${downloaded / 1048576} MB)")
            } catch (e: Exception) {
                onStatus("Falha ao baixar $gameName: ${e.message}")
            }
        }
        return true
    }
}
