package com.philco.ps5livedb.tv

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object TvLightPanelCache {
    private const val FILE_NAME = "tv_light_panel.json"
    private fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    @Synchronized
    fun saveMetadataFromLibraryJson(context: Context, libraryJson: String): Int {
        return try {
            val root = JSONObject(libraryJson)
            val games = root.optJSONArray("games") ?: JSONArray()
            val slim = JSONArray()
            for (i in 0 until games.length()) {
                val g = games.getJSONObject(i)
                slim.put(
                    JSONObject()
                        .put("id", g.optString("id"))
                        .put("name", g.optString("name"))
                        .put("system", g.optString("system", g.optString("platform", "PS5")))
                        .put("sizeMb", g.optLong("sizeMb", 0L))
                        .put("coverUrl", g.optString("coverUrl"))
                        .put("streamUrl", g.optString("streamUrl", g.optString("pcPath")))
                        .put("saveUrl", g.optString("saveUrl"))
                        .put("mode", "remote_host")
                )
            }
            val payload = JSONObject()
                .put("version", root.optInt("version", 1))
                .put("count", slim.length())
                .put("games", slim)
                .toString()
            file(context).writeText(payload, Charsets.UTF_8)
            slim.length()
        } catch (_: Exception) { 0 }
    }

    @Synchronized
    fun loadJson(context: Context): String {
        val f = file(context)
        return if (f.exists()) f.readText(Charsets.UTF_8) else "{\"version\":0,\"count\":0,\"games\":[]}"
    }
}
