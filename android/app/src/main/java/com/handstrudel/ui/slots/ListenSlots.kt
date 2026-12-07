package com.handstrudel.ui.slots

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Headphones
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.handstrudel.BuildConfig
import com.handstrudel.app.SharedPrefsStore
import com.handstrudel.remote.RemoteKeys
import com.handstrudel.remote.RemoteValues
import com.handstrudel.social.SocialServices
import com.handstrudel.social.listen.ListenController
import com.handstrudel.social.listen.ListenGates
import com.handstrudel.social.listen.ListenIncludedNotice
import com.handstrudel.social.listen.ListenPlayer
import com.handstrudel.social.listen.ListenRoute
import com.handstrudel.social.listen.ListenStrings
import com.handstrudel.social.listen.ListenTags
import com.handstrudel.social.listen.LiveListenService
import com.handstrudel.ui.listen.ListenPostSheet
import com.handstrudel.ui.listen.ListenScreen
import com.handstrudel.ui.listen.ListenSettingsScreen
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.social.rememberSocial
import com.handstrudel.ui.social.feed.PerformanceStart
import kotlinx.coroutines.delay
import java.util.UUID

/**
 * Listen's hooks (docs/listen.md 3.6, 8). Every call site is one line; nothing here shows
 * unless remote config turns it on:
 * - `listen.enabled`: [HeaderIcon], [OptionsItem], [PlayTracksButton] and [Host].
 * - `listen.enabled`: [IncludedNotice] (the one-time "Your posts are in Listen").
 * - `listen.creator_controls || listen.enabled`: [SettingsRow], [SettingsSheet], the post item
 *   ([postAction]) and [PostSheet].
 *
 * Debug builds can force both on with the boolean `forceListen` in the `listen_debug`
 * preferences (iOS `--force-listen`); release builds never read it.
 */
object ListenSlots {
    const val FEED_HOST = "feed"
    const val ACCOUNT_HOST = "account"
    fun creatorHost(id: UUID) = "creator-${id.toString().lowercase()}"

    @Composable
    private fun values(): RemoteValues = RemoteKeys.values.collectAsState().value

    /** Whether the listening surface is on (remote `listen.enabled`, or the debug force). */
    @Composable
    fun enabled(): Boolean = ListenGates.entryPoints(values(), forced(LocalContext.current))

    /** Whether the creator controls show (`listen.creator_controls || listen.enabled`, or the debug force). */
    @Composable
    fun creatorControls(): Boolean = ListenGates.creatorControls(values(), forced(LocalContext.current))

    private fun forced(context: Context): Boolean = BuildConfig.DEBUG && runCatching {
        context.getSharedPreferences("listen_debug", Context.MODE_PRIVATE).getBoolean("forceListen", false)
    }.getOrDefault(false)

    /**
     * Opens Listen in host [hostKey] (or pushes [route] onto the open one). Re-checks the switch
     * (iOS `ListenPresence.open` guards `isEnabled()`), so a stale entry point can't open it.
     */
    fun open(context: Context, hostKey: String, route: ListenRoute = ListenRoute.Home) {
        if (!ListenGates.entryPoints(RemoteKeys.current, forced(context))) return
        val social = SocialServices.getOrNull(context) ?: return
        val app = context.applicationContext
        ListenController.service = LiveListenService(social.rest, BuildConfig.VERSION_NAME)
        ListenController.pageSize = RemoteKeys.launchFeedPageSize
        ListenController.engineFactory = {
            ListenPlayer(app, social.http, dispatch = ListenController::dispatch, onGone = ListenController::trackGone)
        }
        ListenController.open(hostKey, route)
    }

    /** Feed header: the headphones button (`listen-open`). */
    @Composable
    fun HeaderIcon(tint: Color, onOpen: () -> Unit = {}) {
        if (!enabled()) return
        val context = LocalContext.current
        Box(
            Modifier.size(48.dp).clickable(role = Role.Button) { onOpen(); open(context, FEED_HOST) }
                .semantics { contentDescription = ListenStrings.OPEN_BUTTON_LABEL }.testTag(ListenTags.OPEN),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Outlined.Headphones, null, tint = tint, modifier = Modifier.size(22.dp)) }
    }

    /** Feed options menu: "Listen" (`listen-options-item`). [dismiss] closes the menu first. */
    @Composable
    fun OptionsItem(dismiss: () -> Unit) {
        if (!enabled()) return
        val context = LocalContext.current
        DropdownMenuItem(
            text = { Text(ListenStrings.OPEN_BUTTON_LABEL) },
            leadingIcon = { Icon(Icons.Outlined.Headphones, null) },
            onClick = { dismiss(); open(context, FEED_HOST) },
            modifier = Modifier.testTag(ListenTags.OPTIONS_ITEM),
        )
    }

    /** A profile's "Play tracks" (`profile-play-tracks`): creator mode in host [hostKey]. */
    @Composable
    fun PlayTracksButton(creator: UUID, username: String?, hostKey: String, modifier: Modifier = Modifier) {
        if (!enabled()) return
        val context = LocalContext.current
        ProfileActionButton(
            ListenStrings.PLAY_TRACKS, icon = Icons.Outlined.Headphones,
            onClick = { open(context, hostKey, ListenRoute.Creator(creator, username)) },
            modifier = modifier.fillMaxWidth().testTag(ListenTags.PLAY_TRACKS),
        )
    }

    /**
     * Renders Listen when it is open for [hostKey]. [onStart] is the host's existing start path
     * ("View post" → Play along, Try sound…); Listen closes before calling it. Null hides those.
     */
    @Composable
    fun Host(hostKey: String, onStart: ((PerformanceStart) -> Unit)? = null) {
        val token by ListenController.hostToken.collectAsState()
        if (token != hostKey) return
        // The close rules in ListenScreen only run while this host is composed. A host can be
        // removed with Listen still open (Account → Music, the engine starting over Account),
        // so leaving composition closes Listen and stops playback.
        DisposableEffect(hostKey) { onDispose { ListenController.hostDisposed(hostKey) } }
        ListenScreen(onStart = onStart)
    }

    /**
     * Account gear menu row (`listen-settings-row`), signed in only. iOS also shows it signed
     * out and asks to sign in from the sheet; Android has no signed-out Listen settings state in
     * 1.0.3, so it hides the row instead (docs/listen.md 3.2).
     */
    @Composable
    fun SettingsRow(signedIn: Boolean, onOpen: () -> Unit) {
        if (!ListenGates.settingsRow(values(), signedIn, forced(LocalContext.current))) return
        DropdownMenuItem(
            text = { Text(ListenStrings.SETTINGS_ROW) },
            trailingIcon = { Icon(Icons.Outlined.Headphones, null) },
            onClick = onOpen,
            modifier = Modifier.testTag(ListenTags.SETTINGS_ROW),
        )
    }

    /** Account → Listen: "Include my posts in Listen". */
    @Composable
    fun SettingsSheet(onDismiss: () -> Unit) = ListenSettingsScreen(onDismiss)

    /** The owner post menu's "Listen" action, or null when the item should not show. */
    @Composable
    fun postAction(isMine: Boolean, action: () -> Unit): (() -> Unit)? =
        if (ListenGates.postItem(values(), isMine, forced(LocalContext.current))) action else null

    /** The per-post sheet ("Include this post in Listen"). */
    @Composable
    fun PostSheet(video: UUID, onDismiss: () -> Unit) = ListenPostSheet(video, onDismiss)

    /**
     * The one-time "Your posts are in Listen" notice ([ListenIncludedNotice], contract `notice`):
     * only with `listen.enabled`, signed in, with at least one public post, once per user id on
     * this device. It waits while [calm] is false (a sheet open, capture or recording, the screen
     * hidden) and a moment after it turns true, so it never blocks launch. "Settings" calls
     * [onOpenSettings], which opens the Listen settings screen.
     */
    @Composable
    fun IncludedNotice(calm: Boolean, onOpenSettings: () -> Unit) {
        val on = enabled()
        val social = rememberSocial() ?: return
        val context = LocalContext.current
        val user by social.auth.userId.collectAsState()
        val store = remember(context) { SharedPrefsStore(context.applicationContext) }
        val service = remember(social) { LiveListenService(social.rest, BuildConfig.VERSION_NAME) }
        var showing by remember { mutableStateOf(false) }
        val calmNow by rememberUpdatedState(calm)
        LaunchedEffect(on, user, calm) {
            val viewer = user
            if (!on || viewer == null || !calm || showing || ListenIncludedNotice.wasShown(store, viewer)) return@LaunchedEffect
            // Let the screen settle first; a change of any key cancels this.
            delay(NOTICE_DELAY_MS)
            if (ListenIncludedNotice.check(
                    enabled = on, user = viewer, capturing = !calm, store = store,
                    hasPosts = { service.hasAnyPosts(it) },
                    stillCalm = { calmNow && social.auth.userId.value == viewer },
                )
            ) showing = true
        }
        // FeedTab stays composed (invisible) under other tabs and sessions, and a dialog is its own
        // window: hold it back while not calm, so it never covers capture or recording.
        if (!showing || !calm) return
        SocialMaterialTheme {
            AlertDialog(
                onDismissRequest = { showing = false },
                title = { Text(ListenStrings.NOTICE_TITLE) },
                text = { Text(ListenStrings.NOTICE_BODY) },
                dismissButton = {
                    TextButton(onClick = { showing = false; onOpenSettings() }) { Text(ListenStrings.NOTICE_SETTINGS) }
                },
                confirmButton = { TextButton(onClick = { showing = false }) { Text(ListenStrings.NOTICE_OK) } },
            )
        }
    }

    private const val NOTICE_DELAY_MS = 2_000L
}
