package com.handstrudel.aisong

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.handstrudel.capture.drafts.DraftExport
import com.handstrudel.capture.drafts.MediaInfo
import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.drafts.RecordingDrafts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * Produces the source file of an AI song from a draft (docs/ai-songs.md 3.3, Android):
 * `DraftExport.make(audioOnly = true)` applies the saved trim and half speed and writes an M4A
 * under `cacheDir/exports`; for `wav` that file is decoded with MediaExtractor + MediaCodec to
 * 16-bit PCM and written by [AISongWav.Writer]. Everything runs off the main thread.
 * The decode loop needs a device; the WAV arithmetic is unit tested.
 */
object AISongSourceAudio {
    /** Cheap early answer for row 1 of 2.4. */
    suspend fun hasAudioTrack(drafts: RecordingDrafts, draft: RecordingDraft): Boolean =
        withContext(Dispatchers.IO) { MediaInfo.hasAudioTrack(drafts.videoFile(draft.id)) }

    private class Exported(
        override val file: File,
        override val format: AISongFormat,
        override val bytes: Long,
        override val seconds: Double,
        private val alsoRemove: File? = null,
    ) : AISongSourceFile {
        override fun remove() {
            file.delete()
            alsoRemove?.delete()
        }
    }

    suspend fun export(context: Context, drafts: RecordingDrafts, draft: RecordingDraft, format: AISongFormat): AISongSourceFile {
        val m4a = DraftExport.make(context, drafts, draft, audioOnly = true)
        try {
            return when (format) {
                AISongFormat.M4A -> {
                    val seconds = withContext(Dispatchers.IO) { m4aSeconds(m4a.file) } ?: throw IOException("Unreadable export.")
                    Exported(m4a.file, format, m4a.file.length(), seconds)
                }
                AISongFormat.WAV -> {
                    val wav = File(DraftExport.exportsDir(context), "HandStrudel-${UUID.randomUUID()}.wav")
                    try {
                        val (frames, rate) = withContext(Dispatchers.Default) { decodeToWav(m4a.file, wav) }
                        m4a.remove()
                        Exported(wav, format, wav.length(), AISongWav.seconds(frames, rate))
                    } catch (e: Throwable) {
                        wav.delete()
                        throw e
                    }
                }
            }
        } catch (e: Throwable) {
            m4a.remove()
            throw e
        }
    }

    private fun m4aSeconds(file: File): Double? {
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            (0 until extractor.trackCount).firstNotNullOfOrNull { i ->
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true && f.containsKey(MediaFormat.KEY_DURATION)) {
                    f.getLong(MediaFormat.KEY_DURATION) / 1_000_000.0
                } else null
            }
        } catch (_: Exception) {
            null
        } finally {
            extractor.release()
        }
    }

    /** Decodes the first audio track of [input] into a 16-bit WAV at [output]. Returns frames and rate. */
    private suspend fun decodeToWav(input: File, output: File): Pair<Long, Int> {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var writer: AISongWav.Writer? = null
        try {
            extractor.setDataSource(input.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track.")
            extractor.selectTrack(track)
            val inFormat = extractor.getTrackFormat(track)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)!!
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(inFormat, null, null, 0)
            c.start()
            var channels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            while (!outputDone) {
                coroutineContext.ensureActive()
                if (!inputDone) {
                    val index = c.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = c.getInputBuffer(index)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            c.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val out = c.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = c.outputFormat
                        channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING) != android.media.AudioFormat.ENCODING_PCM_16BIT
                        ) throw IOException("Unsupported PCM encoding.")
                    }
                    out >= 0 -> {
                        if (info.size > 0) {
                            val w = writer ?: AISongWav.Writer(output, channels, rate).also { writer = it }
                            val buffer = c.getOutputBuffer(out)!!
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            val shorts = buffer.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                            val samples = ShortArray(shorts.remaining())
                            shorts.get(samples)
                            val whole = samples.size - samples.size % channels
                            w.write(samples, whole)
                        }
                        c.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
            val w = writer ?: throw IOException("The take's audio is empty.")
            val frames = w.finish()
            return frames to w.sampleRate
        } catch (e: Throwable) {
            writer?.abandon()
            throw e
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            extractor.release()
        }
    }

    private const val TIMEOUT_US = 10_000L
}
