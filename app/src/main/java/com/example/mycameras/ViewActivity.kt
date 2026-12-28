package com.example.mycameras

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView

/** Одна камера (index >= 0) или сетка всех камер (index = -1). */
class ViewActivity : Activity() {
    private val players = mutableListOf<ExoPlayer>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStart() {
        super.onStart()
        val all = CameraStore.load(this)
        val index = intent.getIntExtra("index", -1)
        // Телефоны ограничивают число одновременных видеодекодеров, поэтому не больше 4.
        val shown = if (index >= 0) listOf(all[index]) else all.take(4)
        val columns = if (shown.size > 2) 2 else 1
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
        }
        shown.chunked(columns).forEach { row ->
            val line = LinearLayout(this)
            row.forEach { line.addView(tile(it), LinearLayout.LayoutParams(0, -1, 1f)) }
            root.addView(line, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)
    }

    private fun tile(camera: Camera): FrameLayout {
        val label = TextView(this).apply {
            text = camera.name
            setPadding(16, 8, 16, 8)
        }
        val player = ExoPlayer.Builder(this).build()
        players.add(player)
        val source = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .createMediaSource(MediaItem.fromUri(camera.streamUri()))
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                label.text = "${camera.name}: нет связи (${error.errorCodeName}). Нажмите, чтобы повторить."
            }
        })
        player.setMediaSource(source)
        player.volume = 0f
        player.playWhenReady = true
        player.prepare()

        val view = PlayerView(this).apply {
            this.player = player
            useController = false
        }
        return FrameLayout(this).apply {
            addView(view)
            addView(label, FrameLayout.LayoutParams(-2, -2))
            label.setOnClickListener {
                label.text = camera.name
                player.prepare()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        players.forEach { it.release() }
        players.clear()
    }
}
