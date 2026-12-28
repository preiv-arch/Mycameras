package com.example.mycameras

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
        Socket().use { it.connect(InetSocketAddress(ip, port), 500) }
    }.isSuccess

    fun scan(): List<Device> {
        // Адреса телефона в локальной сети (Wi-Fi), без VPN и мобильного интернета.
        val own = NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
            .flatMap { it.inetAddresses.toList() }
            .filter { it is Inet4Address && it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
        val pool = Executors.newFixedThreadPool(48)
        try {
            val tasks = own.flatMap { address ->
                val prefix = address.substringBeforeLast('.')
                (1..254).map { "$prefix.$it" }.filter { it != address }
            }.distinct().map { ip ->
                Callable {
                    // 34567 — служебный порт камер Xiongmai (iCSee), 554 — RTSP.
                    val icsee = open(ip, 34567)
                    if (icsee || open(ip, 554)) Device(ip, icsee) else null
                }
            }
            return pool.invokeAll(tasks).mapNotNull { it.get() }
        } finally {
            pool.shutdown()
        }
    }
}
