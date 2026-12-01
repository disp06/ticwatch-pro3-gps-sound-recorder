package com.ticwatch.recorder

import android.app.Activity
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Button
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import com.ticwatch.recorder.playback.PlaybackService
import com.ticwatch.recorder.util.Formatters
import java.io.File

/** Player screen: play/pause, seek, ±10 s, and 1x/2x speed toggle. */
class PlayerActivity : Activity() {

    companion object {
        const val EXTRA_PATH = "path"
        private const val SKIP_MS = 10_000L
    }

    private var service: PlaybackService? = null
    private var bound = false
    private lateinit var path: String
    private lateinit var file: File

    private lateinit var titleText: TextView
    private lateinit var positionText: TextView
    private lateinit var durationText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playButton: Button
    private lateinit var speedButton: Button
    private var userSeeking = false

    private val uiHandler = Handler(Looper.getMainLooper())
    private val updateUi = object : Runnable {
        override fun run() {
            refreshUi()
            uiHandler.postDelayed(this, 200)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            @Suppress("UNCHECKED_CAST")
            service = (binder as PlaybackService.LocalBinder).service
            bound = true
            // If the service is not already playing this file (e.g. it just stopped),
            // start playback of the requested recording.
            val svc = service
            if (svc != null && svc.currentPath() != path) {
                PlaybackService.play(this@PlayerActivity, path)
            }
            seekBar.max = (svc?.duration()?.toInt() ?: 0).coerceAtLeast(0)
            durationText.text = Formatters.elapsed(svc?.duration() ?: 0L)
            uiHandler.post(updateUi)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)
        path = intent.getStringExtra(EXTRA_PATH) ?: ""
        if (path.isEmpty()) {
            finish()
            return
        }
        file = File(path)

        titleText = findViewById(R.id.player_title)
        positionText = findViewById(R.id.position_text)
        durationText = findViewById(R.id.duration_text)
        seekBar = findViewById(R.id.seek_bar)
        playButton = findViewById(R.id.btn_play_pause)
        speedButton = findViewById(R.id.btn_speed)

        titleText.text = file.name.removeSuffix(".m4a")

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    positionText.text = Formatters.elapsed(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(bar: SeekBar?) {
                userSeeking = true
            }

            override fun onStopTrackingTouch(bar: SeekBar?) {
                userSeeking = false
                service?.seekTo((bar?.progress ?: 0).toLong())
            }
        })

        playButton.setOnClickListener { service?.togglePlayPause() }
        findViewById<Button>(R.id.btn_rew).setOnClickListener { service?.seekBy(-SKIP_MS) }
        findViewById<Button>(R.id.btn_fwd).setOnClickListener { service?.seekBy(SKIP_MS) }
        speedButton.setOnClickListener {
            val svc = service ?: return@setOnClickListener
            val newSpeed = if (svc.speed() >= 2.0f) 1.0f else 2.0f
            svc.setSpeed(newSpeed)
            speedButton.text = if (newSpeed >= 2.0f) {
                getString(R.string.btn_speed_2x)
            } else {
                getString(R.string.btn_speed_1x)
            }
            Toast.makeText(
                this,
                getString(
                    if (newSpeed >= 2.0f) R.string.btn_speed_2x else R.string.btn_speed_1x
                ),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    override fun onStart() {
        super.onStart()
        // Ensure the service exists and keeps running when we unbind (screen off).
        PlaybackService.play(this, path)
        bindService(Intent(this, PlaybackService::class.java), connection, Service.BIND_AUTO_CREATE)
    }

    override fun onStop() {
        super.onStop()
        uiHandler.removeCallbacks(updateUi)
        if (bound) {
            unbindService(connection)
            bound = false
        }
        service = null
    }

    private fun refreshUi() {
        val svc = service ?: return
        if (!svc.isLoaded()) {
            // Playback finished / stopped from the notification.
            playButton.text = getString(R.string.btn_play)
            return
        }
        val position = svc.currentPosition()
        val duration = svc.duration()
        if (duration > 0) seekBar.max = duration.toInt()
        if (!userSeeking) {
            seekBar.progress = position.toInt().coerceAtMost(seekBar.max)
            positionText.text = Formatters.elapsed(position)
        }
        durationText.text = Formatters.elapsed(duration)
        playButton.text = if (svc.isPlaying()) {
            getString(R.string.pause_string)
        } else {
            getString(R.string.btn_play)
        }
        speedButton.text = if (svc.speed() >= 2.0f) {
            getString(R.string.btn_speed_2x)
        } else {
            getString(R.string.btn_speed_1x)
        }
    }
}
