package com.handstrudel.engine.notes

import com.handstrudel.engine.StudioEngine
import com.handstrudel.engine.StudioMode
import com.handstrudel.models.NoteTrack
import com.handstrudel.models.scaleNotes
import com.handstrudel.social.data.PostgrestException
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.data.SupabaseRest
import com.handstrudel.social.model.LearnToPlayRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.util.UUID

/** A lesson that could not start, carrying the text the alert shows (iOS `SocialError.message`). */
class LearnFromPostException(message: String) : Exception(message)

/**
 * "Learn to play" once the post's sound is open (1.0.2 #104): the body of iOS
 * `ContentView.beginLearnToPlay`. Fetches the post's note track, turns it into a Learn-mode
 * song on the session's lanes, switches to Learn and loads it.
 *
 * Pure apart from [fetchTrack], so `AT/engine/LearnFromPostTest` drives it with a fake engine.
 *
 * @param fetchTrack iOS `FeedService.noteTrack(for:)`: the post's valid note track, or null.
 */
class LearnFromPost(
    private val engine: StudioEngine,
    private val fetchTrack: suspend (videoId: UUID) -> NoteTrack?,
) {
    /**
     * Returns true when the lesson is loaded, false when the session ended while the notes were
     * loading (iOS `guard !Task.isCancelled, engine.isRunning else { return }`). Throws
     * [LearnFromPostException] with one of the two iOS texts, or whatever [fetchTrack] threw.
     */
    suspend fun start(request: LearnToPlayRequest): Boolean {
        val track = fetchTrack(request.videoId)?.takeIf { it.isValid } ?: throw LearnFromPostException(NO_NOTES)
        currentCoroutineContext().ensureActive()
        if (!engine.isRunning.value) return false
        val setup = request.setup
        // The lanes Learn mode will show: the post's key and scale over the session's octaves.
        val lanes = scaleNotes(setup.key, setup.scale, engine.gridBaseOctave.value, engine.gridOctaveRange.value)
        val song = track.learnSong(request.title, setup.key, setup.scale, setup.bpm, lanes)
            ?: throw LearnFromPostException(NOT_A_LESSON)
        engine.switchMode(StudioMode.LEARN)
        engine.loadLearnSong(song)
        return true
    }

    companion object {
        /** No valid track on the post. */
        const val NO_NOTES = "This performance doesn't have notes to learn."

        /** The track has no playable notes after conversion. */
        const val NOT_A_LESSON = "Couldn't turn this performance into a lesson."

        /**
         * Android only: shown when the notes could not be fetched and the failure has no text
         * written for people (iOS shows the system's `localizedDescription` there).
         */
        const val LOAD_FAILED = "Couldn't load this performance's notes. Check your connection and try again."

        /**
         * iOS `FeedService.noteTrack(for:)`: `GET rest/v1/videos?select=note_track&id=eq.<id>&limit=1`,
         * read only when a viewer opens "Learn to play". A missing row, a null column, or a track
         * that does not decode or is not valid is "no notes".
         */
        suspend fun fetchNoteTrack(rest: SupabaseRest, videoId: UUID): NoteTrack? {
            val rows = rest.from("videos").select("note_track").eq("id", videoId).limit(1).decodeList<NoteTrackRow>()
            return decodeTrack(rows.firstOrNull()?.noteTrack)
        }

        /** The `note_track` column as a valid [NoteTrack], or null. */
        fun decodeTrack(column: JsonElement?): NoteTrack? {
            if (column == null || column is JsonNull) return null
            return runCatching { RestJson.decodeFromJsonElement(NoteTrack.serializer(), column) }
                .getOrNull()?.takeIf { it.isValid }
        }

        /** The alert text for a failed lesson start; null for a cancellation, which shows nothing. */
        fun message(error: Throwable): String? = when (error) {
            is CancellationException -> null
            is LearnFromPostException -> error.message
            is PostgrestException -> error.message
            else -> LOAD_FAILED
        }
    }
}

@Serializable
internal class NoteTrackRow(@SerialName("note_track") val noteTrack: JsonElement? = null)
