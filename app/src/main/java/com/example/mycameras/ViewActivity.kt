package com.example.mycameras

import android.app.Activity
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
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
    private val controls = mutableListOf<Ptz>()
    private val stops = mutableListOf<() -> Unit>()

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
            addView(swipeArea(camera, label))
            addView(label, FrameLayout.LayoutParams(-2, -2))
            label.setOnClickListener {
                label.text = camera.name
                player.prepare()
            }
        }
    }

    /** Прозрачный слой: пока палец ведёт по экрану, камера поворачивается. */
    private fun swipeArea(camera: Camera, label: TextView): View {
        val ptz = Ptz(camera) { error ->
            runOnUiThread { label.text = "${camera.name}: поворот — $error" }
        }
        controls.add(ptz)
        val threshold = 30 * resources.displayMetrics.density
        var x = 0f
        var y = 0f
        var direction: String? = null
        fun stopMove() {
            direction?.let { ptz.stop(it); label.text = camera.name }
            direction = null
        }
        stops.add { stopMove() }
        return View(this).apply {
            setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { x = event.x; y = event.y }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.x - x
                        val dy = event.y - y
                        if (maxOf(abs(dx), abs(dy)) > threshold) {
                            val next = if (abs(dx) > abs(dy)) {
                                if (dx > 0) "DirectionRight" else "DirectionLeft"
                            } else {
                                if (dy > 0) "DirectionDown" else "DirectionUp"
                            }
                            if (next != direction) {
                                stopMove()
                                direction = next
                                label.text = camera.name + " " +
                                    mapOf("DirectionRight" to "→", "DirectionLeft" to "←",
                                        "DirectionUp" to "↑", "DirectionDown" to "↓")[next]
                                ptz.start(next)
                            }
                            x = event.x
                            y = event.y
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> stopMove()
                }
                true
            }
        }
    }

    override fun onStop() {
        super.onStop()
        stops.forEach { it() }
        stops.clear()
        controls.forEach { it.shutdown() }
        controls.clear()
        players.forEach { it.release() }
        players.clear()
    }
}
