package com.philco.ps5livedb.phone

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object SyncClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    fun pushToPc(
        games: List<GameEntry>,
        config: JSONObject,
        pcIp: String,
        callback: (Boolean, String) -> Unit
    ) {
        val payload = JSONObject().apply {
            put("games", LibraryScanner.toJsonArray(games))
            put("config", config)
        }.toString()

        val req = Request.Builder()
            .url("http://$pcIp:8765/sync")
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = callback(false, e.message ?: "Falha de rede")
            override fun onResponse(call: Call, response: Response) {
                val txt = response.body?.string().orEmpty()
                callback(response.isSuccessful, if (response.isSuccessful) "Sincronizado: $txt" else "HTTP ${response.code}")
            }
        })
    }
}
