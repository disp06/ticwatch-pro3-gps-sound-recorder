package com.ticwatch.recorder.recovery

import java.io.File
import java.io.RandomAccessFile

/**
 * MP4-aware best-effort recovery helpers.
 *
 * An MP4/M4A file written by MediaRecorder only becomes playable once the `moov`
 * (index) atom is written at the very end of recording. A `.part` file that still
 * contains a valid `moov` atom is recoverable as-is; one that was cut mid-write
 * (process killed between samples and finalization) cannot be indexed without
 * complex reconstruction and is kept for the user instead.
 */
object RecoveryEngine {

    /**
     * Walks the top-level MP4 atom chain of [bytes] and returns the atom types found.
     * Stops safely on truncated or malformed input.
     */
    fun topLevelAtomTypes(bytes: ByteArray): List<String> {
        val types = ArrayList<String>()
        var pos = 0
        val len = bytes.size
        while (pos + 8 <= len) {
            var size = readU32(bytes, pos).toLong()
            val type = String(bytes, pos + 4, 4, Charsets.ISO_8859_1)
            var header = 8
            if (size == 1L) {
                // 64-bit extended size follows the 8-byte header.
                if (pos + 16 > len) break
                size = readU64(bytes, pos + 8)
                header = 16
            } else if (size == 0L) {
                // Box extends to end of file.
                size = (len - pos).toLong()
            }
            if (size < header || pos + size > len) break // malformed or truncated; stop the walk
            types.add(type)
            pos += size.toInt()
            if (pos < 0) break // overflow guard
        }
        return types
    }

    /** True if a complete `moov` atom exists in the top-level atom chain. */
    fun hasMoovAtom(bytes: ByteArray): Boolean = "moov" in topLevelAtomTypes(bytes)

    /** Streaming variant of [hasMoovAtom] for large files on disk. */
    fun hasMoovAtom(file: File): Boolean {
        if (!file.isFile) return false
        RandomAccessFile(file, "r").use { raf ->
            var pos = 0L
            val len = file.length()
            while (pos + 8 <= len) {
                raf.seek(pos)
                val header = ByteArray(8)
                if (raf.read(header) < 8) return false
                var size = readU32(header, 0).toLong()
                val type = String(header, 4, 4, Charsets.ISO_8859_1)
                var headerSize = 8L
                if (size == 1L) {
                    val extended = ByteArray(8)
                    if (raf.read(extended) < 8) return false
                    size = readU64(extended, 0)
                    headerSize = 16L
                } else if (size == 0L) {
                    size = len - pos
                }
                if (size < headerSize || pos + size > len) return false // truncated atom chain
                if (type == "moov") return true
                pos += size
            }
            return false
        }
    }

    private fun readU32(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private fun readU64(bytes: ByteArray, offset: Int): Long {
        var value = 0L
        for (i in 0 until 8) {
            value = (value shl 8) or (bytes[offset + i].toLong() and 0xFF)
        }
        return value
    }
}
