package com.ticwatch.recorder.recovery

import android.content.Context
import android.media.MediaMetadataRetriever
import com.ticwatch.recorder.data.RecordingRepository
import com.ticwatch.recorder.recorder.SegmentMerger
import java.io.File

/**
 * Best-effort crash recovery. Scans `.inprogress/session_*` directories for `.part`
 * segment files; every segment finalized by MediaRecorder before the crash carries a
 * complete `moov` atom and can be merged into a playable recording. The single segment
 * that was being written at the moment of the crash has no `moov` atom and cannot be
 * indexed reliably, so it is kept on disk and reported to the user.
 */
object RecoveryManager {

    data class Result(val recovered: List<File>, val keptUnrecoverable: List<File>)

    fun recoverAll(context: Context): Result {
        val recovered = ArrayList<File>()
        val kept = ArrayList<File>()
        val inProgress = RecordingRepository.inProgressDir(context)
        val sessions = inProgress.listFiles { d -> d.isDirectory } ?: return Result(recovered, kept)

        for (session in sessions) {
            val parts = session.listFiles { f -> f.isFile && f.name.endsWith(".part") }
                ?.sortedBy { it.name } ?: emptyList()
            if (parts.isEmpty()) {
                session.deleteRecursively()
                continue
            }
            val valid = ArrayList<File>()
            val invalid = ArrayList<File>()
            for (part in parts) {
                if (RecoveryEngine.hasMoovAtom(part)) valid.add(part) else invalid.add(part)
            }
            if (valid.isEmpty()) {
                // Nothing salvageable: keep the raw .part files for the user, per spec.
                kept.addAll(invalid)
                continue
            }
            val output = RecordingRepository.uniqueFile(
                RecordingRepository.recordingsDir(context),
                RecordingRepository.newRecoveredName() + ".m4a"
            )
            if (SegmentMerger.merge(valid, output)) {
                recovered.add(output)
                valid.forEach { it.delete() }
            } else {
                kept.addAll(valid)
            }
            kept.addAll(invalid)
            // Only delete the session folder once everything inside was handled.
            if (invalid.isEmpty() && recovered.contains(output)) {
                session.deleteRecursively()
            }
        }
        return Result(recovered, kept)
    }

    /** Approximate duration of a recovered file, for the summary toast. */
    fun durationMs(file: File): Long = try {
        val retriever = MediaMetadataRetriever()
        retriever.setDataSource(file.absolutePath)
        val d = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
        retriever.release()
        d
    } catch (_: Exception) {
        0L
    }
}
