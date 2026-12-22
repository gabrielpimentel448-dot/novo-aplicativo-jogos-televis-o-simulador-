package com.philco.ps5livedb.phone

import android.net.Uri
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class PairTarget(
    val hostPort: String,
    val tvNumber: String,
    val code: String
)

class TvPairingClient(
    private val deviceName: String = "Controle Remoto Virtual (Celular)",
    private val onStatus: (connected: Boolean, paired: Boolean, message: String) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private var ws: WebSocket? = null
    @Volatile var isPaired: Boolean = false
        private set

    private var currentTv: String = "TV-40"
    private var currentCode: String = ""

    /** Lê o link copiado da TV: ps5pair://192.168.1.100:5000?tv=TV-40&code=482-915&proto=16B&crc=XX */
    fun parsePairUri(rawUri: String): PairTarget? {
        val uri = Uri.parse(rawUri.trim())
        if (uri.scheme != "ps5pair") return null
        val host = uri.host ?: return null
        val port = if (uri.port != -1) uri.port else 5000
        val tv = uri.getQueryParameter("tv") ?: "TV-40"
        val code = uri.getQueryParameter("code") ?: return null
        return PairTarget("$host:$port", tv, code)
    }

    /** Conecta no mesmo Wi-Fi e envia o código de 6 dígitos para parear */
    fun pairWithTv(serverIpPort: String, tvNumber: String, rawCode: String) {
        val cleanCode = rawCode.filter { it.isDigit() }
        if (cleanCode.length != 6) {
            onStatus(false, false, "Digite os 6 dígitos do código exibido na TV.")
            return
        }
        val formattedCode = "${cleanCode.substring(0, 3)}-${cleanCode.substring(3, 6)}"
        currentTv = tvNumber.ifBlank { "TV-40" }
        currentCode = formattedCode
        isPaired = false

        val cleanAddr = serverIpPort.trim()
        val wsUrl = when {
            cleanAddr.startsWith("ws://") || cleanAddr.startsWith("wss://") -> cleanAddr
            else -> "ws://$cleanAddr/ws/pair"
        }

        ws?.close(1000, "Novo pareamento")
        val request = Request.Builder().url(wsUrl).build()

        ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val payload = JSONObject().apply {
                    put("type", "pair_request")
                    put("tv", currentTv)
                    put("code", cleanCode)
                    put("device", deviceName)
                    put("crc", computePairCrc8("$currentTv|$formattedCode|$cleanAddr"))
                }
                webSocket.send(payload.toString())
                onStatus(true, false, "Conectado! Validando código $formattedCode na $currentTv...")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val json = JSONObject(text)
                    if (json.optString("type") == "pair_ack") {
                        val ok = json.optBoolean("ok", false)
                        if (ok) {
                            isPaired = true
                            onStatus(true, true, "Pareado com sucesso na $currentTv!")
                        } else {
                            isPaired = false
                            val err = json.optString("error", "Código inválido ou expirado.")
                            onStatus(true, false, err)
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                isPaired = false
                onStatus(false, false, "Falha no Wi-Fi: ${t.message ?: "verifique IP/porta"}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isPaired = false
                onStatus(false, false, "Conexão encerrada com a TV.")
            }
        })
    }

    /** Envia botão do controle virtual (up, down, left, right, action, dash, attack, back, pause) */
    fun sendButton(btn: String, pressed: Boolean) {
        if (!isPaired) return
        val payload = JSONObject().apply {
            put("type", "input")
            put("tv", currentTv)
            put("code", currentCode.filter { it.isDigit() })
            put("btn", btn)
            put("pressed", pressed)
        }
        ws?.send(payload.toString())
    }

    /** Envia analógicos e gatilhos (-1.0..1.0 e 0.0..1.0) */
    fun sendAxes(ax: Float, ay: Float, l2: Float = 0f, r2: Float = 0f) {
        if (!isPaired) return
        val payload = JSONObject().apply {
            put("type", "input")
            put("tv", currentTv)
            put("code", currentCode.filter { it.isDigit() })
            put("ax", ax.coerceIn(-1f, 1f))
            put("ay", ay.coerceIn(-1f, 1f))
            put("l2", l2.coerceIn(0f, 1f))
            put("r2", r2.coerceIn(0f, 1f))
        }
        ws?.send(payload.toString())
    }

    fun disconnect() {
        isPaired = false
        ws?.close(1000, "Desconectado pelo usuário")
        ws = null
    }

    /** Mesma assinatura CRC-8 (polinômio 0x07) usada pela TV */
    private fun computePairCrc8(data: String): String {
        var crc = 0
        for (b in data.toByteArray(Charsets.UTF_8)) {
            crc = crc xor (b.toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc.toString(16).padStart(2, '0').uppercase()
    }
}
