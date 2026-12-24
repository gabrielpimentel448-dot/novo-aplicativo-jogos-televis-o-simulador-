package com.philco.ps5livedb.phone

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class GameEntry(
    val name: String,
    val system: String,
    val path: String,
    val pcPath: String,
    val sizeMb: Long,
    val cover: String = ""
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("name", name)
        put("system", system)
        put("path", path)
        put("pcPath", pcPath)
        put("sizeMb", sizeMb)
        put("cover", cover)
    }
}

object LibraryScanner {
    private val exts = mapOf(
        "ps1" to setOf("bin", "cue", "chd", "iso"),
        "ps2" to setOf("iso", "bin", "img", "chd"),
        "ps3" to setOf("iso", "pkg", "elf"),
        "ps4" to setOf("elf", "pkg"),
        "ps5" to setOf("elf", "zar", "eboot")
    )

    fun scan(baseDir: File, pcGamesRoot: String = """D:\Games"""): List<GameEntry> {
        val result = mutableListOf<GameEntry>()
        exts.forEach { (system, extSet) ->
            val dir = File(baseDir, system)
            if (!dir.exists() || !dir.isDirectory) return@forEach
            dir.listFiles()?.filter { it.isFile && it.extension.lowercase() in extSet }?.forEach { f ->
                val pcMapped = "$pcGamesRoot\\$system\\${f.name}"
                val coverCandidate = File(baseDir, "artwork/${f.nameWithoutExtension}.png")
                result.add(
                    GameEntry(
                        name = f.nameWithoutExtension,
                        system = system,
                        path = f.absolutePath,
                        pcPath = pcMapped,
                        sizeMb = (f.length() / (1024 * 1024)).coerceAtLeast(1L),
                        cover = if (coverCandidate.exists()) coverCandidate.absolutePath else ""
                    )
                )
            }
        }
        return result.sortedWith(compareBy({ it.system }, { it.name }))
    }

    fun toJsonArray(games: List<GameEntry>): JSONArray = JSONArray().apply {
        games.forEach { put(it.toJson()) }
    }
}
