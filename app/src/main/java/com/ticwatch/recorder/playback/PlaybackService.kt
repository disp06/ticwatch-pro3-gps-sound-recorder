package com.ticwatch.recorder.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import com.ticwatch.recorder.MainActivity
import com.ticwatch.recorder.R
import java.io.File
import java.util.Locale

/**
 * Foreground playback service so audio keeps playing with the screen off.
 * The UI binds to it for position updates while it is visible; playback
 * itself lives in the service and survives the activity being closed.
 */
class PlaybackService : Service() {

    companion object {
        private const val TAG = "PlaybackService"

        const val ACTION_PLAY = "com.ticwatch.recorder.action.PLAY"
        const val ACTION_TOGGLE = "com.ticwatch.recorder.action.TOGGLE"
        const val ACTION_STOP = "com.ticwatch.recorder.action.STOP"
        const val EXTRA_PATH = "path"
        const val EXTRA_SEEK_MS = "seek_ms"

        private const val CHANNEL_PLAYBACK = "playback"
        private const val NOTIFICATION_ID = 10

        /** Starts (or retargets) playback of [path] as a foreground service. */
        fun play(context: Context, path: String) {
            val intent = Intent(context, PlaybackService::class.java)
                .setAction(ACTION_PLAY)
                .putExtra(EXTRA_PATH, path)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    inner class LocalBinder : Binder() {
        val service: PlaybackService get() = this@PlaybackService
    }

    private var player: MediaPlayer? = null
    private var currentPath: String? = null
    private var durationMs = 0L
    private var speed = 1.0f
    private var resumeOnFocusGain = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null
    private val binder = LocalBinder()

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_PLAYBACK,
                getString(R.string.notif_channel_recording),
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = getString(R.string.notif_channel_recording_desc) }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> {
                val path = intent.getStringExtra(EXTRA_PATH)
                if (path != null) {
                    play(path)
                } else if (player == null) {
                    stopSelf()
                }
            }
            ACTION_TOGGLE -> togglePlayPause()
            ACTION_STOP -> stopPlayback()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    // ----------------------------------------------------------------- playback

    /** Opens [path] (or resumes it if already loaded) and starts playback. */
    fun play(path: String) {
        if (path == currentPath && player != null) {
            if (!player!!.isPlaying) player!!.start()
            startForeground(NOTIFICATION_ID, buildNotification())
            return
        }
        releasePlayer()
        if (!acquireAudioFocus()) {
            stopSelf()
            return
        }
        try {
            val newPlayer = MediaPlayer()
            newPlayer.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            newPlayer.setDataSource(path)
            newPlayer.setOnCompletionListener {
                // Finished naturally: tear down cleanly.
                handler.post { stopPlayback() }
            }
            newPlayer.prepare()
            durationMs = newPlayer.duration.toLong()
            newPlayer.start()
            applySpeedToPlayer(newPlayer)
            player = newPlayer
            currentPath = path
            val power = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ticwatch-recorder:play").apply {
                setReferenceCounted(false)
                acquire()
            }
            startForeground(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open $path", e)
            releasePlayer()
            stopSelf()
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            if (!acquireAudioFocus()) return
            p.start()
        }
        updateNotification()
    }

    fun pause() {
        player?.let { if (it.isPlaying) it.pause() }
        updateNotification()
    }

    fun seekTo(ms: Long) {
        player?.seekTo(ms.toInt().coerceIn(0, durationMs.toInt()))
    }

    fun seekBy(deltaMs: Long) {
        val p = player ?: return
        seekTo(p.currentPosition.toLong() + deltaMs)
    }

    fun setSpeed(value: Float) {
        speed = value
        applySpeedToPlayer(player)
    }

    private fun applySpeedToPlayer(p: MediaPlayer?) {
        if (p == null) return
        try {
            val wasPlaying = p.isPlaying
            p.playbackParams = p.playbackParams.setSpeed(speed)
            if (!wasPlaying) p.pause()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "setSpeed failed", e)
        }
    }

    // ------------------------------------------------------------ UI-facing API

    fun isPlaying(): Boolean = player?.isPlaying ?: false
    fun currentPosition(): Long = player?.currentPosition?.toLong() ?: 0L
    fun duration(): Long = durationMs
    fun currentPath(): String? = currentPath
    fun speed(): Float = speed
    fun isLoaded(): Boolean = player != null

    // ----------------------------------------------------------------- stopping

    fun stopPlayback() {
        releasePlayer()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releasePlayer() {
        player?.let {
            try {
                it.stop()
            } catch (_: Exception) {
            }
            it.release()
        }
        player = null
        currentPath = null
        durationMs = 0L
        releaseAudioFocus()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    // --------------------------------------------------------------- audio focus

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                val p = player
                if (p != null && p.isPlaying) {
                    p.pause()
                    resumeOnFocusGain = true
                    updateNotification()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> stopPlayback()
            AudioManager.AUDIOFOCUS_GAIN -> {
                val p = player
                if (resumeOnFocusGain && p != null && !p.isPlaying) {
                    resumeOnFocusGain = false
                    p.start()
                    updateNotification()
                }
            }
        }
    }

    private fun acquireAudioFocus(): Boolean {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener(focusChangeListener)
            .build()
        focusRequest = request
        return audioManager(request)
    }

    private fun audioManager(request: AudioFocusRequest): Boolean {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun releaseAudioFocus() {
        focusRequest?.let {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.abandonAudioFocusRequest(it)
        }
        focusRequest = null
        resumeOnFocusGain = false
    }

    // -------------------------------------------------------------- notifications

    private fun openMainPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun serviceActionPendingIntent(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(),
        Intent(this, PlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildNotification(): Notification {
        val name = currentPath?.let { File(it).name.removeSuffix(".m4a") }
            ?: getString(R.string.player_title)
        val playing = isPlaying()
        val builder = Notification.Builder(this, CHANNEL_PLAYBACK)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(if (playing) getString(R.string.player_title) else getString(R.string.notif_paused_title))
            .setContentText(name)
            .setContentIntent(openMainPendingIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        builder.addAction(
            Notification.Action.Builder(
                null,
                if (playing) getString(R.string.notif_action_pause)
                else getString(R.string.notif_action_resume),
                serviceActionPendingIntent(ACTION_TOGGLE)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                null,
                getString(R.string.notif_action_stop),
                serviceActionPendingIntent(ACTION_STOP)
            ).build()
        )
        return builder.build()
    }

    private fun updateNotification() {
        if (player == null) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification())
    }
}
