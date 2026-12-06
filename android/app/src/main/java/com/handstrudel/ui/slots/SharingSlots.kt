package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import com.handstrudel.app.LocalAppServices
import com.handstrudel.capture.upload.InstrumentSharingOptions
import com.handstrudel.instruments.PostedInstrument
import com.handstrudel.social.instruments.SharingServices
import com.handstrudel.social.model.Video
import com.handstrudel.ui.nav.LocalAppNavigator
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.instruments.MyInstrumentsScreen
import com.handstrudel.ui.social.instruments.MyInstrumentsUi

/**
 * Places in other owners' screens where instruments on posts and My instruments appear (1.0.3
 * #121, seams E and F of docs/android-1.0.3-parity.md 3.6 and 3.7). Owner: sharing, which fills
 * the bodies by delegating to its own files in `ui/social/instruments/`. The signatures are
 * frozen: the callers are already in place and must not move.
 *
 * Every slot renders nothing when it has nothing to show, reads what it needs from
 * `LocalAppServices` / `LocalAppNavigator` / sharing's own holder ([SharingServices]), and never
 * throws.
 */
object SharingSlots {
    /**
     * The instrument chip on a post; nothing when `video.postInstrument == null`. [onMedia]:
     * the white-on-video style of the feed cell (`ui/social/feed/FeedCell.kt`); false on the
     * post detail (`ui/social/feed/CreatorVideoSheet.kt`).
     */
    @Composable
    fun PostInstrumentChip(video: Video, onMedia: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
        val summary = video.postInstrument ?: return
        com.handstrudel.ui.social.instruments.PostInstrumentChip(video, summary, onMedia, modifier, onClick)
    }

    /**
     * The post's instrument sheet (iOS `PostInstrumentSheet`). [onStart] null hides the two play
     * buttons; the host closes its own sheets inside [onStart]. Hosts: `FeedTab.kt` and
     * `CreatorVideoSheet.kt`.
     */
    @Composable
    fun PostInstrumentSheet(video: Video, onDismiss: () -> Unit, onStart: ((PerformanceStart) -> Unit)?) {
        val summary = video.postInstrument ?: return
        com.handstrudel.ui.social.instruments.PostInstrumentSheet(video, summary, onDismiss, onStart)
    }

    /**
     * Post composer, after the reply toggle and before "Allow comments": "Share instrument:
     * <name>" and "Allow remixes" with their caption; nothing when [played] is null
     * (`ui/capture/PostComposerSheet.kt`, which holds the options and passes them to the post).
     */
    @Composable
    fun ComposerInstrumentToggles(
        played: PostedInstrument?,
        options: InstrumentSharingOptions,
        enabled: Boolean,
        onChange: (InstrumentSharingOptions) -> Unit,
    ) {
        com.handstrudel.ui.social.instruments.ComposerInstrumentToggles(played, options, enabled, onChange)
    }

    /** Stage top bar, before the sparkles and Presets buttons: the playing custom instrument's name. */
    @Composable
    fun StageInstrumentChip(modifier: Modifier = Modifier) {
        com.handstrudel.ui.social.instruments.StageInstrumentChip(modifier)
    }

    /**
     * Root of `HandStrudelApp`, composed for the whole life of the UI, after
     * `GrowthSlots.RootHost()`: hosts My instruments, follows the account, runs the sync
     * (iOS `.sheet(isPresented: $showInstruments)` and `.task(id: auth.userId)`).
     */
    @Composable
    fun RootHost() {
        val sharing = SharingServices.current ?: return
        val store = sharing.store
        val services = LocalAppServices.current
        val navigator = LocalAppNavigator.current
        val userId by services.auth.userId.collectAsState()
        LaunchedEffect(userId) {
            store.setAccount(userId)
            store.sync()
        }
        if (MyInstrumentsUi.isOpen) {
            MyInstrumentsScreen(
                store = store,
                notice = MyInstrumentsUi.notice,
                onDismiss = MyInstrumentsUi::close,
                // iOS `openInstrument`: `showInstruments = false`, then play.
                onPlay = { request ->
                    MyInstrumentsUi.close()
                    navigator.playInstrument(request)
                },
            )
        }
    }

    /** Whether Music home shows its "Instruments" shortcut: always, as on iOS, once sharing's store exists. */
    val showsMyInstrumentsShortcut: Boolean get() = SharingServices.current != null

    /** Opens My instruments (the Music home shortcut; an opened instrument file passes the [notice] to show there). */
    fun openMyInstruments(notice: String? = null) {
        MyInstrumentsUi.open(notice)
    }
}
