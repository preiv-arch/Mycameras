package com.example.mycameras

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Bundle
import android.text.InputType
import android.widget.*

class MainActivity : Activity() {
    private lateinit var cameras: MutableList<Camera>
    private lateinit var listView: ListView
    private lateinit var vpnButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        root.addView(button("Найти камеры") { findCameras() })
        root.addView(button("Добавить камеру вручную") { edit(-1) })
        root.addView(button("Обзор всех камер") { open(-1) })
        vpnButton = button("") { toggleVpn() }
        root.addView(vpnButton)
        root.addView(button("Настройки доступа извне") { editVpn() })
        updateVpnButton()
        root.addView(TextView(this).apply {
            text = "Нажмите на камеру, чтобы смотреть. Удерживайте, чтобы изменить."
            setPadding(32, 16, 32, 16)
        })
        listView = ListView(this)
        listView.setOnItemClickListener { _, _, i, _ -> open(i) }
        listView.setOnItemLongClickListener { _, _, i, _ -> edit(i); true }
        root.addView(listView)
        setContentView(root)
        cameras = CameraStore.load(this)
        refresh()
    }

    private fun vpnConfig() = getSharedPreferences("vpn", Context.MODE_PRIVATE).getString("config", "")!!

    private fun updateVpnButton() {
        vpnButton.text = if (Vpn.isUp(this)) "Выключить доступ извне" else "Включить доступ извне"
    }

    private fun toggleVpn() {
        if (vpnConfig().isEmpty()) { editVpn(); return }
        // При первом включении Android спрашивает разрешение на VPN.
        val permission = VpnService.prepare(this)
        if (permission != null) startActivityForResult(permission, 1) else switchVpn()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK) switchVpn()
    }

    private fun switchVpn() {
        val up = !Vpn.isUp(this)
        val config = vpnConfig()
        vpnButton.isEnabled = false
        Thread {
            val error = runCatching { Vpn.set(applicationContext, up, config) }.exceptionOrNull()
            runOnUiThread {
                vpnButton.isEnabled = true
                updateVpnButton()
                if (error != null) Toast.makeText(this, "Ошибка VPN: $error", Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    private fun editVpn() {
        val input = EditText(this).apply {
            hint = "Вставьте конфигурацию WireGuard с роутера"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 8
            setText(vpnConfig())
        }
        AlertDialog.Builder(this)
            .setTitle("Доступ извне")
            .setView(input)
            .setPositiveButton("Сохранить") { _, _ ->
                getSharedPreferences("vpn", Context.MODE_PRIVATE).edit()
                    .putString("config", input.text.toString().trim()).apply()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun refresh() {
        listView.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, cameras.map { it.name })
    }

    private fun open(index: Int) {
        if (cameras.isEmpty()) {
            Toast.makeText(this, "Сначала добавьте камеру", Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent(this, ViewActivity::class.java).putExtra("index", index))
    }

    private fun edit(index: Int, found: Camera? = null) {
        val old = cameras.getOrNull(index)
        val initial = old ?: found
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        fun field(hintText: String, value: String?, type: Int = InputType.TYPE_CLASS_TEXT) =
            EditText(this).apply {
                hint = hintText
                inputType = type
                setText(value ?: "")
                form.addView(this)
            }
        val name = field("Название (например, Двор)", initial?.name)
        val url = field("rtsp://192.168.1.64:554/...", initial?.url,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val login = field("Логин", initial?.login,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val password = field("Пароль", initial?.password,
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (old == null) "Новая камера" else "Камера")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Сохранить", null)
            .setNegativeButton("Отмена", null)
        if (old != null) dialog.setNeutralButton("Удалить") { _, _ ->
            cameras.removeAt(index); commit()
        }
        val shown = dialog.show()
        shown.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val address = url.text.toString().trim()
            if (!address.startsWith("rtsp://")) {
                url.error = "Адрес должен начинаться с rtsp://"
                return@setOnClickListener
            }
            val camera = Camera(name.text.toString().ifBlank { "Камера ${cameras.size + 1}" },
                address, login.text.toString().trim(), password.text.toString())
            if (old == null) cameras.add(camera) else cameras[index] = camera
            commit()
            shown.dismiss()
        }
    }

    private fun findCameras() {
        val progress = AlertDialog.Builder(this)
            .setTitle("Ищу камеры…")
            .setMessage("Это займёт несколько секунд.")
            .setCancelable(false)
            .show()
        // Без этой блокировки некоторые телефоны не получают широковещательные ответы камер.
        val lock = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("cameras")
        lock.acquire()
        Thread {
            val result = runCatching { Scanner.scan() }
            lock.release()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                progress.dismiss()
                showFound(result.getOrDefault(emptyList()))
            }
        }.start()
    }

    private fun showFound(found: List<Scanner.Device>) {
        if (found.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Камеры не найдены")
                .setMessage("Проверьте, что телефон в том же Wi-Fi, что и камеры, а доступ извне выключен. " +
                    "На некоторых камерах RTSP отключён.")
                .setPositiveButton("Понятно", null)
                .show()
            return
        }
        val labels = found.map { if (it.icsee) "${it.ip} (похожа на iCSee)" else it.ip }
        AlertDialog.Builder(this)
            .setTitle("Найденные устройства")
            .setItems(labels.toTypedArray()) { _, i ->
                val device = found[i]
                val path = if (device.icsee)
                    "user={login}&password={password}&channel=1&stream=1.sdp?real_stream" else ""
                edit(-1, Camera("Камера ${cameras.size + 1}", "rtsp://${device.ip}:554/$path", "admin", ""))
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun commit() {
        CameraStore.save(this, cameras)
        refresh()
    }
}
