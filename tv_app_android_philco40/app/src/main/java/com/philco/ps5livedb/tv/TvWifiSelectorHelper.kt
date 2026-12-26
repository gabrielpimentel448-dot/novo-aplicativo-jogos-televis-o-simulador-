package com.philco.ps5livedb.tv

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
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

object TvWifiSelectorHelper {

    fun showWifiDialog(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
            activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 9042)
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

        if (nets.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle("Wi-Fi — Philco 40\" TV")
                .setMessage("Nenhuma rede listada ainda. Abra as Configurações Wi-Fi da TV para conectar na mesma rede do Dados Games.")
                .setPositiveButton("Configurações Wi-Fi da TV") { _, _ -> openTvWifiSettings(activity) }
                .setNeutralButton("Atualizar") { _, _ -> showWifiDialog(activity) }
                .setNegativeButton("Fechar", null)
                .show()
            return
        }

        val labels = nets.map { sr ->
            val pct = WifiManager.calculateSignalLevel(sr.level, 100)
            val lock = if (sr.capabilities.contains("WPA") || sr.capabilities.contains("WEP")) "🔒" else "🔓"
            "📶 ${sr.SSID} ($pct%) $lock"
        }.toTypedArray()

        AlertDialog.Builder(activity)
            .setTitle("Conectar TV no Wi-Fi")
            .setItems(labels) { _, i ->
                val chosen = nets[i]
                val sec = chosen.capabilities.contains("WPA") || chosen.capabilities.contains("WEP")
                promptPass(activity, wm, chosen.SSID, sec)
            }
            .setPositiveButton("Configurações Wi-Fi da TV") { _, _ -> openTvWifiSettings(activity) }
            .setNeutralButton("Atualizar") { _, _ -> showWifiDialog(activity) }
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun promptPass(activity: Activity, wm: WifiManager, ssid: String, secured: Boolean) {
        if (!secured) {
            connect(activity, wm, ssid, "")
            return
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val input = EditText(activity).apply {
            hint = "Digite a senha do Wi-Fi"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(input)

        AlertDialog.Builder(activity)
            .setTitle("Senha de $ssid")
            .setView(box)
            .setPositiveButton("Conectar") { _, _ -> connect(activity, wm, ssid, input.text.toString()) }
            .setNeutralButton("Wi-Fi da TV") { _, _ -> openTvWifiSettings(activity) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun connect(activity: Activity, wm: WifiManager, ssid: String, pass: String) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val b = WifiNetworkSuggestion.Builder().setSsid(ssid)
                if (pass.isNotEmpty()) b.setWpa2Passphrase(pass)
                wm.addNetworkSuggestions(listOf(b.build()))
                Toast.makeText(activity, "Rede '$ssid' salva! Confirme no Wi-Fi da TV se precisar.", Toast.LENGTH_LONG).show()
                openTvWifiSettings(activity)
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
                    Toast.makeText(activity, "Conectando TV em $ssid...", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (_: Exception) {
            openTvWifiSettings(activity)
        }
    }

    fun openTvWifiSettings(activity: Activity) {
        activity.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
    }
}
