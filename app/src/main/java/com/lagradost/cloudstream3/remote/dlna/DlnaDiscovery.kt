package com.lagradost.cloudstream3.remote.dlna

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URL

/**
 * Finds the TVs on the local network that can be cast to.
 *
 * A DLNA renderer answers an SSDP search on the multicast address with the address of a description
 * file. That file names the two services a cast uses and where to call them, so a device that has no
 * AVTransport service is not a TV that can be sent an episode and is dropped.
 */
object DlnaDiscovery {

    private const val SSDP_HOST = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val MX_SECONDS = 2
    private const val SOCKET_TIMEOUT_MS = 400
    private const val MAX_DESCRIPTIONS = 30
    private const val DESCRIPTION_BYTES = 512L * 1024L

    private val RENDERER_TARGETS = listOf(
        "urn:schemas-upnp-org:device:MediaRenderer:1",
        "urn:schemas-upnp-org:service:AVTransport:1",
    )

    suspend fun discover(client: OkHttpClient, timeoutMs: Long = 3_500L): List<DlnaDevice> =
        withContext(Dispatchers.IO) {
            var locations = search(RENDERER_TARGETS, timeoutMs)
            // Some sets only answer a general search, so a quiet network is asked once more.
            if (locations.isEmpty()) locations = search(listOf("ssdp:all"), timeoutMs)
            locations
                .take(MAX_DESCRIPTIONS)
                .mapNotNull { location -> runCatching { describe(client, location) }.getOrNull() }
                .distinctBy { it.udn }
                .sortedBy { it.friendlyName.lowercase() }
        }

    /** The description addresses that answered [targets], in the order they arrived. */
    private fun search(targets: List<String>, timeoutMs: Long): List<String> {
        val locations = LinkedHashSet<String>()
        DatagramSocket().use { socket ->
            socket.soTimeout = SOCKET_TIMEOUT_MS
            val address = InetAddress.getByName(SSDP_HOST)
            targets.forEach { target ->
                val message = buildString {
                    append("M-SEARCH * HTTP/1.1\r\n")
                    append("HOST: ").append(SSDP_HOST).append(':').append(SSDP_PORT).append("\r\n")
                    append("MAN: \"ssdp:discover\"\r\n")
                    append("MX: ").append(MX_SECONDS).append("\r\n")
                    append("ST: ").append(target).append("\r\n")
                    append("\r\n")
                }.toByteArray()
                runCatching { socket.send(DatagramPacket(message, message.size, address, SSDP_PORT)) }
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            val buffer = ByteArray(4_096)
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(buffer, buffer.size)
                val received = runCatching {
                    socket.receive(packet)
                    true
                }.getOrDefault(false)
                if (!received) continue
                val text = String(packet.data, 0, packet.length)
                headerOf(text, "location")?.let { locations.add(it) }
            }
        }
        return locations.toList()
    }

    private fun headerOf(message: String, name: String): String? = message.lineSequence()
        .firstOrNull { it.substringBefore(':').trim().equals(name, ignoreCase = true) }
        ?.substringAfter(':')
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

    /** Reads one description and turns it into a device, or null when it is not a renderer. */
    private fun describe(client: OkHttpClient, location: String): DlnaDevice? {
        val xml = client.newCall(Request.Builder().url(location).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            response.peekBody(DESCRIPTION_BYTES).string()
        }
        if (xml.isBlank()) return null

        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))
        var event = parser.eventType
        var current: String? = null
        var friendlyName: String? = null
        var modelName: String? = null
        var udn: String? = null
        var serviceType: String? = null
        var controlUrl: String? = null
        var scpdUrl: String? = null
        val services = mutableListOf<Triple<String, String, String?>>()

        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> current = parser.name
                XmlPullParser.TEXT -> {
                    val text = parser.text?.trim().orEmpty()
                    if (text.isNotEmpty()) {
                        when (current) {
                            "friendlyName" -> if (friendlyName == null) friendlyName = text
                            "modelName" -> if (modelName == null) modelName = text
                            "UDN" -> if (udn == null) udn = text
                            "serviceType" -> serviceType = text
                            "controlURL" -> controlUrl = text
                            "SCPDURL" -> scpdUrl = text
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "service") {
                        val type = serviceType
                        val control = controlUrl
                        if (type != null && control != null) services.add(Triple(type, control, scpdUrl))
                        serviceType = null
                        controlUrl = null
                        scpdUrl = null
                    }
                    current = null
                }
            }
            event = parser.next()
        }

        val avTransport = services.firstOrNull { it.first.contains(":service:AVTransport:") } ?: return null
        val renderingControl = services.firstOrNull { it.first.contains(":service:RenderingControl:") }
        return DlnaDevice(
            udn = udn ?: location,
            friendlyName = friendlyName?.takeIf { it.isNotBlank() } ?: modelName ?: location,
            modelName = modelName,
            location = location,
            avTransportControlUrl = absolute(location, avTransport.second) ?: return null,
            renderingControlControlUrl = renderingControl?.let { absolute(location, it.second) },
            renderingControlScpdUrl = renderingControl
                ?.third
                ?.let { absolute(location, it) },
        )
    }

    /** Control URLs are often relative to the description's own address. */
    private fun absolute(location: String, controlUrl: String): String? = runCatching {
        URL(URL(location), controlUrl).toString()
    }.getOrNull()
}
