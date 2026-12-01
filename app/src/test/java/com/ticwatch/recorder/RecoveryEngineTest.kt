package com.ticwatch.recorder

import com.ticwatch.recorder.recovery.RecoveryEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class RecoveryEngineTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val buffer = ByteBuffer.allocate(8 + payload.size)
        buffer.putInt(8 + payload.size)
        buffer.put(type.toByteArray(Charsets.ISO_8859_1))
        buffer.put(payload)
        return buffer.array()
    }

    private fun concat(vararg arrays: ByteArray): ByteArray =
        arrays.reduce { a, b -> a + b }

    @Test
    fun `walks top level atoms`() {
        val bytes = concat(
            box("ftyp", ByteArray(8)),
            box("free", ByteArray(0)),
            box("mdat", ByteArray(16))
        )
        assertEquals(listOf("ftyp", "free", "mdat"), RecoveryEngine.topLevelAtomTypes(bytes))
    }

    @Test
    fun `detects moov atom`() {
        val bytes = concat(box("ftyp", ByteArray(4)), box("moov", ByteArray(8)))
        assertTrue(RecoveryEngine.hasMoovAtom(bytes))
    }

    @Test
    fun `missing moov means unrecoverable`() {
        val bytes = concat(box("ftyp", ByteArray(4)), box("mdat", ByteArray(64)))
        assertFalse(RecoveryEngine.hasMoovAtom(bytes))
    }

    @Test
    fun `handles size zero extending to end of file`() {
        val header = ByteBuffer.allocate(8)
        header.putInt(0) // size 0 = extends to end of file
        header.put("mdat".toByteArray(Charsets.ISO_8859_1))
        val bytes = concat(box("ftyp", ByteArray(4)), header.array() + ByteArray(32))
        assertEquals(listOf("ftyp", "mdat"), RecoveryEngine.topLevelAtomTypes(bytes))
    }

    @Test
    fun `handles truncated stream safely`() {
        val full = box("moov", ByteArray(16))
        val truncated = full.copyOf(full.size - 4) // cut mid-atom, size says larger
        assertFalse(RecoveryEngine.hasMoovAtom(truncated))
        assertEquals(0, RecoveryEngine.topLevelAtomTypes(ByteArray(4)).size)
        assertEquals(0, RecoveryEngine.topLevelAtomTypes(ByteArray(0)).size)
    }

    @Test
    fun `streaming file variant matches byte variant`() {
        val dir = createTempDir("mp4test")
        try {
            val complete = File(dir, "complete.part")
            complete.writeBytes(concat(box("ftyp", ByteArray(4)), box("moov", ByteArray(8))))
            assertTrue(RecoveryEngine.hasMoovAtom(complete))

            val incomplete = File(dir, "incomplete.part")
            incomplete.writeBytes(concat(box("ftyp", ByteArray(4)), box("mdat", ByteArray(999))))
            assertFalse(RecoveryEngine.hasMoovAtom(incomplete))

            // A file truncated mid-moov must not be reported as recoverable.
            val moovOnly = box("moov", ByteArray(64))
            val cut = File(dir, "cut.part")
            cut.writeBytes(concat(box("ftyp", ByteArray(4)), moovOnly.copyOf(moovOnly.size - 10)))
            assertFalse(RecoveryEngine.hasMoovAtom(cut))
        } finally {
            dir.deleteRecursively()
        }
    }
}
