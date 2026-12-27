package com.philco.ps5livedb.tv

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import java.net.Inet4Address
import java.net.NetworkInterface

object WifiBluetoothHelper {

    private const val REQ_LOC = 9140
    private const val REQ_BT = 9141

    fun getLocalIpv4(): String {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        return addr.hostAddress ?: "0.0.0.0"
                    }
                }
            }
            "Sem IP"
        } catch (_: Exception) {
            "Sem IP"
        }
    }

    @SuppressLint("MissingPermission")
    fun getWifiSummary(context: Context): String {
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val ip = getLocalIpv4()
        return try {
            @Suppress("DEPRECATION")
            val info = wm.connectionInfo
            val ssid = info?.ssid?.replace("\"", "")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" } ?: "Rede ativa"
            val rssi = info?.rssi ?: -100
            val pct = WifiManager.calculateSignalLevel(rssi, 100)
            val link = info?.linkSpeed ?: 0
            val band = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val f = info?.frequency ?: 0
                when {
                    f >= 4900 -> "5 GHz"
                    f >= 2400 -> "2.4 GHz"
                    else -> "?"
                }
            } else "?"
            "SSID: $ssid  |  IP: $ip\nSinal: $pct% ($rssi dBm)  |  $link Mbps  |  $band"
        } catch (_: Exception) {
            "IP local: $ip"
        }
    }

    fun showWifiDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                REQ_LOC
            )
            Toast.makeText(activity, "Permita a Localização para listar nomes Wi-Fi.", Toast.LENGTH_LONG).show()
        }

        val wm = activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        try { @Suppress("DEPRECATION") wm.startScan() } catch (_: Exception) {}

        val nets = try {
            wm.scanResults
                ?.filter { !it.SSID.isNullOrBlank() }
                ?.groupBy { it.SSID }
                ?.mapValues { e -> e.value.maxByOrNull { it.level }!! }
                ?.values
                ?.sortedByDescending { it.level }
                ?: emptyList()
        } catch (_: SecurityException) {
            emptyList()
        }

        val summary = getWifiSummary(activity)
        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        items.add("ℹ️ $summary")
        actions.add { showWifiDialog(activity) }

        items.add("⚙️ Abrir Painel Wi-Fi do Android")
        actions.add { openWifiSettings(activity) }

        for (sr in nets.take(15)) {
            val pct = WifiManager.calculateSignalLevel(sr.level, 100)
            val lock = if (sr.capabilities.contains("WPA") || sr.capabilities.contains("WEP")) "🔒" else "🔓"
            val band = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                if (sr.frequency >= 4900) "5G" else "2.4G"
            } else ""
            items.add("📶 ${sr.SSID} ($pct% · $band) $lock")
            actions.add {
                val sec = sr.capabilities.contains("WPA") || sr.capabilities.contains("WEP")
                promptPassword(activity, wm, sr.SSID, sec)
            }
        }

        if (nets.isEmpty()) {
            items.add("🔄 Atualizar lista de redes")
            actions.add { showWifiDialog(activity) }
        }

        val ipToCopy = currentIpv4(activity)
        if (ipToCopy.isNotBlank() && ipToCopy != "Sem IP") {
            items.add("📋 Copiar IPv4: $ipToCopy")
            actions.add {
                try {
                    val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("IPv4", ipToCopy))
                    Toast.makeText(activity, "IP copiado: $ipToCopy", Toast.LENGTH_SHORT).show()
                } catch (_: Exception) {}
            }
        }
        AlertDialog.Builder(activity)
            .setTitle("📶 Wi-Fi Pro — Philco 40 TV")
            .setItems(items.toTypedArray()) { _, i -> actions[i].invoke() }
            .setNeutralButton("Atualizar") { _, _ -> showWifiDialog(activity) }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun promptPassword(activity: Activity, wm: WifiManager, ssid: String, secured: Boolean) {
        if (!secured) { connectWifi(activity, wm, ssid, ""); return }
        val box = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 24, 48, 8) }
        val input = EditText(activity).apply {
            hint = "Digite a senha de $ssid"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(input)
        AlertDialog.Builder(activity)
            .setTitle("Conectar em $ssid")
            .setView(box)
            .setPositiveButton("Conectar") { _, _ -> connectWifi(activity, wm, ssid, input.text.toString()) }
            .setNeutralButton("Painel Wi-Fi") { _, _ -> openWifiSettings(activity) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun connectWifi(activity: Activity, wm: WifiManager, ssid: String, pass: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val b = WifiNetworkSuggestion.Builder().setSsid(ssid)
                if (pass.isNotEmpty()) b.setWpa2Passphrase(pass)
                wm.addNetworkSuggestions(listOf(b.build()))
                Toast.makeText(activity, "Rede '$ssid' enviada! Confirme no Painel Wi-Fi se necessário.", Toast.LENGTH_LONG).show()
                openWifiSettings(activity)
            } else {
                @Suppress("DEPRECATION")
                val cfg = WifiConfiguration().apply {
                    SSID = "\"$ssid\""
                    if (pass.isNotEmpty()) preSharedKey = "\"$pass\""
                    else allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                }
                @Suppress("DEPRECATION")
                val id = wm.addNetwork(cfg)
                @Suppress("DEPRECATION")
                if (id != -1) {
                    wm.disconnect(); wm.enableNetwork(id, true); wm.reconnect()
                    Toast.makeText(activity, "Conectando em $ssid...", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (_: Exception) {
            openWifiSettings(activity)
        }
    }

    fun openWifiSettings(activity: Activity) {
        try {
            val intent = if (true || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                Intent(Settings.ACTION_WIFI_SETTINGS)
            } else {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            }
            activity.startActivity(intent)
        } catch (_: Exception) {
            activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        }
    }

    @SuppressLint("MissingPermission")
    fun showBluetoothDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val okConnect = activity.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
            val okScan = activity.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
            if (!okConnect || !okScan) {
                activity.requestPermissions(
                    arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN),
                    REQ_BT
                )
                Toast.makeText(activity, "Permita Bluetooth para ver controles pareados.", Toast.LENGTH_LONG).show()
            }
        }

        val bm = activity.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = bm?.adapter ?: try {
            @Suppress("DEPRECATION") BluetoothAdapter.getDefaultAdapter()
        } catch (_: Exception) { null }

        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        if (adapter == null) {
            items.add("❌ Bluetooth não disponível neste aparelho.")
            actions.add {}
        } else {
            val statusTxt = if (adapter.isEnabled) "🟢 Bluetooth LIGADO" else "🔴 Bluetooth DESLIGADO"
            items.add("$statusTxt (Abrir Configurações)")
            actions.add { openBluetoothSettings(activity) }

            items.add("🔍 Procurar / Parear Controle ou Fone")
            actions.add {
                try { adapter.startDiscovery() } catch (_: Exception) {}
                openBluetoothSettings(activity)
            }

            val bonded = try { adapter.bondedDevices ?: emptySet() } catch (_: SecurityException) { emptySet() }
            if (bonded.isEmpty()) {
                items.add("ℹ️ Nenhum dispositivo pareado ainda.")
                actions.add { openBluetoothSettings(activity) }
            } else {
                for (dev in bonded) {
                    val icon = when (dev.bluetoothClass?.majorDeviceClass) {
                        BluetoothClass.Device.Major.PERIPHERAL -> "🎮"
                        BluetoothClass.Device.Major.AUDIO_VIDEO -> "🎧"
                        else -> "🔵"
                    }
                    val name = dev.name ?: dev.address
                    items.add("$icon $name  (${dev.address})")
                    actions.add { openBluetoothSettings(activity) }
                }
            }
        }

        AlertDialog.Builder(activity)
            .setTitle("🔵 Bluetooth Pro — Philco 40 TV")
            .setItems(items.toTypedArray()) { _, i -> actions[i].invoke() }
            .setNeutralButton("Atualizar") { _, _ -> showBluetoothDialog(activity) }
            .setNegativeButton("Fechar", null)
            .show()
    }

    fun openBluetoothSettings(activity: Activity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: Exception) {
            Toast.makeText(activity, "Não foi possível abrir configurações Bluetooth.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun currentIpv4(ctx: Context): String {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val lp = cm.getLinkProperties(cm.activeNetwork)
            val addr = lp?.linkAddresses?.map { it.address }?.firstOrNull { !it.isLoopbackAddress && it is java.net.Inet4Address }
            addr?.hostAddress ?: "Sem IP"
        } catch (_: Exception) { "Sem IP" }
    }
}

