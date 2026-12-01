package com.ticwatch.recorder.util

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager

/** Runtime permission helpers (framework APIs only, no AndroidX). */
object Permissions {

    fun hasRecordAudio(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
}
