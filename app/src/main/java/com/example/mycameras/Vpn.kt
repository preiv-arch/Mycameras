package com.example.mycameras

import android.content.Context
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config

/** Встроенный WireGuard: туннель до домашней сети. */
object Vpn : Tunnel {
    private var backend: GoBackend? = null

    private fun backend(c: Context) =
        backend ?: GoBackend(c.applicationContext).also { backend = it }

    override fun getName() = "home"
    override fun onStateChange(newState: Tunnel.State) {}

    fun isUp(c: Context) = backend(c).getState(this) == Tunnel.State.UP

    fun set(c: Context, up: Boolean, config: String) {
        val parsed = Config.parse(config.byteInputStream())
        backend(c).setState(this, if (up) Tunnel.State.UP else Tunnel.State.DOWN, parsed)
    }
}
