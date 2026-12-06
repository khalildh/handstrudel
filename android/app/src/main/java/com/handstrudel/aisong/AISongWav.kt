package com.handstrudel.aisong

import com.handstrudel.capture.WavFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/**
 * The WAV side of the AI song source (docs/ai-songs.md 3.2, 3.3): RIFF WAVE, PCM 16-bit
 * little-endian, interleaved, 1 or 2 channels, 44 100 or 48 000 Hz. Pure JVM, so the header,
 * the size and duration arithmetic and the resampling are unit tested; only the MediaCodec
 * decode that feeds it ([AISongSourceAudio]) needs a device.
 *
 * The header is the existing helper in `capture/LoopCapture.kt` ([WavFile.header]).
 */
object AISongWav {
    const val HEADER_BYTES = 44
    const val TARGET_RATE = 44_100
    val ACCEPTED_RATES = setOf(44_100, 48_000)

    /** Bytes of a WAV holding [frames] frames of 16-bit PCM. */
    fun fileBytes(frames: Long, channels: Int): Long = HEADER_BYTES + frames * channels * 2L

    fun seconds(frames: Long, sampleRate: Int): Double = frames.toDouble() / sampleRate

    /** The rate the WAV is written at: the source's own when accepted, else 44 100 (resampled). */
    fun outputRate(sourceRate: Int): Int = if (sourceRate in ACCEPTED_RATES) sourceRate else TARGET_RATE

    /** Frames an input of [inputFrames] at [fromRate] has after resampling to [toRate]. */
    fun resampledFrames(inputFrames: Long, fromRate: Int, toRate: Int): Long =
        if (fromRate == toRate) inputFrames else Math.floorDiv(inputFrames * toRate, fromRate.toLong())

    /**
     * Streams interleaved 16-bit PCM into a WAV file: a placeholder header first, the real one
     * written by [finish] once the frame count is known. Channels must be 1 or 2. When the
     * source rate is not accepted, samples are resampled linearly to 44 100 Hz on the way in.
     */
    class Writer(private val file: File, val channels: Int, val sourceRate: Int) {
        init {
            require(channels == 1 || channels == 2) { "AI song sources have one or two channels." }
            require(sourceRate > 0) { "Unknown sample rate." }
        }

        val sampleRate: Int = outputRate(sourceRate)
        private val out = FileOutputStream(file)
        private val resampler: LinearResampler? = if (sampleRate != sourceRate) LinearResampler(channels, sourceRate, sampleRate) else null
        var frames: Long = 0
            private set
        private var finished = false

        init {
            out.write(WavFile.header(0, sampleRate, channels))
        }

        /** Interleaved samples; [count] is a multiple of [channels]. */
        fun write(samples: ShortArray, count: Int = samples.size) {
            check(!finished)
            val chunk = resampler?.process(samples, count) ?: samples.copyOf(count)
            val bytes = ByteArray(chunk.size * 2)
            for (i in chunk.indices) {
                val v = chunk[i].toInt()
                bytes[2 * i] = (v and 0xFF).toByte()
                bytes[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
            }
            out.write(bytes)
            frames += chunk.size / channels
        }

        /** Writes the final header and closes the file. Returns the frame count. */
        fun finish(): Long {
            if (finished) return frames
            finished = true
            out.flush()
            out.close()
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(0)
                raf.write(WavFile.header(frames, sampleRate, channels))
            }
            if (file.length() != fileBytes(frames, channels)) throw IOException("The WAV file is incomplete.")
            return frames
        }

        /** Closes without finishing (an error or a cancel); the caller deletes the file. */
        fun abandon() {
            if (finished) return
            finished = true
            runCatching { out.close() }
        }
    }

    /**
     * Linear interpolation between neighbouring frames, stateful across chunks. Good enough for a
     * source a generative model re-renders; used only for rates other than 44.1 and 48 kHz.
     */
    class LinearResampler(private val channels: Int, private val fromRate: Int, private val toRate: Int) {
        private val step = fromRate.toDouble() / toRate
        /** Position of the next output frame, in input frames from the start of the next chunk (−1 is [previous]). */
        private var position = 0.0
        private var previous: ShortArray? = null

        fun process(samples: ShortArray, count: Int): ShortArray {
            val inFrames = count / channels
            if (inFrames == 0) return ShortArray(0)
            // Frame i of the virtual stream: -1 is the last frame of the previous chunk.
            fun sample(frame: Int, ch: Int): Int =
                if (frame < 0) previous!![ch].toInt() else samples[frame * channels + ch].toInt()
            val output = ArrayList<Short>(((inFrames + 1) / step).toInt() + 2)
            var pos = position
            while (pos <= inFrames - 1) {
                val i = kotlin.math.floor(pos).toInt()
                val frac = pos - i
                for (ch in 0 until channels) {
                    val a = sample(i, ch)
                    val b = if (frac == 0.0) a else sample(i + 1, ch)
                    output += (a + (b - a) * frac).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
                pos += step
            }
            // In the next chunk's frames, this chunk's last frame is −1.
            position = pos - inFrames
            previous = ShortArray(channels) { ch -> samples[(inFrames - 1) * channels + ch] }
            return output.toShortArray()
        }
    }
}
