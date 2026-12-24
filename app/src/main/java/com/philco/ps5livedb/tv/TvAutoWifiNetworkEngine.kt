package com.philco.ps5livedb.tv

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

data class TvWifiLinkInfo(
    val connected: Boolean,
    val hasInternet: Boolean,
    val transport: String,
    val ipAddress: String,
    val broadcastAddress: String
)

object TvAutoWifiNetworkEngine {

    fun getStatus(context: Context): TvWifiLinkInfo {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val active = cm?.activeNetwork
        val caps = if (active != null) cm.getNetworkCapabilities(active) else null
        val lp: LinkProperties? = if (active != null) cm.getLinkProperties(active) else null

        val isWifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val isEth = caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        val hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val transport = when {
            isEth -> "Ethernet TV"
            isWifi -> "Wi-Fi TV"
            caps != null -> "Rede TV"
            else -> "Offline"
        }

        val ip = extractIpv4(lp, context)
        val bcast = computeBroadcast(ip)
        return TvWifiLinkInfo(isWifi || isEth || ip != "127.0.0.1", hasInternet, transport, ip, bcast)
    }

    fun registerAutoWatcher(context: Context, onChanged: (TvWifiLinkInfo) -> Unit): ConnectivityManager.NetworkCallback? {
        val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = onChanged(getStatus(context))
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = onChanged(getStatus(context))
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = onChanged(getStatus(context))
            override fun onLost(network: Network) = onChanged(getStatus(context))
        }
        try { cm.registerDefaultNetworkCallback(cb) } catch (_: Exception) { return null }
        return cb
    }

    @Suppress("DEPRECATION")
    private fun extractIpv4(lp: LinkProperties?, context: Context): String {
        lp?.linkAddresses?.forEach { la ->
            val addr = la.address
            if (addr is Inet4Address && !addr.isLoopbackAddress) addr.hostAddress?.let { return it }
        }
        try {
            val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wm?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                return String.format("%d.%d.%d.%d", ipInt and 0xff, ipInt shr 8 and 0xff, ipInt shr 16 and 0xff, ipInt shr 24 and 0xff)
            }
        } catch (_: Exception) {}
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) addr.hostAddress?.let { return it }
                }
            }
        } catch (_: Exception) {}
        return "127.0.0.1"
    }

    private fun computeBroadcast(ip: String): String {
        val parts = ip.split(".")
        return if (parts.size == 4 && ip != "127.0.0.1") "${parts[0]}.${parts[1]}.${parts[2]}.255" else "255.255.255.255"
    }

    fun getBroadcastTargets(context: Context): List<InetAddress> {
        val st = getStatus(context)
        return linkedSetOf("255.255.255.255", st.broadcastAddress)
            .mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
    }
}
