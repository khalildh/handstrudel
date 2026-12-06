package com.handstrudel.capture.drafts

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.BreakIterator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * iOS `RecordingDraftExport` + `RecordingDrafts.makeExport`: a temporary copy of
 * a draft under `cacheDir/exports/`, trimmed and (for half-speed takes) played
 * back ×2 with pitch kept. Owns only the copy, never the draft's source file.
 */
class DraftExport private constructor(val file: File, val audioOnly: Boolean) {
    val mimeType: String get() = if (audioOnly) "audio/mp4" else "video/mp4"

    fun uri(context: Context): Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)

    fun remove() { file.delete() }

    companion object {
        fun exportsDir(context: Context): File = File(context.cacheDir, "exports").apply { mkdirs() }

        /**
         * How long a copy handed to another app is kept. Android's share sheet returns as soon as
         * a target is picked, and the target may still be reading the `content://` URI, so copies
         * are not deleted on return (iOS deletes once the share sheet has gone, when the target has
         * already taken the file). They're removed by [sweep] once older than this.
         */
        const val SHARED_COPY_LIFETIME_MS: Long = 60 * 60 * 1000L

        /**
         * Removes copies older than [maxAgeMs]: at launch (copies left by a previous run) and
         * before each share. Newer copies may still be in use by another app or by this one.
         */
        fun sweep(context: Context, maxAgeMs: Long = SHARED_COPY_LIFETIME_MS, nowMs: Long = System.currentTimeMillis()) {
            sweepOlderThan(exportsDir(context), maxAgeMs, nowMs)
        }

        /** Deletes the files directly in [dir] last modified more than [maxAgeMs] before [nowMs]. */
        fun sweepOlderThan(dir: File, maxAgeMs: Long, nowMs: Long) {
            dir.listFiles()?.forEach { file ->
                if (file.isFile && nowMs - file.lastModified() > maxAgeMs) file.delete()
            }
        }

        suspend fun make(context: Context, store: RecordingDrafts, draft: RecordingDraft, audioOnly: Boolean = false): DraftExport {
            val source = store.videoFile(draft.id)
            val info = withContext(Dispatchers.IO) { MediaInfo.read(source) } ?: throw DraftException(DraftError.UNREADABLE)
            val trim = DraftTrimSelection.of(info.durationSeconds, draft.trimStart, draft.trimEnd)
                ?: throw DraftException(DraftError.INVALID_TRIM)
            if (audioOnly && !info.hasAudio) throw DraftException(DraftError.NO_AUDIO)
            val export = DraftExport(File(exportsDir(context), "HandStrudel-${UUID.randomUUID()}.${if (audioOnly) "m4a" else "mp4"}"), audioOnly)
            try {
                if (!audioOnly && draft.outputScale == 1.0 && trim.isFullLength) {
                    withContext(Dispatchers.IO) { source.copyTo(export.file, overwrite = true) }
                } else {
                    Media.transform(
                        context, source, export.file,
                        startSeconds = trim.start, endSeconds = trim.end,
                        speed = (1 / draft.outputScale).toFloat(), removeVideo = audioOnly,
                    )
                }
                if (!export.file.isFile || export.file.length() == 0L) throw DraftException(DraftError.UNREADABLE)
                return export
            } catch (e: Exception) {
                export.remove()
                throw e
            }
        }

        /** Android "Save to Photos": `Movies/HandStrudel` through MediaStore (no storage permission on API 29+). */
        suspend fun saveToGallery(context: Context, export: DraftExport) =
            saveToMediaStore(context, export.file, MediaStoreEntry.video(export.file.name))

        /**
         * "Save audio": the M4A copy from [make] with `audioOnly` (the share-audio pipeline, so
         * trimmed and at normal tempo) into `Music/HandStrudel` through MediaStore.Audio. minSdk is
         * 29, so like [saveToGallery] this needs no storage permission and always uses IS_PENDING.
         */
        suspend fun saveAudio(context: Context, export: DraftExport, draft: RecordingDraft) {
            check(export.audioOnly) { "saveAudio needs an audio-only export" }
            saveToMediaStore(context, export.file, MediaStoreEntry.audio(MediaStoreEntry.audioFileName(draft.title, draft.instrument, draft.createdAt)))
        }

        private suspend fun saveToMediaStore(context: Context, file: File, entry: MediaStoreEntry) = withContext(Dispatchers.IO) {
            val resolver = context.contentResolver
            val collection = when (entry.collection) {
                MediaStoreEntry.Collection.VIDEO -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                MediaStoreEntry.Collection.AUDIO -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val uri = resolver.insert(collection, entry.pendingValues().toContentValues()) ?: throw DraftException(DraftError.UNREADABLE)
            try {
                val out = resolver.openOutputStream(uri) ?: throw DraftException(DraftError.UNREADABLE)
                out.use { stream -> file.inputStream().use { it.copyTo(stream) } }
                resolver.update(uri, MediaStoreEntry.publishedValues().toContentValues(), null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }

        private fun Map<String, Any>.toContentValues() = ContentValues().also { values ->
            for ((key, value) in this) when (value) {
                is String -> values.put(key, value)
                is Int -> values.put(key, value)
                else -> error("Unsupported MediaStore value for $key")
            }
        }
    }
}

/**
 * Where a saved copy goes in shared storage, and the MediaStore columns written for it. Plain
 * values (no Android types) so naming and columns are unit-tested on the JVM.
 */
data class MediaStoreEntry(val collection: Collection, val displayName: String, val mimeType: String, val relativePath: String) {
    enum class Collection { VIDEO, AUDIO }

    /** Columns for the insert: the row stays hidden from other apps (IS_PENDING) until written. */
    fun pendingValues(): Map<String, Any> = linkedMapOf(
        MediaStore.MediaColumns.DISPLAY_NAME to displayName,
        MediaStore.MediaColumns.MIME_TYPE to mimeType,
        MediaStore.MediaColumns.RELATIVE_PATH to relativePath,
        MediaStore.MediaColumns.IS_PENDING to 1,
    )

    companion object {
        const val VIDEO_PATH = "Movies/HandStrudel"
        const val AUDIO_PATH = "Music/HandStrudel"

        fun video(displayName: String) = MediaStoreEntry(Collection.VIDEO, displayName, "video/mp4", VIDEO_PATH)
        fun audio(displayName: String) = MediaStoreEntry(Collection.AUDIO, displayName, "audio/mp4", AUDIO_PATH)

        /** Columns for the update once the file is written: the copy becomes visible. */
        fun publishedValues(): Map<String, Any> = mapOf(MediaStore.MediaColumns.IS_PENDING to 0)

        /**
         * iOS `RecordingDraft.audioFileName`: the private name if there is one, otherwise the
         * instrument (or "HandStrudel") and the recording time in local time, e.g.
         * `Piano take 2026-12-06 14.05.m4a`. MediaStore adds " (1)" itself when the name is taken.
         */
        fun audioFileName(title: String?, instrument: String?, createdAtMs: Long, zone: TimeZone = TimeZone.getDefault()): String {
            safeFileStem(title)?.let { return "$it.m4a" }
            val format = SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.US).apply { timeZone = zone }
            val lead = safeFileStem(instrument) ?: "HandStrudel"
            return "$lead take ${format.format(Date(createdAtMs))}.m4a"
        }

        /**
         * iOS `RecordingDraft.safeFileStem`: path separators, colons, control and whitespace
         * characters become single spaces, leading dots go, and the stem keeps the first
         * [RecordingDraft.TITLE_LIMIT] characters (grapheme clusters). null when nothing is left.
         * Android also drops the other characters FAT volumes reject (`*?"<>|`), which MediaStore
         * would otherwise turn into underscores.
         */
        fun safeFileStem(input: String?): String? {
            input ?: return null
            val replaced = buildString {
                var i = 0
                while (i < input.length) {
                    val cp = input.codePointAt(i)
                    val unsafe = cp < 0x10000 && cp.toChar() in UNSAFE_CHARACTERS ||
                        Character.getType(cp) == Character.CONTROL.toInt() ||
                        Character.isWhitespace(cp) || Character.isSpaceChar(cp)
                    if (unsafe) append(' ') else appendCodePoint(cp)
                    i += Character.charCount(cp)
                }
            }
            var stem = replaced.split(' ').filter { it.isNotEmpty() }.joinToString(" ").trimStart('.')
            stem = graphemePrefix(stem, RecordingDraft.TITLE_LIMIT).trim(' ')
            return stem.ifEmpty { null }
        }

        private const val UNSAFE_CHARACTERS = "/\\:*?\"<>|"

        private fun graphemePrefix(s: String, limit: Int): String {
            val breaks = BreakIterator.getCharacterInstance()
            breaks.setText(s)
            var end = breaks.first()
            repeat(limit) {
                val next = breaks.next()
                if (next == BreakIterator.DONE) return s
                end = next
            }
            return s.substring(0, end)
        }
    }
}

/** Duration, size and tracks of a local media file. */
data class MediaInfo(val durationSeconds: Double, val width: Int, val height: Int, val hasAudio: Boolean, val hasVideo: Boolean) {
    companion object {
        fun read(file: File): MediaInfo? {
            if (!file.isFile) return null
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(file.absolutePath)
                val ms = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
                val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                val upright = if (rotation % 180 != 0) h to w else w to h
                val hasVideo = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) == "yes"
                MediaInfo(ms / 1000.0, upright.first, upright.second, hasAudioTrack(file), hasVideo)
                    .takeIf { it.durationSeconds.isFinite() && it.durationSeconds > 0 }
            } catch (_: Exception) {
                null
            } finally {
                runCatching { retriever.release() }
            }
        }

        fun hasAudioTrack(file: File): Boolean {
            val extractor = MediaExtractor()
            return try {
                extractor.setDataSource(file.absolutePath)
                (0 until extractor.trackCount).any {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                }
            } catch (_: Exception) {
                false
            } finally {
                extractor.release()
            }
        }
    }
}

/** Media3 Transformer as a cancellable suspend call (runs on the main looper). */
@OptIn(UnstableApi::class)
object Media {
    suspend fun transform(
        context: Context,
        source: File,
        output: File,
        startSeconds: Double = 0.0,
        endSeconds: Double? = null,
        speed: Float = 1f,
        removeVideo: Boolean = false,
        videoEffects: List<androidx.media3.common.Effect> = emptyList(),
        configure: (Transformer.Builder) -> Unit = {},
    ) = com.handstrudel.capture.VideoDecoderDemand.hold { transformOnMain(context, source, output, startSeconds, endSeconds, speed, removeVideo, videoEffects, configure) }

    private suspend fun transformOnMain(
        context: Context,
        source: File,
        output: File,
        startSeconds: Double,
        endSeconds: Double?,
        speed: Float,
        removeVideo: Boolean,
        videoEffects: List<androidx.media3.common.Effect>,
        configure: (Transformer.Builder) -> Unit,
    ) = withContext(Dispatchers.Main) {
        val clipping = MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs((startSeconds * 1000).toLong())
            .apply { if (endSeconds != null) setEndPositionMs((endSeconds * 1000).toLong()) }
            .build()
        val item = MediaItem.Builder().setUri(Uri.fromFile(source)).setClippingConfiguration(clipping).build()
        val audioProcessors = mutableListOf<androidx.media3.common.audio.AudioProcessor>()
        val effects = videoEffects.toMutableList()
        if (speed != 1f) {
            // Pitch is kept (Sonic time-stretch), like iOS `.spectral`.
            val pair = Effects.createExperimentalSpeedChangingEffect(ConstantSpeed(speed))
            audioProcessors += pair.first
            if (!removeVideo) effects += pair.second
        }
        val edited = EditedMediaItem.Builder(item)
            .setRemoveVideo(removeVideo)
            .setEffects(Effects(audioProcessors, effects))
            .build()
        output.parentFile?.mkdirs()
        output.delete()
        suspendCancellableCoroutine { cont ->
            val builder = Transformer.Builder(context)
                // Encode portrait frames as portrait (720×H, no rotation flag), like iOS bakes the
                // transform into the pixels. Without it Media3 encodes H×720 with a 90° matrix.
                .setPortraitEncodingEnabled(true)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (cont.isActive) cont.resume(exportResult)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        output.delete()
                        if (cont.isActive) cont.resumeWithException(exportException)
                    }
                })
            configure(builder)
            val transformer = builder.build()
            transformer.start(edited, output.absolutePath)
            cont.invokeOnCancellation {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    transformer.cancel()
                    output.delete()
                }
            }
        }
    }

    private class ConstantSpeed(private val speed: Float) : SpeedProvider {
        override fun getSpeed(timeUs: Long): Float = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = androidx.media3.common.C.TIME_UNSET
    }
}
