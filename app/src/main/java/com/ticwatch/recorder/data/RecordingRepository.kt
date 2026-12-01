package com.ticwatch.recorder.data

import android.content.Context
import android.media.MediaMetadataRetriever
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** A single finished recording in the library. */
data class Recording(
    val file: File,
    val displayName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val createdAtMs: Long,
)

/** Access to the recordings directory and library operations. */
object RecordingRepository {

    const val FOLDER_NAME = "Recordings"
    const val IN_PROGRESS_FOLDER = ".inprogress"
    private const val EXTENSION = ".m4a"

    /** App-specific external storage: /sdcard/Android/data/com.ticwatch.recorder/files/Recordings */
    fun recordingsDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: File(context.filesDir, "external")
        return File(base, FOLDER_NAME).apply { mkdirs() }
    }

    fun inProgressDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: File(context.filesDir, "external")
        return File(base, IN_PROGRESS_FOLDER).apply { mkdirs() }
    }

    fun list(context: Context): List<Recording> {
        return recordingsDir(context)
            .listFiles { f -> f.isFile && f.name.endsWith(EXTENSION) }
            ?.map { toRecording(it) }
            ?.sortedByDescending { it.createdAtMs }
            ?: emptyList()
    }

    fun toRecording(file: File): Recording = Recording(
        file = file,
        displayName = file.name.removeSuffix(EXTENSION),
        durationMs = readDurationMs(file),
        sizeBytes = file.length(),
        createdAtMs = file.lastModified(),
    )

    private fun readDurationMs(file: File): Long = try {
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(file.absolutePath)
        val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        retriever.release()
        duration
    } catch (_: Exception) {
        0L
    }

    fun delete(recording: Recording): Boolean = recording.file.delete()

    /** Renames a recording; sanitizes the new name and keeps the .m4a extension. Returns true on success. */
    fun rename(recording: Recording, newNameRaw: String): Boolean {
        val clean = sanitizeName(newNameRaw)
        if (clean.isEmpty()) return false
        val parent = recording.file.parentFile ?: return false
        val target = uniqueFile(parent, "$clean$EXTENSION", avoid = recording.file)
        if (target == recording.file) return true
        return recording.file.renameTo(target)
    }

    /** Timestamp-based name for a new recording, e.g. "Recording 2026-12-01 14-30-05". */
    fun newSessionName(now: Date = Date()): String =
        "Recording " + SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(now)

    /** "Recovered 2026-12-01 14-30" style name for crash-recovered files. */
    fun newRecoveredName(now: Date = Date()): String =
        "Recovered " + SimpleDateFormat("yyyy-MM-dd HH-mm", Locale.US).format(now)

    /** Removes filesystem-unsafe characters, collapses whitespace; keeps letters, digits, spaces, -_. */
    fun sanitizeName(raw: String): String =
        raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "")
            .replace(Regex("\\s+"), " ")
            .take(80)

    /** Returns dir/name, or dir/name (2).ext, (3)... if the file already exists. */
    fun uniqueFile(dir: File, fileName: String, avoid: File? = null): File {
        var candidate = File(dir, fileName)
        if (avoid != null && candidate == avoid) return candidate
        val base = candidate.nameWithoutExtension
        val ext = candidate.extension
        var index = 2
        while (candidate.exists()) {
            candidate = File(dir, "$base ($index).$ext")
            index++
        }
        return candidate
    }
}
