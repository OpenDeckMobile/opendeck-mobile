package dev.opendeck.mobile

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import dev.opendeck.core.Neighbors
import dev.opendeck.core.WakeOnLan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.util.concurrent.TimeUnit

/**
 * Sends Wake-on-LAN magic packets on the Wi-Fi network, or through Home Assistant on the computer's network, and
 * learns the MAC addresses they need.
 */
class WakeSender(context: Context) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    sealed interface Result {
        data object Sent : Result
        data object NoWifi : Result
        data class Failed(val message: String) : Result
    }

    /** A Home Assistant server and its long-lived access token; [url] as WakeOnLan.normalizeHomeAssistantUrl gives it. */
    data class Relay(val url: String, val token: String)

    /**
     * Sends the magic packet for [mac] on the phone's Wi-Fi and, if [relay] is set, also asks Home Assistant to send
     * it. A broadcast can't cross a VPN or reach home from another Wi-Fi, so the relay is what wakes the computer
     * from away; at home both packets arrive and the second is harmless. Sent if either one went out.
     */
    suspend fun send(mac: ByteArray, relay: Relay?): Result {
        val local = broadcast(mac)
        if (relay == null) return local
        val relayError = sendViaHomeAssistant(mac, relay)
        if (relayError != null && local == Result.Sent) Log.w(TAG, "relay failed, Wi-Fi packet sent: $relayError")
        return when {
            local == Result.Sent || relayError == null -> Result.Sent
            else -> Result.Failed(relayError)
        }
    }

    /** Null once Home Assistant accepted the call; else what went wrong, for the user. */
    private suspend fun sendViaHomeAssistant(mac: ByteArray, relay: Relay): String? = withContext(Dispatchers.IO) {
        val body = """{"mac":"${WakeOnLan.formatMac(mac)}"}""" // hex and colons only: nothing to escape
        try {
            val conn = URL(relay.url + WakeOnLan.HA_SEND_PATH).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.connectTimeout = HA_TIMEOUT_MS
                conn.readTimeout = HA_TIMEOUT_MS
                conn.doOutput = true
                conn.setRequestProperty("Authorization", "Bearer ${relay.token}")
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toByteArray()) }
                val code = conn.responseCode
                Log.i(TAG, "Home Assistant relay: HTTP $code")
                when (code) {
                    in 200..299 -> null
                    401, 403 -> "Home Assistant refused the access token (HTTP $code)."
                    400, 404 -> "Home Assistant has no Wake on LAN action (HTTP $code). Add wake_on_lan: to its configuration.yaml and restart it."
                    else -> "Home Assistant couldn't send the wake-up packet (HTTP $code)."
                }
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Home Assistant relay failed", e)
            "No answer from Home Assistant at ${relay.url}. Is the VPN on?"
        }
    }

    /** Broadcasts the magic packet for [mac] a few times, to 255.255.255.255 and the Wi-Fi subnet's broadcast. */
    private suspend fun broadcast(mac: ByteArray): Result = withContext(Dispatchers.IO) {
        val network = wifiNetwork() ?: return@withContext Result.NoWifi
        val targets = buildList {
            add(InetAddress.getByName("255.255.255.255"))
            connectivity.getLinkProperties(network)?.linkAddresses
                ?.filter { it.address is Inet4Address && it.prefixLength in 1..30 }
                ?.forEach { add(InetAddress.getByAddress(WakeOnLan.broadcastAddress(it.address.address, it.prefixLength))) }
        }.distinct()
        val payload = WakeOnLan.magicPacket(mac)
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                network.bindSocket(socket) // out of the Wi-Fi interface even if mobile data is the default route
                repeat(REPEATS) { i ->
                    for (t in targets) socket.send(DatagramPacket(payload, payload.size, t, WakeOnLan.PORT))
                    if (i < REPEATS - 1) delay(REPEAT_GAP_MS)
                }
            }
            Log.i(TAG, "magic packet sent to ${targets.joinToString { it.hostAddress ?: "?" }}")
            Result.Sent
        } catch (e: Exception) {
            Log.w(TAG, "magic packet failed", e)
            Result.Failed("Could not send the wake-up packet.")
        }
    }

    /**
     * The MAC address of the computer at IPv4 [host], read from the phone's neighbour table right after a connect,
     * as `00:D8:61:19:4E:A6`. Null unless [host] is on the Wi-Fi subnet itself: for a routed host the table holds
     * the router's MAC, which must never be stored. Reading the table works up to Android 10 (blocked for apps
     * from Android 11), so null is normal on newer phones.
     */
    suspend fun learnMac(host: String): String? = withContext(Dispatchers.IO) {
        if (!IPV4.matches(host)) return@withContext null
        val ip = InetAddress.getByName(host).address // a literal: no lookup
        val props = wifiNetwork()?.let { connectivity.getLinkProperties(it) } ?: return@withContext null
        val onLink = props.linkAddresses.any { it.address is Inet4Address && Neighbors.inSubnet(ip, it.address.address, it.prefixLength) }
        if (!onLink) return@withContext null
        val gateways = props.routes.mapNotNull { r -> r.gateway?.takeIf { it is Inet4Address && !it.isAnyLocalAddress }?.hostAddress }.distinct()
        if (host in gateways) return@withContext null
        val mac = neighbour(host) ?: return@withContext null
        if (gateways.any { g -> neighbour(g)?.contentEquals(mac) == true }) {
            Log.i(TAG, "$host has the gateway's MAC, not learning it")
            return@withContext null
        }
        WakeOnLan.formatMac(mac)
    }

    /** [ip]'s MAC from `ip neigh`, else /proc/net/arp; null if neither has a usable entry or both are blocked. */
    private fun neighbour(ip: String): ByteArray? {
        val fromIp = try {
            val p = ProcessBuilder("ip", "neigh", "show", ip).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().use { it.readText() }
            if (!p.waitFor(2, TimeUnit.SECONDS)) p.destroy()
            Neighbors.fromIpNeigh(out, ip).also { if (it == null) Log.i(TAG, "ip neigh: no usable entry for $ip: ${out.trim().take(200)}") }
        } catch (e: Exception) {
            Log.i(TAG, "ip neigh failed: $e")
            null
        }
        if (fromIp != null) return fromIp
        return try {
            Neighbors.fromProcArp(File("/proc/net/arp").readText(), ip)
        } catch (e: Exception) {
            Log.i(TAG, "/proc/net/arp failed: $e")
            null
        }
    }

    /** The Wi-Fi (or Ethernet) network, or null if the phone isn't on one. */
    private fun wifiNetwork(): Network? = connectivity.allNetworks.firstOrNull { n ->
        connectivity.getNetworkCapabilities(n)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } == true
    }

    private companion object {
        const val REPEATS = 3
        const val REPEAT_GAP_MS = 100L
        const val HA_TIMEOUT_MS = 5_000
        const val TAG = "OpenDeckWake"
        val IPV4 = Regex("\\d{1,3}(\\.\\d{1,3}){3}")
    }
}
