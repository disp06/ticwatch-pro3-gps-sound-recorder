package com.ticwatch.recorder

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView

/** Settings: AAC bitrate selection (48 kbps default / 64 kbps maximum). */
class SettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        val prefs = getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        val current = prefs.getInt(KEY_BITRATE, DEFAULT_BITRATE)

        val group = findViewById<RadioGroup>(R.id.bitrate_group)
        val rb48 = findViewById<RadioButton>(R.id.bitrate_48)
        val rb64 = findViewById<RadioButton>(R.id.bitrate_64)
        if (current >= MAX_BITRATE) rb64.isChecked = true else rb48.isChecked = true

        group.setOnCheckedChangeListener { _, checkedId ->
            val value = if (checkedId == R.id.bitrate_64) MAX_BITRATE else DEFAULT_BITRATE
            prefs.edit().putInt(KEY_BITRATE, value).apply()
        }
    }

    companion object {
        const val PREFS_FILE = "settings"
        const val KEY_BITRATE = "bitrate"
        const val DEFAULT_BITRATE = 48_000
        const val MAX_BITRATE = 64_000
    }
}
