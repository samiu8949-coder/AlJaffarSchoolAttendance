package com.aljaffar.attendance

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Minimal ONVIF SOAP client for the standard Device + Media services.
 * Uses WS-Security UsernameToken PasswordDigest and returns a camera RTSP URI.
 * Device firmware varies; Digest/HTTP auth variants and vendor P2P APIs may differ.
 */
object OnvifClient {
    private const val GET_CAPABILITIES = "http://www.onvif.org/ver10/device/wsdl/GetCapabilities"
    private const val GET_PROFILES = "http://www.onvif.org/ver10/media/wsdl/GetProfiles"
    private const val GET_STREAM_URI = "http://www.onvif.org/ver10/media/wsdl/GetStreamUri"

    suspend fun getRtspStreamUri(
        device: DiscoveredOnvifCamera,
        username: String,
        password: String
    ): URI = withContext(Dispatchers.IO) {
        require(username.isNotBlank() && password.isNotBlank()) {
            "Enter the ONVIF camera username and password first."
        }
        val capabilities = soap(
            device.endpoint, GET_CAPABILITIES, username, password,
            """<tds:GetCapabilities><tds:Category>Media</tds:Category></tds:GetCapabilities>"""
        )
        val mediaEndpoint = Regex(
            "(?is)<(?:[A-Za-z0-9_]+:)?Media\\b[^>]*>.*?<(?:[A-Za-z0-9_]+:)?XAddr[^>]*>(.*?)</(?:[A-Za-z0-9_]+:)?XAddr>"
        ).find(capabilities)?.groupValues?.getOrNull(1)?.let(::xmlDecode)?.trim()
            ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            ?: device.endpoint
        require(URI(mediaEndpoint).scheme.equals("https", true) &&
            URI(mediaEndpoint).host.equals(device.host, ignoreCase = true)) {
            "Camera advertised an insecure or off-device media endpoint. Only HTTPS services on the discovered camera host are accepted."
        }

        val profiles = soap(
            mediaEndpoint, GET_PROFILES, username, password,
            """<trt:GetProfiles/>"""
        )
        val profileToken = Regex("(?is)<(?:[A-Za-z0-9_]+:)?Profiles\\b[^>]*\\btoken=[\"']([^\"']+)[\"']")
            .find(profiles)?.groupValues?.getOrNull(1)
            ?: throw IllegalStateException("ONVIF returned no media profile. Check camera permissions.")
        val streamResponse = soap(
            mediaEndpoint, GET_STREAM_URI, username, password,
            """<trt:GetStreamUri>
                <trt:StreamSetup>
                  <tt:Stream>RTP-Unicast</tt:Stream>
                  <tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport>
                </trt:StreamSetup>
                <trt:ProfileToken>${xmlEscape(profileToken)}</trt:ProfileToken>
              </trt:GetStreamUri>"""
        )
        val rawUri = Regex("(?is)<(?:[A-Za-z0-9_]+:)?Uri[^>]*>(.*?)</(?:[A-Za-z0-9_]+:)?Uri>")
            .find(streamResponse)?.groupValues?.getOrNull(1)?.let(::xmlDecode)?.trim()
            ?: throw IllegalStateException("ONVIF did not return an RTSP stream URI.")
        val parsed = URI(rawUri)
        require(parsed.scheme.equals("rtsp", true) &&
            !parsed.host.isNullOrBlank() &&
            parsed.host.equals(device.host, ignoreCase = true)) {
            "Camera returned an unsupported or off-device RTSP URI. Only a stream on the discovered camera host is accepted."
        }
        parsed
    }

    private fun soap(endpoint: String, action: String, username: String, password: String, body: String): String {
        require(URI(endpoint).scheme.equals("https", true)) {
            "ONVIF SOAP login requires an HTTPS device endpoint. This app blocks cleartext HTTP camera control."
        }
        val nonce = ByteArray(20).also { SecureRandom().nextBytes(it) }
        val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())
        val digestInput = nonce + created.toByteArray(Charsets.UTF_8) + password.toByteArray(Charsets.UTF_8)
        val digest = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest(digestInput))
        val nonce64 = Base64.getEncoder().encodeToString(nonce)
        val envelope = """<?xml version="1.0" encoding="UTF-8"?>
<soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope"
 xmlns:tds="http://www.onvif.org/ver10/device/wsdl"
 xmlns:trt="http://www.onvif.org/ver10/media/wsdl"
 xmlns:tt="http://www.onvif.org/ver10/schema"
 xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
 xmlns:wsu="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd">
 <soap:Header><wsse:Security soap:mustUnderstand="1"><wsse:UsernameToken>
  <wsse:Username>${xmlEscape(username)}</wsse:Username>
  <wsse:Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">$digest</wsse:Password>
  <wsse:Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">$nonce64</wsse:Nonce>
  <wsu:Created>$created</wsu:Created>
 </wsse:UsernameToken></wsse:Security></soap:Header>
 <soap:Body>$body</soap:Body>
</soap:Envelope>"""
        val connection = URL(endpoint).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5000
            connection.readTimeout = 8000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8; action=\"$action\"")
            connection.setRequestProperty("Accept", "application/soap+xml, text/xml")
            connection.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299 || response.contains(":Fault", ignoreCase = true)) {
                throw IllegalStateException("ONVIF request failed (HTTP $code). Check credentials and camera service support.")
            }
            return response
        } finally {
            connection.disconnect()
        }
    }

    private fun xmlEscape(value: String): String = value
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&apos;")

    private fun xmlDecode(value: String): String = value
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&apos;", "'")
}
