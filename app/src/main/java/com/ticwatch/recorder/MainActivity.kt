package com.ticwatch.recorder

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import com.ticwatch.recorder.data.RecordingRepository
import com.ticwatch.recorder.recorder.RecordingService
import com.ticwatch.recorder.recovery.RecoveryManager
import com.ticwatch.recorder.util.Formatters
import com.ticwatch.recorder.util.Permissions
import java.io.File

/** Main screen: record / pause / stop plus entry points to library and settings. */
class MainActivity : Activity() {

    private lateinit var timerText: TextView
    private lateinit var statusText: TextView
    private lateinit var recordButton: Button
    private lateinit var pauseButton: Button

    private val uiHandler = Handler(Looper.getMainLooper())
    private val updateUi = object : Runnable {
        override fun run() {
            refreshUi()
            uiHandler.postDelayed(this, 250)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        timerText = findViewById(R.id.timer_text)
        statusText = findViewById(R.id.status_text)
        recordButton = findViewById(R.id.btn_record)
        pauseButton = findViewById(R.id.btn_pause)

        recordButton.setOnClickListener {
            val state = RecordingService.StateHolder.state
            if (state == RecordingService.State.IDLE) {
                if (Permissions.hasRecordAudio(this)) {
                    RecordingService.start(this)
                } else {
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
                }
            } else {
                RecordingService.send(this, RecordingService.ACTION_STOP)
            }
        }
        pauseButton.setOnClickListener {
            val state = RecordingService.StateHolder.state
            if (state == RecordingService.State.RECORDING) {
                RecordingService.send(this, RecordingService.ACTION_PAUSE)
            } else if (state == RecordingService.State.PAUSED) {
                RecordingService.send(this, RecordingService.ACTION_RESUME)
            }
        }
        findViewById<Button>(R.id.btn_library).setOnClickListener {
            startActivity(Intent(this, LibraryActivity::class.java))
        }
        findViewById<Button>(R.id.btn_settings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        recoverUnfinishedRecordings()
    }

    override fun onStart() {
        super.onStart()
        uiHandler.post(updateUi)
    }

    override fun onStop() {
        super.onStop()
        uiHandler.removeCallbacks(updateUi)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC) {
            if (grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            ) {
                RecordingService.start(this)
            } else {
                Toast.makeText(this, R.string.mic_permission_denied, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun refreshUi() {
        val state = RecordingService.StateHolder.state
        val elapsed = RecordingService.StateHolder.elapsedMs
        timerText.text = Formatters.elapsed(elapsed)
        when (state) {
            RecordingService.State.IDLE -> {
                statusText.text = getString(R.string.status_ready)
                recordButton.text = getString(R.string.btn_record)
                pauseButton.visibility = android.view.View.GONE
            }
            RecordingService.State.RECORDING -> {
                statusText.text = getString(R.string.status_recording)
                recordButton.text = getString(R.string.btn_stop)
                pauseButton.text = getString(R.string.btn_pause)
                pauseButton.visibility = android.view.View.VISIBLE
            }
            RecordingService.State.PAUSED -> {
                statusText.text = getString(R.string.status_paused)
                recordButton.text = getString(R.string.btn_stop)
                pauseButton.text = getString(R.string.btn_resume)
                pauseButton.visibility = android.view.View.VISIBLE
            }
        }
    }

    /** Best-effort crash recovery: scan for unfinished sessions and merge what survived. */
    private fun recoverUnfinishedRecordings() {
        val inProgress = File(
            RecordingRepository.inProgressDir(this).parentFile ?: return,
            RecordingRepository.IN_PROGRESS_FOLDER
        )
        val sessions = inProgress.listFiles { d -> d.isDirectory } ?: return
        if (sessions.isEmpty()) return

        Thread {
            try {
                val result = RecoveryManager.recoverAll(this)
                uiHandler.post {
                    if (result.recovered.isNotEmpty()) {
                        Toast.makeText(
                            this,
                            getString(R.string.recovery_recovered, result.recovered.size),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    if (result.keptUnrecoverable.isNotEmpty()) {
                        Toast.makeText(
                            this,
                            R.string.recovery_kept_parts,
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            } catch (_: Exception) {
                // Recovery is best-effort only; never block the UI on failure.
            }
        }.start()
    }

    private companion object {
        const val REQUEST_MIC = 100
    }
}
