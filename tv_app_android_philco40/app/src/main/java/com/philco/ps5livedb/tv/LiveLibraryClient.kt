package com.philco.ps5livedb.tv

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class TvGameItem(val name: String, val system: String, val pcPath: String, val sizeMb: Long)

object LiveLibraryClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun fetchLibrary(baseUrl: String, onResult: (Int, List<TvGameItem>, JSONObject?) -> Unit) {
        val req = Request.Builder().url("$baseUrl/api/library").get().build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = onResult(-1, emptyList(), null)
            override fun onResponse(call: Call, response: Response) {
                val txt = response.body?.string().orEmpty()
                try {
                    val obj = JSONObject(txt)
                    val ver = obj.optInt("version", 0)
                    val arr = obj.optJSONArray("games") ?: JSONArray()
                    val list = mutableListOf<TvGameItem>()
                    for (i in 0 until arr.length()) {
                        val g = arr.getJSONObject(i)
                        list.add(TvGameItem(g.optString("name"), g.optString("system"), g.optString("pcPath", g.optString("path")), g.optLong("sizeMb", 0)))
                    }
                    onResult(ver, list, obj.optJSONObject("config"))
                } catch (_: Exception) {
                    onResult(-1, emptyList(), null)
                }
            }
        })
    }

    fun launchOnPc(pcIp: String, game: TvGameItem, onDone: (Boolean, String) -> Unit) {
        val payload = JSONObject().apply {
            put("name", game.name)
            put("system", game.system)
            put("pcPath", game.pcPath)
        }.toString().toRequestBody("application/json".toMediaType())

        val req = Request.Builder().url("http://$pcIp:8765/api/launch").post(payload).build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = onDone(false, e.message ?: "Erro de rede")
            override fun onResponse(call: Call, response: Response) = onDone(response.isSuccessful, response.body?.string().orEmpty())
        })
    }

    fun pushConfigUpdate(baseUrl: String, config: JSONObject, onDone: (Boolean) -> Unit) {
        val body = config.toString().toRequestBody("application/json".toMediaType())
        val req = Request.Builder().url("$baseUrl/api/config").post(body).build()
        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = onDone(false)
            override fun onResponse(call: Call, response: Response) = onDone(response.isSuccessful)
        })
    }
}
