package com.handstrudel.aisong

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The WAV source (docs/ai-songs.md 3.2, 3.3): header, size and duration arithmetic, resampling. */
class AISongWavTest {
    private fun temp(): File = File.createTempFile("ai-song", ".wav").apply { deleteOnExit() }

    private class Header(bytes: ByteArray) {
        private val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val riff = String(bytes, 0, 4)
        val riffSize = b.getInt(4)
        val wave = String(bytes, 8, 4)
        val fmt = String(bytes, 12, 4)
        val fmtSize = b.getInt(16)
        val format = b.getShort(20).toInt()
        val channels = b.getShort(22).toInt()
        val rate = b.getInt(24)
        val byteRate = b.getInt(28)
        val blockAlign = b.getShort(32).toInt()
        val bits = b.getShort(34).toInt()
        val data = String(bytes, 36, 4)
        val dataSize = b.getInt(40)
    }

    @Test fun arithmetic() {
        assertEquals(44, AISongWav.HEADER_BYTES)
        // The fixture's source size: 1 874 400 stereo frames (about 42.5 s at 44.1 kHz).
        assertEquals(7_497_644L, AISongWav.fileBytes(1_874_400, 2))
        assertEquals(42.5, AISongWav.seconds(1_874_250, 44_100), 1e-9)
        assertEquals(44L + 44_100 * 2, AISongWav.fileBytes(44_100, 1))
        // The largest allowed source fits under max_bytes (60 s stereo at 48 kHz).
        assertTrue(AISongWav.fileBytes(60L * 48_000, 2) <= 12_582_912)
        assertEquals(44_100, AISongWav.outputRate(44_100))
        assertEquals(48_000, AISongWav.outputRate(48_000))
        assertEquals(44_100, AISongWav.outputRate(22_050))
        assertEquals(44_100, AISongWav.outputRate(96_000))
        assertEquals(88_200L, AISongWav.resampledFrames(44_100, 22_050, 44_100))
        assertEquals(44_100L, AISongWav.resampledFrames(96_000, 96_000, 44_100))
        assertEquals(1_000L, AISongWav.resampledFrames(1_000, 48_000, 48_000))
    }

    @Test fun monoFile() {
        val file = temp()
        val w = AISongWav.Writer(file, channels = 1, sourceRate = 44_100)
        w.write(shortArrayOf(0, 1, -1, Short.MAX_VALUE, Short.MIN_VALUE))
        w.write(shortArrayOf(7, 8, 9), count = 2)
        assertEquals(7L, w.finish())
        val bytes = file.readBytes()
        assertEquals(AISongWav.fileBytes(7, 1), bytes.size.toLong())
        val h = Header(bytes)
        assertEquals("RIFF", h.riff)
        assertEquals(bytes.size - 8, h.riffSize)
        assertEquals("WAVE", h.wave)
        assertEquals("fmt ", h.fmt)
        assertEquals(16, h.fmtSize)
        assertEquals(1, h.format)
        assertEquals(1, h.channels)
        assertEquals(44_100, h.rate)
        assertEquals(88_200, h.byteRate)
        assertEquals(2, h.blockAlign)
        assertEquals(16, h.bits)
        assertEquals("data", h.data)
        assertEquals(14, h.dataSize)
        val pcm = ByteBuffer.wrap(bytes, 44, 14).order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(7) { pcm.short }
        assertArrayEquals(shortArrayOf(0, 1, -1, Short.MAX_VALUE, Short.MIN_VALUE, 7, 8), samples)
    }

    @Test fun stereoFileAt48k() {
        val file = temp()
        val w = AISongWav.Writer(file, channels = 2, sourceRate = 48_000)
        w.write(ShortArray(2 * 480) { (it % 100).toShort() })
        assertEquals(480L, w.finish())
        assertEquals("finish is idempotent", 480L, w.finish())
        val h = Header(file.readBytes())
        assertEquals(2, h.channels)
        assertEquals(48_000, h.rate)
        assertEquals(192_000, h.byteRate)
        assertEquals(4, h.blockAlign)
        assertEquals(1_920, h.dataSize)
        assertEquals(AISongWav.fileBytes(480, 2), file.length())
        assertEquals(0.01, AISongWav.seconds(480, h.rate), 1e-12)
    }

    @Test fun anOddRateIsResampledTo44k() {
        val file = temp()
        val w = AISongWav.Writer(file, channels = 2, sourceRate = 22_050)
        assertEquals(44_100, w.sampleRate)
        // One second in uneven chunks.
        var written = 0
        for (size in listOf(1_000, 7, 5_000, 16_043)) {
            w.write(ShortArray(size * 2) { 1_000 }, size * 2)
            written += size
        }
        assertEquals(22_050, written)
        val frames = w.finish()
        // Linear interpolation stops at the last input frame: 2 × 22 050 − 1 output frames.
        assertEquals(44_099L, frames)
        assertEquals(44_100, Header(file.readBytes()).rate)
        assertEquals(AISongWav.fileBytes(frames, 2), file.length())
    }

    @Test fun resamplingInterpolatesAcrossChunks() {
        val r = AISongWav.LinearResampler(channels = 1, fromRate = 1, toRate = 2)
        val first = r.process(shortArrayOf(0, 100), 2)
        val second = r.process(shortArrayOf(200, 300), 2)
        assertArrayEquals(shortArrayOf(0, 50, 100), first)
        assertArrayEquals("the frame between chunks is interpolated too", shortArrayOf(150, 200, 250, 300), second)

        val stereo = AISongWav.LinearResampler(channels = 2, fromRate = 2, toRate = 1)
        assertArrayEquals(shortArrayOf(1, -1, 3, -3), stereo.process(shortArrayOf(1, -1, 2, -2, 3, -3, 4, -4), 8))
        assertArrayEquals(shortArrayOf(5, -5), stereo.process(shortArrayOf(5, -5, 6, -6), 4))
    }

    @Test fun onlyOneOrTwoChannels() {
        try {
            AISongWav.Writer(temp(), channels = 6, sourceRate = 48_000)
            fail()
        } catch (_: IllegalArgumentException) {
        }
    }
}
