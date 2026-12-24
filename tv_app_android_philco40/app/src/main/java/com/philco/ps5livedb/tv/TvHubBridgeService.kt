package com.philco.ps5livedb.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class TvHubBridgeService : Service() {

    companion object {
        const val TV_NUMBER = "TV-40"
        const val WS_PAIR_AND_UDP_PORT = 5000
        const val DISCOVERY_UDP_PORT = 5001
        const val TCP_FALLBACK_PORT = 5002
        const val DADOS_GAMES_DISCOVERY_PORT = 8767

        const val ACTION_PAIR_STATUS = "com.philco.ps5livedb.tv.ACTION_PAIR_STATUS"
        const val ACTION_GAMEPAD_INPUT = "com.philco.ps5livedb.tv.ACTION_GAMEPAD_INPUT"
        const val ACTION_DADOS_GAMES_FOUND = "com.philco.ps5livedb.tv.ACTION_DADOS_GAMES_FOUND"

        private const val CHANNEL_ID = "philco_tv_hub_channel"
        private const val NOTIF_ID = 5000
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        @Volatile
        var currentPairCode: String = generateCode()
            private set

        fun generateCode(): String {
            val n = Random.nextInt(100_000, 999_999)
            return "%03d-%03d".format(n / 1000, n % 1000)
        }

        fun computePairCrc8(tvNumber: String, cleanCode: String): String {
            val data = "$tvNumber:$cleanCode".toByteArray(Charsets.UTF_8)
            var crc = 0x00
            for (b in data) {
                crc = crc xor (b.toInt() and 0xFF)
                repeat(8) {
                    crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
                }
            }
            return "%02X".format(crc)
        }

        fun start(context: Context) {
            val intent = Intent(context, TvHubBridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private val running = AtomicBoolean(false)
    private val executor = Executors.newCachedThreadPool()
    private var discSocket: DatagramSocket? = null
    private var udpGamepadSocket: DatagramSocket? = null
    private var wsPairServer: ServerSocket? = null
    private var tcpGamepadServer: ServerSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification())
        if (running.compareAndSet(false, true)) {
            currentPairCode = generateCode()
            acquireMulticastLock()
            executor.execute { runGamepadDiscoveryResponder() }
            executor.execute { runWsPairServer() }
            executor.execute { runUdpGamepadReceiver() }
            executor.execute { runTcpGamepadReceiver() }
            executor.execute { runTvBeaconLoop() }
            executor.execute { runDadosGamesAutoListener() }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        try { discSocket?.close() } catch (_: Exception) {}
        try { udpGamepadSocket?.close() } catch (_: Exception) {}
        try { wsPairServer?.close() } catch (_: Exception) {}
        try { tcpGamepadServer?.close() } catch (_: Exception) {}
        try { if (multicastLock?.isHeld == true) multicastLock?.release() } catch (_: Exception) {}
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun acquireMulticastLock() {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("philco_tv_hub_lock")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {}
    }

    private fun runGamepadDiscoveryResponder() {
        try {
            val sock = DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(DISCOVERY_UDP_PORT))
            }
            discSocket = sock
            val buf = ByteArray(512)
            while (running.get()) {
                val packet = DatagramPacket(buf, buf.size)
                sock.receive(packet)
                val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                if (msg.contains("DISCOVER_GAMEPAD_V8")) {
                    val ip = getLocalWifiIp()
                    val reply = "PHILCO_TV_V8_PRO_OK|$ip|$WS_PAIR_AND_UDP_PORT|$TV_NUMBER|$currentPairCode".toByteArray(Charsets.UTF_8)
                    sock.send(DatagramPacket(reply, reply.size, packet.address, packet.port))
                }
            }
        } catch (_: Exception) {}
    }

    private fun runWsPairServer() {
        try {
            val server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(WS_PAIR_AND_UDP_PORT))
            }
            wsPairServer = server
            while (running.get()) {
                val client = server.accept()
                executor.execute { handlePairClient(client) }
            }
        } catch (_: Exception) {}
    }

    private fun handlePairClient(socket: Socket) {
        try {
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val headerBytes = readHttpHeaders(input) ?: return
            val lines = headerBytes.toString(Charsets.UTF_8).split("\r\n")
            val headers = HashMap<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
            }
            val wsKey = headers["sec-websocket-key"] ?: return
            val accept = Base64.encodeToString(
                MessageDigest.getInstance("SHA-1").digest((wsKey + WS_GUID).toByteArray(Charsets.UTF_8)),
                Base64.NO_WRAP
            )
            val handshake = "HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n"
            output.write(handshake.toByteArray(Charsets.UTF_8))
            output.flush()

            while (running.get() && !socket.isClosed) {
                val frame = readWsFrame(input) ?: break
                if (frame.first == 0x8) break
                if (frame.first == 0x9) { sendWsFrame(output, 0xA, frame.second); continue }
                if (frame.first == 0x1) {
                    val json = JSONObject(frame.second.toString(Charsets.UTF_8))
                    val type = json.optString("type")
                    if (type == "pair_request") {
                        val tvNum = json.optString("tvNumber", TV_NUMBER)
                        val cleanCode = json.optString("code").filter { it.isDigit() }
                        val expectedCode = currentPairCode.filter { it.isDigit() }
                        val crc = json.optString("crc").uppercase()
                        val expectedCrc = computePairCrc8(tvNum, cleanCode)
                        val valid = (tvNum == TV_NUMBER && cleanCode == expectedCode && (crc.isEmpty() || crc == expectedCrc))
                        val ack = JSONObject()
                            .put("type", "pair_ack")
                            .put("paired", valid)
                            .put("tvNumber", TV_NUMBER)
                            .put("udpPort", WS_PAIR_AND_UDP_PORT)
                            .put("tcpPort", TCP_FALLBACK_PORT)
                            .put("message", if (valid) "Pareado com Philco 40 PS5 GameHub TV" else "Codigo invalido ou expirado.")
                            .toString()
                        sendWsFrame(output, 0x1, ack.toByteArray(Charsets.UTF_8))
                        if (valid) {
                            sendBroadcast(Intent(ACTION_PAIR_STATUS).apply {
                                setPackage(packageName)
                                putExtra("paired", true)
                                putExtra("controllerIp", socket.inetAddress.hostAddress)
                            })
                        }
                    } else if (type == "GAMEPAD_STATE" || json.has("btn") || json.has("btns")) {
                        dispatchGamepadPayload(json.toString())
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun runUdpGamepadReceiver() {
        try {
            val sock = DatagramSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(WS_PAIR_AND_UDP_PORT))
            }
            udpGamepadSocket = sock
            val buf = ByteArray(1024)
            while (running.get()) {
                val packet = DatagramPacket(buf, buf.size)
                sock.receive(packet)
                dispatchGamepadPayload(String(packet.data, 0, packet.length, Charsets.UTF_8))
            }
        } catch (_: Exception) {}
    }

    private fun runTcpGamepadReceiver() {
        try {
            val server = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(TCP_FALLBACK_PORT))
            }
            tcpGamepadServer = server
            while (running.get()) {
                val client = server.accept()
                executor.execute {
                    try {
                        val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                        while (running.get()) {
                            val line = reader.readLine() ?: break
                            dispatchGamepadPayload(line)
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { client.close() } catch (_: Exception) {}
                    }
                }
            }
        } catch (_: Exception) {}
    }

    fun discoverDadosGamesServer() {
        try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 2500
                val payload = "DISCOVER_DADOS_GAMES_V1".toByteArray(Charsets.UTF_8)
                sock.send(DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), DADOS_GAMES_DISCOVERY_PORT))
                val buf = ByteArray(256)
                val resp = DatagramPacket(buf, buf.size)
                sock.receive(resp)
                val text = String(resp.data, 0, resp.length, Charsets.UTF_8).trim()
                if (text.startsWith("DADOS_GAMES_V1_OK|")) {
                    val parts = text.split("|")
                    if (parts.size >= 3) {
                        sendBroadcast(Intent(ACTION_DADOS_GAMES_FOUND).apply {
                            setPackage(packageName)
                            putExtra("baseUrl", "http://${parts[1]}:${parts[2]}")
                        })
                    }
                }
            }
        } catch (_: Exception) {}
    }

    private fun dispatchGamepadPayload(payload: String) {
        sendBroadcast(Intent(ACTION_GAMEPAD_INPUT).apply {
            setPackage(packageName)
            putExtra("payload", payload)
        })
    }

    @Suppress("DEPRECATION")
    private fun getLocalWifiIp(): String {
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                return String.format("%d.%d.%d.%d", ipInt and 0xff, ipInt shr 8 and 0xff, ipInt shr 16 and 0xff, ipInt shr 24 and 0xff)
            }
        } catch (_: Exception) {}
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) return addr.hostAddress ?: return@use
                }
            }
        } catch (_: Exception) {}
        return "127.0.0.1"
    }

    private fun readHttpHeaders(input: BufferedInputStream): ByteArray? {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = input.read(); if (b == -1) return null
            out.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                else -> 0
            }
            if (matched == 4) return out.toByteArray()
            if (out.size() > 16_384) return null
        }
    }

    private fun readWsFrame(input: BufferedInputStream): Pair<Int, ByteArray>? {
        val b1 = input.read(); if (b1 == -1) return null
        val b2 = input.read(); if (b2 == -1) return null
        val opcode = b1 and 0x0F
        val masked = (b2 and 0x80) != 0
        var len = (b2 and 0x7F).toLong()
        if (len == 126L) {
            val hi = input.read(); val lo = input.read()
            if (hi == -1 || lo == -1) return null
            len = ((hi shl 8) or lo).toLong()
        } else if (len == 127L) {
            len = 0
            for (i in 0 until 8) {
                val c = input.read(); if (c == -1) return null
                len = (len shl 8) or c.toLong()
            }
        }
        if (len > 1024 * 1024) return null
        val mask = if (masked) ByteArray(4).also { readExact(input, it) } else ByteArray(0)
        val payload = ByteArray(len.toInt()).also { readExact(input, it) }
        if (masked) {
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        return opcode to payload
    }

    private fun readExact(input: BufferedInputStream, buf: ByteArray) {
        var read = 0
        while (read < buf.size) {
            val n = input.read(buf, read, buf.size - read)
            if (n <= 0) break
            read += n
        }
    }

    private fun sendWsFrame(output: OutputStream, opcode: Int, payload: ByteArray) {
        synchronized(output) {
            output.write(0x80 or (opcode and 0x0F))
            if (payload.size < 126) output.write(payload.size)
            else {
                output.write(126)
                output.write((payload.size shr 8) and 0xFF)
                output.write(payload.size and 0xFF)
            }
            output.write(payload)
            output.flush()
        }
    }

    private fun buildNotification(): Notification {
        val ip = getLocalWifiIp()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Philco PS5 GameHub TV Bridge", NotificationManager.IMPORTANCE_LOW))
            return Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("Philco TV Hub ($TV_NUMBER) • Codigo: $currentPairCode")
                .setContentText("Wi-Fi $ip • WS/UDP $WS_PAIR_AND_UDP_PORT • TCP $TCP_FALLBACK_PORT")
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .build()
        }
        @Suppress("DEPRECATION")
        return Notification.Builder(this)
            .setContentTitle("Philco TV Hub ($TV_NUMBER) • Codigo: $currentPairCode")
            .setContentText("Wi-Fi $ip")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .build()
    }

    private fun runTvBeaconLoop() {
        while (running.get()) {
            try {
                val st = TvAutoWifiNetworkEngine.getStatus(this)
                if (st.connected && st.ipAddress != "127.0.0.1") {
                    val reply = "PHILCO_TV_V8_PRO_OK|${st.ipAddress}|$WS_PAIR_AND_UDP_PORT|$TV_NUMBER|$currentPairCode".toByteArray(Charsets.UTF_8)
                    DatagramSocket().use { sock ->
                        sock.broadcast = true
                        for (t in TvAutoWifiNetworkEngine.getBroadcastTargets(this)) {
                            sock.send(DatagramPacket(reply, reply.size, t, DISCOVERY_UDP_PORT))
                        }
                    }
                }
            } catch (_: Exception) {}
            try { Thread.sleep(3000) } catch (_: InterruptedException) { break }
        }
    }

    private fun runDadosGamesAutoListener() {
        while (running.get()) {
            try {
                discoverDadosGamesServer()
                DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 3000
                    bind(InetSocketAddress(DADOS_GAMES_DISCOVERY_PORT))
                }.use { sock ->
                    val buf = ByteArray(256)
                    val packet = DatagramPacket(buf, buf.size)
                    sock.receive(packet)
                    val text = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (text.startsWith("DADOS_GAMES_V1_OK|")) {
                        val parts = text.split("|")
                        if (parts.size >= 3) {
                            sendBroadcast(Intent(ACTION_DADOS_GAMES_FOUND).apply {
                                setPackage(packageName)
                                putExtra("baseUrl", "http://${parts[1]}:${parts[2]}")
                            })
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

}
