package com.handstrudel.push

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Per-type push settings, stored in `notification_preferences` (no row means all on). iOS `NotificationPreferences`. */
@Serializable
data class NotificationPreferences(
    val remixes: Boolean = true,
    @SerialName("take_replies") val takeReplies: Boolean = true,
    val likes: Boolean = true,
    val comments: Boolean = true,
    @SerialName("following_posts") val followingPosts: Boolean = true,
    val challenges: Boolean = true,
) {
    /** The six switches of the settings sheet, in order (iOS `NotificationPreferences.toggles`). */
    enum class Toggle(val column: String, val title: String, val detail: String) {
        REMIXES("remixes", "Play-alongs", "Someone plays along with or remixes your post"),
        TAKE_REPLIES("take_replies", "Take replies", "Someone replies to your post with a take"),
        LIKES("likes", "Likes", "At most one per post per hour"),
        COMMENTS("comments", "Comments", "Someone comments on your post"),
        FOLLOWING_POSTS("following_posts", "New posts", "Someone you follow posts"),
        CHALLENGES("challenges", "Weekly challenge", "A new challenge starts");

        /** iOS accessibility id: `notification-toggle-` + the title lowercased, spaces as dashes. */
        val testTag: String get() = "notification-toggle-" + title.lowercase().replace(" ", "-")
    }

    operator fun get(toggle: Toggle): Boolean = when (toggle) {
        Toggle.REMIXES -> remixes
        Toggle.TAKE_REPLIES -> takeReplies
        Toggle.LIKES -> likes
        Toggle.COMMENTS -> comments
        Toggle.FOLLOWING_POSTS -> followingPosts
        Toggle.CHALLENGES -> challenges
    }

    fun with(toggle: Toggle, value: Boolean): NotificationPreferences = when (toggle) {
        Toggle.REMIXES -> copy(remixes = value)
        Toggle.TAKE_REPLIES -> copy(takeReplies = value)
        Toggle.LIKES -> copy(likes = value)
        Toggle.COMMENTS -> copy(comments = value)
        Toggle.FOLLOWING_POSTS -> copy(followingPosts = value)
        Toggle.CHALLENGES -> copy(challenges = value)
    }

    /**
     * The upsert body: always all six columns and nothing else, like the Swift `Codable`
     * encoding. The row's `user_id` is filled in by the database (`default auth.uid()`).
     */
    fun toJson(): JsonObject = buildJsonObject { Toggle.entries.forEach { put(it.column, get(it)) } }

    companion object {
        /** The columns the app selects, in the order iOS asks for them. */
        val COLUMNS: String = Toggle.entries.joinToString(",") { it.column }
    }
}

/** Loading and saving [NotificationPreferences]; the settings sheet talks to this (a fake in tests). */
interface NotificationPreferencesStore {
    suspend fun load(): NotificationPreferences
    suspend fun save(preferences: NotificationPreferences)
}

/**
 * The state behind the Notifications sheet's switches (iOS `NotificationSettingsView`): a switch
 * changes at once, the change is saved in the background, and it goes back if saving fails.
 */
class NotificationSettingsModel(private val store: NotificationPreferencesStore, private val scope: CoroutineScope) {
    private val _preferences = MutableStateFlow(NotificationPreferences())
    val preferences: StateFlow<NotificationPreferences> = _preferences

    private val _loaded = MutableStateFlow(false)
    /** The switches are disabled until the saved settings have arrived. */
    val loaded: StateFlow<Boolean> = _loaded

    private val _failed = MutableStateFlow(false)
    /** Shows the "Couldn't update notification settings" alert. */
    val failed: StateFlow<Boolean> = _failed

    private var saveJob: Job? = null

    suspend fun load() {
        try {
            _preferences.value = store.load()
            _loaded.value = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _failed.value = true
        }
    }

    fun set(toggle: NotificationPreferences.Toggle, value: Boolean) {
        val previous = _preferences.value
        val next = previous.with(toggle, value)
        _preferences.value = next
        // A newer change replaces a save still on its way; only the newest one may revert.
        saveJob?.cancel()
        saveJob = scope.launch {
            try {
                store.save(next)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                _preferences.value = previous
                _failed.value = true
            }
        }
    }

    fun dismissFailure() {
        _failed.value = false
    }
}
