package com.handstrudel.aisong

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Downloads land through a `.part` file that never outlives a failure (2.11). */
class AISongTransferTest {
    private val dir: File = Files.createTempDirectory("ai-song-transfer").toFile().apply { deleteOnExit() }

    @Test fun aFinishedDownloadIsRenamedIntoPlace() {
        val to = File(dir, "v1.mp3")
        writeAtomically(to) { it.write(byteArrayOf(1, 2, 3)) }
        assertArrayEquals(byteArrayOf(1, 2, 3), to.readBytes())
        assertFalse(File(dir, "v1.mp3.part").exists())
    }

    @Test fun aDownloadCutOffHalfWayLeavesNothingBehind() {
        val to = File(dir, "v2.mp3")
        try {
            writeAtomically(to) { out ->
                out.write(ByteArray(1024))
                throw IOException("connection reset")
            }
            fail("the error is rethrown")
        } catch (e: IOException) {
            assertEquals("connection reset", e.message)
        }
        assertFalse("no temporary file is left in exports/", File(dir, "v2.mp3.part").exists())
        assertFalse(to.exists())
    }

    @Test fun cancellationAlsoCleansUp() {
        val to = File(dir, "v3.mp3")
        try {
            writeAtomically(to) { out ->
                out.write(1)
                throw kotlinx.coroutines.CancellationException("sheet closed")
            }
            fail("the cancellation is rethrown")
        } catch (_: kotlinx.coroutines.CancellationException) {
        }
        assertFalse(File(dir, "v3.mp3.part").exists())
    }

    @Test fun anEarlierFileIsReplacedOnlyByACompleteOne() {
        val to = File(dir, "v4.mp3").apply { writeBytes(byteArrayOf(9)) }
        runCatching { writeAtomically(to) { throw IOException("timeout") } }
        assertArrayEquals("a failed download keeps the earlier copy", byteArrayOf(9), to.readBytes())
        writeAtomically(to) { it.write(byteArrayOf(7, 7)) }
        assertTrue(to.isFile)
        assertArrayEquals(byteArrayOf(7, 7), to.readBytes())
    }
}
