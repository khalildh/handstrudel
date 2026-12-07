package com.handstrudel.remote

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// Owner: remote (docs/android-1.0.3-parity.md 1.3, 3.3). Complete from the 1.0.3 seams commit:
// this is the only thing other workstreams read of remote config. Remote's store resolves the
// server rows and calls `publish`; until then every reader sees the defaults.

/** iOS `UpdateRequirement`. */
sealed interface UpdateRequirement {
    data object None : UpdateRequirement
    /** A newer version is recommended: dismissible banner. */
    data class Recommended(val version: String) : UpdateRequirement
    /** This version is no longer supported: blocking screen. */
    data class Required(val version: String) : UpdateRequirement
}

/**
 * The resolved remote values the app reads (iOS `RemoteConfig`'s typed accessors). The defaults
 * equal `shared/remote-config/keys.json` and are the app's behaviour when nothing was ever
 * fetched: feed on, page size 10, the built-in Pro copy, no update prompt, the surfaces picker
 * hidden in release builds, AI off.
 */
data class RemoteValues(
    /** `feed.enabled`: kill switch for the feed tab. */
    val feedEnabled: Boolean = true,
    /** `feed.page_size`, live. Lists read [RemoteKeys.launchFeedPageSize] instead. */
    val feedPageSize: Int = 10,
    /** `store.pro_title`. */
    val proTitle: String = "Pro",
    /** `store.pro_features`. */
    val proFeatures: List<String> = listOf(
        "128 instruments", "Every scale, from modes to exotic", "Every chord progression", "Every preset and drum pack",
    ),
    /** `store.pro_note`; null when empty. */
    val proNote: String? = null,
    /** From `update.minimum_version` / `update.recommended_version` and this build's version. */
    val updateRequirement: UpdateRequirement = UpdateRequirement.None,
    /** `update.message`; null when empty. */
    val updateMessage: String? = null,
    /** `instruments.remote_enabled`: show downloaded instruments and fetch the catalogue. */
    val remoteInstrumentsEnabled: Boolean = true,
    /** `instruments.surfaces_enabled`: the instrument picker in release builds (debug builds always show it). */
    val instrumentSurfacesEnabled: Boolean = false,
    /** `ai_instruments.enabled`: "Make an instrument". Debug builds can force it on (ai's switch, not here). */
    val aiInstrumentsEnabled: Boolean = false,
    /** `listen.enabled`: the Listen entry points and screen (docs/listen.md). Off by default. */
    val listenEnabled: Boolean = false,
    /**
     * `listen.creator_controls || listen.enabled`: the creator's Listen settings row and the
     * per-post Listen item. Off by default.
     */
    val listenCreatorControls: Boolean = false,
)

object RemoteKeys {
    private val _values = MutableStateFlow(RemoteValues())

    /** Live values; composables use `RemoteKeys.values.collectAsState()`. */
    val values: StateFlow<RemoteValues> = _values

    val current: RemoteValues get() = _values.value

    private val lock = Any()
    private var launchProvider: () -> Int = { DEFAULT_FEED_PAGE_SIZE }
    @Volatile
    private var launchPageSize: Int? = null

    /**
     * iOS `RemoteConfig.launchFeedPageSize`: `feed.page_size` as of process start (the cached
     * copy), fixed for the life of the process so paging stays consistent. Default 10.
     */
    val launchFeedPageSize: Int
        get() = launchPageSize ?: synchronized(lock) {
            launchPageSize ?: (runCatching(launchProvider).getOrNull()?.takeIf { it > 0 } ?: DEFAULT_FEED_PAGE_SIZE)
                .also { launchPageSize = it }
        }

    /** Remote only. */
    fun publish(values: RemoteValues) {
        _values.value = values
    }

    /**
     * Remote only; called from `RemoteLaunch.start`, before anything reads
     * [launchFeedPageSize]. Ignored once the value has been read.
     */
    fun setLaunchFeedPageSize(provider: () -> Int) {
        synchronized(lock) { if (launchPageSize == null) launchProvider = provider }
    }

    /** Tests only: back to the defaults, with the launch page size unread. */
    internal fun resetForTests() {
        synchronized(lock) {
            launchProvider = { DEFAULT_FEED_PAGE_SIZE }
            launchPageSize = null
        }
        _values.value = RemoteValues()
    }

    private const val DEFAULT_FEED_PAGE_SIZE = 10
}
