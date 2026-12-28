package com.example.mycameras

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Поиск камер в домашней сети по открытым портам. */
object Scanner {
    data class Device(val ip: String, val icsee: Boolean)

    private fun open(ip: String, port: Int) = runCatching {
        Socket().use { it.connect(InetSocketAddress(ip, port), 1200) }
    }.isSuccess

    /** Камеры Xiongmai сами отвечают на широковещательный запрос на порту 34569. */
    private fun broadcast(): List<String> {
        val found = mutableSetOf<String>()
        runCatching {
            DatagramSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(34569))
                socket.broadcast = true
                socket.soTimeout = 700
                val request = ByteArray(20)
                request[0] = 0xFF.toByte()
                request[14] = 0xFA.toByte() // сообщение 1530
                request[15] = 0x05
                val target = InetAddress.getByName("255.255.255.255")
                repeat(3) {
                    socket.send(DatagramPacket(request, request.size, target, 34569))
                    val end = System.currentTimeMillis() + 1000
                    while (System.currentTimeMillis() < end) {
                        val reply = DatagramPacket(ByteArray(2048), 2048)
                        if (runCatching { socket.receive(reply) }.isFailure) break
                        // Свой же запрос длиной 20 байт пропускаем.
                        if (reply.length > 20) reply.address.hostAddress?.let { found.add(it) }
                    }
                }
            }
        }
        return found.toList()
    }

    fun scan(): List<Device> {
        val answered = broadcast() + Onvif.discover()
        // Адреса телефона в локальной сети (Wi-Fi), без VPN и мобильного интернета.
        val own = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
            .flatMap { it.inetAddresses.toList() }
            .filter { it is Inet4Address && it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
        val pool = Executors.newFixedThreadPool(32)
        try {
            val tasks = own.flatMap { address ->
                val prefix = address.substringBeforeLast('.')
                (1..254).map { "$prefix.$it" }.filter { it != address }
            }.distinct().map { ip ->
                Callable {
                    // 34567 — служебный порт камер Xiongmai (iCSee), 554 — RTSP.
                    val icsee = open(ip, 34567) || open(ip, 8899)
                    if (icsee || open(ip, 554)) Device(ip, icsee) else null
                }
            }
            val scanned = pool.invokeAll(tasks).mapNotNull { it.get() }
            return (answered.map { Device(it, true) } + scanned).distinctBy { it.ip }
        } finally {
            pool.shutdown()
        }
    }
}
