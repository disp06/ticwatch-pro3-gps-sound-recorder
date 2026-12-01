package com.ticwatch.recorder.recorder

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Concatenates completed AAC/MP4 segment files (all containing the same audio track
 * configuration) into one final MP4 file by copying samples with MediaExtractor /
 * MediaMuxer. Runs on a worker thread; used both for normal stop and crash recovery.
 */
object SegmentMerger {

    private val SAMPLE_BUFFER_SIZE = 1 shl 20

    /** Merges [segments] in order into [output]; returns true on success. */
    fun merge(segments: List<File>, output: File): Boolean {
        if (segments.isEmpty()) return false
        output.parentFile?.mkdirs()
        if (output.exists()) output.delete()

        val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        val extractor = MediaExtractor()
        val buffer = ByteBuffer.allocateDirect(SAMPLE_BUFFER_SIZE)
        val info = MediaCodec.BufferInfo()
        var audioTrack = -1
        try {
            for (segment in segments) {
                extractor.setDataSource(segment.absolutePath)
                var segmentAudioTrack = -1
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        segmentAudioTrack = i
                        break
                    }
                }
                if (segmentAudioTrack < 0) {
                    throw IllegalStateException("No audio track in ${segment.name}")
                }
                if (audioTrack < 0) {
                    audioTrack = muxer.addTrack(extractor.getTrackFormat(segmentAudioTrack))
                    muxer.start()
                }
                extractor.selectTrack(segmentAudioTrack)
                extractor.seekTo(0, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                while (true) {
                    info.offset = 0
                    info.size = extractor.readSampleData(buffer, 0)
                    if (info.size < 0) break
                    info.presentationTimeUs = extractor.sampleTime
                    info.flags = extractor.sampleFlags
                    muxer.writeSampleData(audioTrack, buffer, info)
                    if (!extractor.advance()) break
                }
                extractor.unselectTrack(segmentAudioTrack)
            }
            muxer.stop()
            return true
        } catch (e: Exception) {
            try {
                muxer.stop()
            } catch (_: Exception) {
            }
            output.delete()
            return false
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
            try {
                muxer.release()
            } catch (_: Exception) {
            }
        }
    }
}
