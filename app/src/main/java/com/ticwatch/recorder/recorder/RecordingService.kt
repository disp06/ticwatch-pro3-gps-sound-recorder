package com.ticwatch.recorder.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaRecorder
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.ticwatch.recorder.MainActivity
import com.ticwatch.recorder.R
import com.ticwatch.recorder.data.RecordingRepository
import com.ticwatch.recorder.recovery.RecoveryEngine
import com.ticwatch.recorder.util.Formatters
import com.ticwatch.recorder.util.Permissions
import java.io.File
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Foreground recording service.
 *
 * Strategy for long recordings and crash resilience: audio is captured in 15-minute
 * MP4 segments (also rotated whenever pause is pressed). Each segment is finalized by
 * MediaRecorder and therefore independently playable, so a crash or process kill can
 * never lose more than the segment being written at that moment. On stop the segments
 * are losslessly merged into one `.m4a` file by [SegmentMerger].
 */
class RecordingService : Service() {

    enum class State { IDLE, RECORDING, PAUSED }

    /** Process-wide state polled by the UI every few hundred ms. */
    object StateHolder {
        @Volatile var state: State = State.IDLE
        @Volatile var elapsedMs: Long = 0L
        @Volatile var sessionId: Long = 0L
        private val listeners = CopyOnWriteArrayList<() -> Unit>()

        fun addListener(listener: () -> Unit) { listeners.add(listener) }
        fun removeListener(listener: () -> Unit) { listeners.remove(listener) }
        fun notifyChanged() { listeners.forEach { it() } }
    }

    companion object {
        private const val TAG = "RecordingService"

        const val ACTION_START = "com.ticwatch.recorder.action.START"
        const val ACTION_PAUSE = "com.ticwatch.recorder.action.PAUSE"
        const val ACTION_RESUME = "com.ticwatch.recorder.action.RESUME"
        const val ACTION_STOP = "com.ticwatch.recorder.action.STOP"

        private const val CHANNEL_RECORDING = "recording"
        private const val CHANNEL_ALERTS = "alerts"
        private const val NOTIFICATION_ID_RECORD = 1
        private const val NOTIFICATION_ID_ALERT = 2

        private const val TICK_MS = 1000L
        private const val SEGMENT_ROTATE_MS = 15 * 60 * 1000L
        private const val WARN_BATTERY_PCT = 15
        private const val STOP_BATTERY_PCT = 5
        private const val WARN_STORAGE_BYTES = 300L * 1024 * 1024
        private const val STOP_STORAGE_BYTES = 100L * 1024 * 1024

        fun start(context: Context) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= 26) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun send(context: Context, action: String) {
            context.startService(Intent(context, RecordingService::class.java).setAction(action))
        }
    }

    private lateinit var audioManager: AudioManager
    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())

    private var recorder: MediaRecorder? = null
    private var sessionDir: File? = null
    private var sessionName: String = ""
    private var segments = ArrayList<File>()
    private var segmentFile: File? = null
    private var segmentIndex = 0
    private var finalizedMs = 0L
    private var segmentStartRealtime = 0L

    private var wakeLock: PowerManager.WakeLock? = null
    private var focusRequest: AudioFocusRequest? = null
    private var resumeOnFocusGain = false
    private var lowBatteryWarned = false
    private var lowStorageWarned = false

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (StateHolder.state == State.IDLE) return
            StateHolder.elapsedMs = currentElapsedMs()
            StateHolder.notifyChanged()
            updateNotification()
            checkDeviceGuards()
            maybeRotateSegment()
            handler.postDelayed(this, TICK_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        prefs = getSharedPreferences("settings", Context.MODE_PRIVATE)
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                // Must always promote to foreground promptly when started via
                // startForegroundService(), even if recording cannot begin.
                startForeground(NOTIFICATION_ID_RECORD, buildNotification())
                if (!beginRecording()) {
                    cleanupSession()
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
            ACTION_PAUSE -> if (StateHolder.state == State.RECORDING) pauseRecording()
            ACTION_RESUME -> if (StateHolder.state == State.PAUSED) resumeRecording()
            ACTION_STOP -> finalizeAndStop(reason = null)
            else -> if (StateHolder.state == State.IDLE) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Last-ditch effort if the system tears the service down while active.
        if (StateHolder.state != State.IDLE) {
            finalizeAndStop(reason = null)
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- recording

    private fun beginRecording(): Boolean {
        if (!Permissions.hasRecordAudio(this)) {
            Log.w(TAG, "RECORD_AUDIO permission missing; cannot record")
            return false
        }
        if (!acquireAudioFocus()) return false

        sessionName = RecordingRepository.newSessionName()
        sessionDir = File(
            RecordingRepository.inProgressDir(this),
            "session_" + System.currentTimeMillis()
        ).apply { mkdirs() }
        segments = ArrayList()
        segmentIndex = 0
        finalizedMs = 0L
        lowBatteryWarned = false
        lowStorageWarned = false

        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ticwatch-recorder:record").apply {
            setReferenceCounted(false)
            acquire()
        }

        if (!startSegment()) {
            return false
        }
        StateHolder.state = State.RECORDING
        StateHolder.elapsedMs = 0L
        StateHolder.sessionId = System.currentTimeMillis()
        StateHolder.notifyChanged()
        handler.post(tickRunnable)
        return true
    }

    /** Starts one MediaRecorder segment; returns false and releases resources on failure. */
    private fun startSegment(): Boolean {
        val rec = MediaRecorder()
        return try {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setAudioSamplingRate(32_000)
            rec.setAudioChannels(1)
            rec.setAudioEncodingBitRate(prefs.getInt("bitrate", 48_000))
            val file = File(sessionDir, String.format(Locale.US, "seg_%03d.part", segmentIndex))
            rec.setOutputFile(file.absolutePath)
            rec.setOnInfoListener { _, what, _ ->
                if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) {
                    handler.post { maybeRotateSegment() }
                }
            }
            rec.prepare()
            rec.start()
            recorder = rec
            segmentFile = file
            segmentStartRealtime = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start MediaRecorder segment", e)
            try {
                rec.stop()
            } catch (_: Exception) {
            }
            rec.release()
            recorder = null
            false
        }
    }

    /** Closes the current segment; call only when RECORDING. */
    private fun closeSegment(): Boolean {
        val rec = recorder ?: return false
        recorder = null
        val file = segmentFile
        segmentFile = null
        return try {
            rec.stop()
            rec.release()
            if (file != null) segments.add(file)
            finalizedMs += SystemClock.elapsedRealtime() - segmentStartRealtime
            true
        } catch (e: Exception) {
            // stop() fails if the segment ran shorter than the encoder window; discard it.
            Log.w(TAG, "Segment stop failed; discarding segment", e)
            rec.release()
            file?.delete()
            finalizedMs += SystemClock.elapsedRealtime() - segmentStartRealtime
            false
        }
    }

    private fun pauseRecording() {
        if (StateHolder.state != State.RECORDING) return
        closeSegment()
        StateHolder.state = State.PAUSED
        StateHolder.elapsedMs = finalizedMs
        StateHolder.notifyChanged()
        updateNotification()
    }

    private fun resumeRecording() {
        if (StateHolder.state != State.PAUSED) return
        segmentIndex++
        if (!startSegment()) {
            finalizeAndStop(reason = getString(R.string.notif_low_storage))
            return
        }
        StateHolder.state = State.RECORDING
        StateHolder.notifyChanged()
        updateNotification()
    }

    /** Rolls over to a fresh segment every [SEGMENT_ROTATE_MS] while recording. */
    private fun maybeRotateSegment() {
        if (StateHolder.state != State.RECORDING || recorder == null) return
        val segmentDuration = SystemClock.elapsedRealtime() - segmentStartRealtime
        if (segmentDuration < SEGMENT_ROTATE_MS) return
        closeSegment()
        segmentIndex++
        if (!startSegment()) {
            finalizeAndStop(reason = getString(R.string.notif_low_storage))
        }
    }

    /** Stops recording, merges all finalized segments and saves the final .m4a. */
    private fun finalizeAndStop(reason: String?) {
        if (StateHolder.state == State.RECORDING) closeSegment()
        handler.removeCallbacks(tickRunnable)

        val valid = segments.filter { RecoveryEngine.hasMoovAtom(it) }
        val totalMs = finalizedMs
        var saved: File? = null
        if (valid.isNotEmpty()) {
            val output = RecordingRepository.uniqueFile(
                RecordingRepository.recordingsDir(this),
                "$sessionName.m4a"
            )
            if (SegmentMerger.merge(valid, output)) saved = output
        }
        sessionDir?.deleteRecursively()
        cleanupSession()

        if (saved != null) {
            showSavedNotification(reason, saved, totalMs)
        } else {
            showAlert(getString(R.string.recording_error))
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupSession() {
        releaseAudioFocus()
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        recorder = null
        segmentFile = null
        sessionDir = null
        segments = ArrayList()
        StateHolder.state = State.IDLE
        StateHolder.elapsedMs = 0L
        StateHolder.notifyChanged()
    }

    private fun currentElapsedMs(): Long {
        val live = if (StateHolder.state == State.RECORDING && recorder != null) {
            SystemClock.elapsedRealtime() - segmentStartRealtime
        } else {
            0L
        }
        return finalizedMs + live
    }

    // ------------------------------------------------------------- device guards

    private fun checkDeviceGuards() {
        val batteryManager = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val pct = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val storageRoot = getExternalFilesDir(null) ?: filesDir
        val usable = storageRoot.usableSpace

        if (pct in 1..STOP_BATTERY_PCT) {
            finalizeAndStop(reason = "battery critically low ($pct%)")
            return
        }
        if (usable < STOP_STORAGE_BYTES) {
            finalizeAndStop(reason = "storage critically low")
            return
        }
        if (pct in 1..WARN_BATTERY_PCT && !lowBatteryWarned) {
            lowBatteryWarned = true
            showAlert(
                getString(R.string.notif_low_battery, pct, STOP_BATTERY_PCT)
            )
        }
        if (usable < WARN_STORAGE_BYTES && !lowStorageWarned) {
            lowStorageWarned = true
            showAlert(getString(R.string.notif_low_storage))
        }
    }

    // --------------------------------------------------------------- audio focus

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Incoming call / other app needs the mic: pause and keep the recording.
                if (StateHolder.state == State.RECORDING) {
                    pauseRecording()
                    resumeOnFocusGain = true
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnFocusGain = false
                if (StateHolder.state != State.IDLE) finalizeAndStop(reason = "audio focus lost")
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                if (resumeOnFocusGain && StateHolder.state == State.PAUSED) {
                    resumeOnFocusGain = false
                    resumeRecording()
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
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun releaseAudioFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
        resumeOnFocusGain = false
    }

    // -------------------------------------------------------------- notifications

    private fun createNotificationChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_RECORDING,
                getString(R.string.notif_channel_recording),
                NotificationManager.IMPORTANCE_LOW
            ).apply { description = getString(R.string.notif_channel_recording_desc) }
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                getString(R.string.notif_channel_alerts),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply { description = getString(R.string.notif_channel_alerts_desc) }
        )
    }

    private fun openMainPendingIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun serviceActionIntent(action: String): PendingIntent = PendingIntent.getService(
        this, action.hashCode(),
        Intent(this, RecordingService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildNotification(): Notification {
        val elapsed = Formatters.elapsed(currentElapsedMs())
        val recording = StateHolder.state == State.RECORDING
        val title = if (recording) getString(R.string.notif_recording_title)
        else getString(R.string.notif_paused_title)
        val builder = Notification.Builder(this, CHANNEL_RECORDING)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(title)
            .setContentText(elapsed)
            .setContentIntent(openMainPendingIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
        builder.addAction(
            Notification.Action.Builder(
                null,
                if (recording) getString(R.string.notif_action_pause)
                else getString(R.string.notif_action_resume),
                serviceActionIntent(if (recording) ACTION_PAUSE else ACTION_RESUME)
            ).build()
        )
        builder.addAction(
            Notification.Action.Builder(
                null,
                getString(R.string.notif_action_stop),
                serviceActionIntent(ACTION_STOP)
            ).build()
        )
        return builder.build()
    }

    private fun updateNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID_RECORD, buildNotification())
    }

    private fun showSavedNotification(reason: String?, saved: File, totalMs: Long) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val body = if (reason != null) {
            getString(R.string.notif_stopped_reason, reason) + " — " +
                getString(R.string.notif_saved_body, saved.name, Formatters.elapsed(totalMs))
        } else {
            getString(R.string.notif_saved_body, saved.name, Formatters.elapsed(totalMs))
        }
        val notification = Notification.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(getString(R.string.notif_saved))
            .setContentText(body)
            .setStyle(Notification.BigTextStyle().bigText(body))
            .setContentIntent(openMainPendingIntent())
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID_ALERT, notification)
    }

    private fun showAlert(message: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notification = Notification.Builder(this, CHANNEL_ALERTS)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(message)
            .setStyle(Notification.BigTextStyle().bigText(message))
            .setContentIntent(openMainPendingIntent())
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID_ALERT, notification)
    }
}
