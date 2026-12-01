package com.ticwatch.recorder

import com.ticwatch.recorder.data.RecordingRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RecordingRepositoryTest {

    @Test
    fun `sanitize strips filesystem unsafe characters`() {
        assertEquals("My File", RecordingRepository.sanitizeName("My File"))
        assertEquals("My File bad", RecordingRepository.sanitizeName("My File: *bad?"))
        assertEquals("a-b_c.d", RecordingRepository.sanitizeName("a-b_c.d"))
        assertEquals("Meeting Notes 3", RecordingRepository.sanitizeName("Meeting / Notes 3"))
    }

    @Test
    fun `sanitize trims and limits length`() {
        assertEquals("hello", RecordingRepository.sanitizeName("  hello  "))
        assertEquals(80, RecordingRepository.sanitizeName("x".repeat(200)).length)
        assertEquals("", RecordingRepository.sanitizeName("   "))
    }

    @Test
    fun `session and recovered names are distinct and stable`() {
        val session = RecordingRepository.newSessionName()
        assertTrue(session.startsWith("Recording "))
        val recovered = RecordingRepository.newRecoveredName()
        assertTrue(recovered.startsWith("Recovered "))
        assertNotEquals(session, recovered)
    }

    @Test
    fun `uniqueFile avoids collisions with numbered suffixes`() {
        val dir = createTempDir("names")
        try {
            assertEquals("A.m4a", RecordingRepository.uniqueFile(dir, "A.m4a").name)
            File(dir, "A.m4a").writeBytes(ByteArray(1))
            assertEquals("A (2).m4a", RecordingRepository.uniqueFile(dir, "A.m4a").name)
            File(dir, "A (2).m4a").writeBytes(ByteArray(1))
            assertEquals("A (3).m4a", RecordingRepository.uniqueFile(dir, "A.m4a").name)
            // An "avoid" file (the current file being renamed) is returned as-is.
            val current = File(dir, "A.m4a")
            assertEquals(current, RecordingRepository.uniqueFile(dir, "A.m4a", avoid = current))
            assertFalse(RecordingRepository.uniqueFile(dir, "B.m4a").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
