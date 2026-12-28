package com.example.mycameras

import org.json.JSONObject
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Поворот камер Xiongmai (iCSee) по протоколу DVRIP, порт 34567.
 * Команды идут по очереди в одном потоке, поэтому «стоп» всегда после «старт».
 */
class Ptz(private val camera: Camera, private val onError: (String) -> Unit) {
    private val queue = Executors.newSingleThreadExecutor()
    private var socket: Socket? = null
    private var session = 0
    private var sequence = 0
    private var onvif: Onvif? = null
    private var onvifChecked = false

    fun start(direction: String) = queue.execute {
        // Сначала ONVIF, если камера его не поддерживает — протокол iCSee.
        if (!onvifChecked) {
            onvif = Onvif.connect(camera.streamUri().host ?: "", camera.login, camera.password)
            onvifChecked = true
        }
        val standard = onvif
        if (standard != null) {
            val (x, y) = when (direction) {
                "DirectionLeft" -> -0.5 to 0.0
                "DirectionRight" -> 0.5 to 0.0
                "DirectionUp" -> 0.0 to 0.5
                else -> 0.0 to -0.5
            }
            try {
                standard.move(x, y)
            } catch (e: Exception) {
                onError(e.message ?: e.javaClass.simpleName)
            }
            return@execute
        }
        try {
            login()
            move(direction, 65535)
        } catch (e: Exception) {
            close()
            onError(e.message ?: e.javaClass.simpleName)
        }
    }

    fun stop(direction: String) = queue.execute {
        val standard = onvif
        if (standard != null) {
            // Повторяем один раз: без «стоп» камера будет крутиться дальше.
            runCatching { standard.stop() }.recoverCatching { standard.stop() }
                .onFailure { onError("не удалось остановить поворот") }
            return@execute
        }
        try {
            if (socket == null) login()
            move(direction, -1)
        } catch (e: Exception) {
            // Связь оборвалась: пробуем ещё раз с новым подключением, чтобы камера не крутилась дальше.
            try {
                close()
                login()
                move(direction, -1)
            } catch (again: Exception) {
                onError("не удалось остановить поворот")
            }
        }
        close()
    }

    fun shutdown() = queue.shutdown()

    private fun login() {
        close()
        val s = Socket()
        socket = s
        session = 0
        sequence = 0
        s.connect(InetSocketAddress(camera.streamUri().host, 34567), 3000)
        s.soTimeout = 3000
        val reply = send(1000, JSONObject()
            .put("EncryptType", "MD5")
            .put("LoginType", "DVRIP-Web")
            .put("PassWord", hash(camera.password))
            .put("UserName", camera.login.ifEmpty { "admin" }))
        check(reply.optInt("Ret") == 100) { "камера не приняла пароль (код ${reply.optInt("Ret")})" }
        session = java.lang.Long.decode(reply.getString("SessionID")).toInt()
    }

    private fun move(direction: String, preset: Int) {
        val point = JSONObject().put("bottom", 0).put("left", 0).put("right", 0).put("top", 0)
        val parameter = JSONObject()
            .put("AUX", JSONObject().put("Number", 0).put("Status", "On"))
            .put("Channel", 0)
            .put("MenuOpts", "Enter")
            .put("POINT", point)
            .put("Pattern", "SetBegin")
            .put("Preset", preset)
            .put("Step", 5)
            .put("Tour", 0)
        val reply = send(1400, JSONObject()
            .put("Name", "OPPTZControl")
            .put("SessionID", "0x%08X".format(session))
            .put("OPPTZControl", JSONObject().put("Command", direction).put("Parameter", parameter)))
        check(reply.optInt("Ret") == 100) { "камера отклонила команду (код ${reply.optInt("Ret")})" }
    }

    private fun send(message: Int, body: JSONObject): JSONObject {
        val s = checkNotNull(socket)
        val data = body.toString().toByteArray() + byteArrayOf(0x0A, 0)
        val header = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
            .put(0xFF.toByte()).put(0).putShort(0)
            .putInt(session).putInt(sequence++).putShort(0)
            .putShort(message.toShort()).putInt(data.size)
        s.getOutputStream().write(header.array() + data)
        val input = DataInputStream(s.getInputStream())
        val answer = ByteArray(20).also { input.readFully(it) }
        val length = ByteBuffer.wrap(answer).order(ByteOrder.LITTLE_ENDIAN).getInt(16)
        check(length in 1..65536) { "непонятный ответ камеры" }
        val payload = ByteArray(length).also { input.readFully(it) }
        return JSONObject(String(payload).trimEnd('\u0000', '\n'))
    }

    private fun close() {
        runCatching { socket?.close() }
        socket = null
    }

    private fun hash(password: String): String {
        val md5 = MessageDigest.getInstance("MD5").digest(password.toByteArray())
        val chars = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        return (0 until 16 step 2)
            .map { chars[((md5[it].toInt() and 0xFF) + (md5[it + 1].toInt() and 0xFF)) % 62] }
            .joinToString("")
    }
}
