package com.example.mycameras

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/** Поиск и поворот камер по стандарту ONVIF. */
class Onvif private constructor(
    private val ptzUrl: String, private val profile: String,
    private val login: String, private val password: String
) {
    fun move(x: Double, y: Double) {
        call(ptzUrl, "<ContinuousMove xmlns=\"$PTZ\"><ProfileToken>$profile</ProfileToken>" +
            "<Velocity><PanTilt x=\"$x\" y=\"$y\" xmlns=\"http://www.onvif.org/ver10/schema\"/></Velocity>" +
            "</ContinuousMove>", login, password)
    }

    fun stop() {
        call(ptzUrl, "<Stop xmlns=\"$PTZ\"><ProfileToken>$profile</ProfileToken>" +
            "<PanTilt>true</PanTilt><Zoom>true</Zoom></Stop>", login, password)
    }

    companion object {
        private const val PTZ = "http://www.onvif.org/ver20/ptz/wsdl"

        /** Подключается к камере: сначала без пароля, потом с паролем. null — ONVIF не отвечает. */
        fun connect(ip: String, login: String, password: String): Onvif? {
            val logins = mutableListOf("" to "")
            if (password.isNotEmpty()) logins.add(login.ifEmpty { "admin" } to password)
            for (port in listOf(8899, 80, 8000, 2020)) {
                for ((user, pass) in logins) {
                    val result = runCatching {
                        val caps = call("http://$ip:$port/onvif/device_service",
                            "<GetCapabilities xmlns=\"http://www.onvif.org/ver10/device/wsdl\">" +
                                "<Category>All</Category></GetCapabilities>", user, pass)
                        // Камера может сообщить чужой адрес, поэтому оставляем только путь и порт.
                        fun service(name: String): String {
                            val address = Regex("<(?:\\w+:)?$name(?:\\s[^>]*)?>\\s*<(?:\\w+:)?XAddr>([^<]+)")
                                .find(caps)!!.groupValues[1].trim()
                            val url = URL(address)
                            return URL("http", ip, if (url.port > 0) url.port else port, url.file).toString()
                        }
                        val profiles = call(service("Media"),
                            "<GetProfiles xmlns=\"http://www.onvif.org/ver10/media/wsdl\"/>", user, pass)
                        val token = Regex("<(?:\\w+:)?Profiles\\s[^>]*?token=\"([^\"]+)\"")
                            .find(profiles)!!.groupValues[1]
                        Onvif(service("PTZ"), token, user, pass)
                    }
                    result.getOrNull()?.let { return it }
                }
            }
            return null
        }

        private fun call(address: String, body: String, login: String, password: String): String {
            val header = if (login.isEmpty()) "" else security(login, password)
            val xml = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://www.w3.org/2003/05/soap-envelope\">" +
                "<s:Header>$header</s:Header><s:Body>$body</s:Body></s:Envelope>"
            val connection = URL(address).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 1500
                connection.readTimeout = 3000
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8")
                connection.outputStream.use { it.write(xml.toByteArray()) }
                check(connection.responseCode == 200) { "ONVIF: ответ ${connection.responseCode}" }
                return connection.inputStream.bufferedReader().readText()
            } finally {
                connection.disconnect()
            }
        }

        private fun security(login: String, password: String): String {
            val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val created = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
            val digest = MessageDigest.getInstance("SHA-1")
                .digest(nonce + created.toByteArray() + password.toByteArray())
            fun b64(bytes: ByteArray) = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            val user = login.replace("&", "&amp;").replace("<", "&lt;")
            val wss = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss"
            return "<Security xmlns=\"$wss-wssecurity-secext-1.0.xsd\"><UsernameToken>" +
                "<Username>$user</Username>" +
                "<Password Type=\"$wss-username-token-profile-1.0#PasswordDigest\">${b64(digest)}</Password>" +
                "<Nonce>${b64(nonce)}</Nonce>" +
                "<Created xmlns=\"$wss-wssecurity-utility-1.0.xsd\">$created</Created>" +
                "</UsernameToken></Security>"
        }

        /** WS-Discovery: камеры с ONVIF отвечают на групповой запрос. */
        fun discover(): List<String> {
            val found = mutableSetOf<String>()
            runCatching {
                DatagramSocket().use { socket ->
                    socket.soTimeout = 500
                    val probe = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                        "<e:Envelope xmlns:e=\"http://www.w3.org/2003/05/soap-envelope\" " +
                        "xmlns:w=\"http://schemas.xmlsoap.org/ws/2004/08/addressing\" " +
                        "xmlns:d=\"http://schemas.xmlsoap.org/ws/2005/04/discovery\" " +
                        "xmlns:dn=\"http://www.onvif.org/ver10/network/wsdl\">" +
                        "<e:Header><w:MessageID>uuid:${UUID.randomUUID()}</w:MessageID>" +
                        "<w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To>" +
                        "<w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>" +
                        "<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body>" +
                        "</e:Envelope>").toByteArray()
                    val group = InetAddress.getByName("239.255.255.250")
                    repeat(3) {
                        socket.send(DatagramPacket(probe, probe.size, group, 3702))
                        val end = System.currentTimeMillis() + 1200
                        while (System.currentTimeMillis() < end) {
                            val reply = DatagramPacket(ByteArray(8192), 8192)
                            if (runCatching { socket.receive(reply) }.isSuccess)
                                reply.address.hostAddress?.let { found.add(it) }
                        }
                    }
                }
            }
            return found.toList()
        }
    }
}
