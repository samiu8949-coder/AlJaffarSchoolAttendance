package com.aljaffar.attendance

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI
import java.util.UUID

data class DiscoveredOnvifCamera(
    val endpoint: String,
    val host: String,
    val port: Int,
    val servicePath: String
)

/**
 * WS-Discovery probe for ONVIF devices on the current LAN.
 * This only discovers device-service endpoints; it does not authenticate,
 * fetch profiles, obtain RTSP URIs or guarantee that a video stream is available.
 */
object OnvifDiscovery {
    private const val MULTICAST_ADDRESS = "239.255.255.250"
    private const val MULTICAST_PORT = 3702
    private const val DISCOVERY_WINDOW_MS = 4500L

    suspend fun discover(context: Context): List<DiscoveredOnvifCamera> = withContext(Dispatchers.IO) {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            ?: return@withContext emptyList()
        val lock = wifi.createMulticastLock("aljaffar_onvif_discovery").apply {
            setReferenceCounted(false)
            acquire()
        }
        try {
            discoverOnLan()
        } finally {
            runCatching { lock.release() }
        }
    }

    private fun discoverOnLan(): List<DiscoveredOnvifCamera> {
        val messageId = "urn:uuid:${UUID.randomUUID()}"
        val probe = """<?xml version="1.0" encoding="UTF-8"?>
<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope"
 xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing"
 xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery"
 xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
 <e:Header>
  <w:MessageID>$messageId</w:MessageID>
  <w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>
  <w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action>
 </e:Header>
 <e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body>
</e:Envelope>""".trimIndent().toByteArray(Charsets.UTF_8)

        val found = linkedMapOf<String, DiscoveredOnvifCamera>()
        DatagramSocket().use { socket ->
            socket.soTimeout = 500
            socket.broadcast = true
            val destination = InetAddress.getByName(MULTICAST_ADDRESS)
            socket.send(DatagramPacket(probe, probe.size, destination, MULTICAST_PORT))
            val started = System.currentTimeMillis()
            val buffer = ByteArray(16 * 1024)
            while (System.currentTimeMillis() - started < DISCOVERY_WINDOW_MS) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val xml = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
                    val sourceHost = packet.address.hostAddress?.substringBefore('%') ?: continue
                    val match = Regex("(?is)<(?:[A-Za-z0-9_]+:)?XAddrs[^>]*>(.*?)</(?:[A-Za-z0-9_]+:)?XAddrs>")
                        .find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
                    match.split(Regex("\\s+")).filter { it.startsWith("http://") || it.startsWith("https://") }
                        .forEach { endpoint ->
                            runCatching {
                                val uri = URI(endpoint)
                                val host = uri.host ?: return@runCatching
                                val port = if (uri.port > 0) uri.port else if (uri.scheme.equals("https", true)) 443 else 80
                                // Trust only an XAddr that points back to the device that sent this UDP reply.
                                // This prevents a malicious LAN responder from redirecting camera credentials off-network.
                                if (host.equals(sourceHost, ignoreCase = true) && host.length <= 253 && port in 1..65535) {
                                    val normalized = "${uri.scheme}://${uri.rawAuthority}${uri.rawPath ?: ""}"
                                    found.putIfAbsent(normalized, DiscoveredOnvifCamera(
                                        endpoint = normalized,
                                        host = host,
                                        port = port,
                                        servicePath = uri.rawPath?.take(512).orEmpty()
                                    ))
                                }
                            }
                        }
                } catch (_: java.net.SocketTimeoutException) {
                    // Continue until the bounded discovery window ends.
                }
            }
        }
        return found.values.toList()
    }
}
