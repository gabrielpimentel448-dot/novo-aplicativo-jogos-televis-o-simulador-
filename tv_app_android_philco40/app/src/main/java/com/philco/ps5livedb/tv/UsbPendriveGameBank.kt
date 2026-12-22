package com.philco.ps5livedb.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

data class UsbGameRules(
    val quality: String = "1080p60",
    val deadzone: Float = 0.08f,
    val stage: String = "Fase 1 (Início)",
    val notes: String = "Philco 40\" TV · Zero-Copy USB"
)

data class UsbGamePanel(
    val id: String,
    val title: String,
    val platform: String,
    val fileName: String,
    val documentUri: String,
    val volumeLabel: String,
    val sizeBytes: Long,
    val fingerprint: String = "",
    val rules: UsbGameRules = UsbGameRules()
)

/**
 * Banco de Jogos USB v2.2 (Zero-Copy + Fingerprint 64KB + Export/Import + Auto-detecção)
 */
class UsbPendriveGameBank(private val context: Context) {

    private val prefs = context.getSharedPreferences("ps5_usb_game_bank", Context.MODE_PRIVATE)
    private val supportedExts = mapOf(
        "iso" to "PS2/PS3", "bin" to "PS2/PS4", "img" to "PS2", "chd" to "PS2/Retrô",
        "pkg" to "PS3/PS4/PS5", "elf" to "PS4/PS5", "zar" to "PS4/PS5",
        "cue" to "Retrô", "zip" to "Retrô", "7z" to "Retrô", "smc" to "Retrô", "gba" to "Retrô"
    )

    fun saveTreePermission(treeUri: Uri) {
        context.contentResolver.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        prefs.edit().putString("usb_tree_uri", treeUri.toString()).apply()
    }

    fun getSavedTreeUri(): Uri? = prefs.getString("usb_tree_uri", null)?.let { Uri.parse(it) }

    fun scanPendriveGames(treeUri: Uri, volumeLabel: String = "PENDRIVE USB", platformFilter: String = "ALL", query: String = ""): List<UsbGamePanel> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val found = mutableListOf<UsbGamePanel>()
        walkDir(root, volumeLabel, found, depth = 0)
        val q = query.trim().lowercase()
        return found.filter { g ->
            val okPlat = platformFilter == "ALL" || g.platform.contains(platformFilter, ignoreCase = true)
            val okQuery = q.isEmpty() || g.title.lowercase().contains(q) || g.fileName.lowercase().contains(q)
            okPlat && okQuery
        }
    }

    private fun walkDir(dir: DocumentFile, volumeLabel: String, out: MutableList<UsbGamePanel>, depth: Int) {
        if (depth > 3) return
        for (doc in dir.listFiles()) {
            if (doc.isDirectory) {
                walkDir(doc, volumeLabel, out, depth + 1)
            } else if (doc.isFile) {
                val name = doc.name ?: continue
                val ext = name.substringAfterLast('.', "").lowercase()
                val platform = supportedExts[ext] ?: continue
                val cleanTitle = name.substringBeforeLast('.').replace(Regex("[._-]+"), " ").trim()
                val fp = computeLightweightFingerprint(doc.uri, doc.length(), doc.lastModified())
                out.add(
                    UsbGamePanel(
                        id = "usb-${name.hashCode()}",
                        title = cleanTitle,
                        platform = platform,
                        fileName = name,
                        documentUri = doc.uri.toString(),
                        volumeLabel = volumeLabel,
                        sizeBytes = doc.length(),
                        fingerprint = fp,
                        rules = UsbGameRules()
                    )
                )
            }
        }
    }

    /** Lê no máximo 64 KB do início do arquivo para validar identidade sem copiar o jogo. */
    private fun computeLightweightFingerprint(uri: Uri, size: Long, lastMod: Long): String {
        return runCatching {
            val buf = ByteArray(65536)
            var h = 0x811c9dc5.toInt()
            val input: InputStream? = context.contentResolver.openInputStream(uri)
            input?.use {
                val n = it.read(buf)
                var i = 0
                while (i < n) {
                    h = (h xor (buf[i].toInt() and 0xFF)) * 16777619
                    i += 16
                }
            }
            "${size.toString(36)}-${lastMod.toString(36)}-${Integer.toHexString(h)}"
        }.getOrDefault("${size.toString(36)}-${lastMod.toString(36)}")
    }

    fun exportCatalogJson(): String {
        return prefs.getString("saved_panels", "[]") ?: "[]"
    }

    fun importCatalogJson(rawJson: String) {
        val arr = JSONArray(rawJson)
        prefs.edit().putString("saved_panels", arr.toString()).apply()
    }

    fun isGameAvailable(panel: UsbGamePanel): Boolean {
        return runCatching {
            val doc = DocumentFile.fromSingleUri(context, Uri.parse(panel.documentUri))
            doc != null && doc.exists() && doc.canRead()
        }.getOrDefault(false)
    }
}

/** Receiver para atualizar a TV automaticamente ao plugar ou remover o pendrive USB. */
class UsbMountReceiver(private val onUsbStateChanged: (mounted: Boolean, path: String) -> Unit) : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val action = intent?.action ?: return
        val path = intent.data?.path ?: ""
        when (action) {
            Intent.ACTION_MEDIA_MOUNTED -> onUsbStateChanged(true, path)
            Intent.ACTION_MEDIA_REMOVED, Intent.ACTION_MEDIA_EJECT, Intent.ACTION_MEDIA_UNMOUNTED -> onUsbStateChanged(false, path)
        }
    }
}
