package com.philco.ps5livedb.tv

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * Ponte de Controle PS4/PS5 Bluetooth HID -> Pacote Binario 16-Byte V8 Pro (0xA5 + CRC-8 0x07) via UDP porta 5000.
 */
class GamepadBridgeV8Pro(private val hostIp: String, private val port: Int = 5000) {
    private var seq: Int = 0
    private val socket = DatagramSocket()

    private fun crc8(bytes: ByteArray, len: Int): Byte {
        var crc = 0
        for (i in 0 until len) {
            crc = crc xor (bytes[i].toInt() and 0xFF)
            repeat(8) {
                crc = if ((crc and 0x80) != 0) ((crc shl 1) xor 0x07) and 0xFF else (crc shl 1) and 0xFF
            }
        }
        return crc.toByte()
    }

    fun sendState(mask: Int, lx: Short, ly: Short, rx: Short, ry: Short, l2: Int, r2: Int) {
        val buf = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0xA5.toByte())
        buf.putShort((seq++ and 0xFFFF).toShort())
        buf.putShort((mask and 0xFFFF).toShort())
        buf.putShort(lx); buf.putShort(ly)
        buf.putShort(rx); buf.putShort(ry)
        buf.put((l2 and 0xFF).toByte())
        buf.put((r2 and 0xFF).toByte())
        val raw = buf.array()
        raw[15] = crc8(raw, 15)
        thread(isDaemon = true) {
            try {
                val packet = DatagramPacket(raw, raw.size, InetAddress.getByName(hostIp), port)
                socket.send(packet)
            } catch (_: Exception) {}
        }
    }

    fun close() {
        try { socket.close() } catch (_: Exception) {}
    }
}
