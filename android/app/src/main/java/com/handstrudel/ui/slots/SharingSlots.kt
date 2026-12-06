package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.handstrudel.capture.upload.InstrumentSharingOptions
import com.handstrudel.instruments.PostedInstrument
import com.handstrudel.social.model.Video
import com.handstrudel.ui.social.feed.PerformanceStart

/**
 * Places in other owners' screens where instruments on posts and My instruments appear (1.0.3
 * #121, seams E and F of docs/android-1.0.3-parity.md 3.6 and 3.7). Owner: sharing, which fills
 * the bodies by delegating to its own files in `ui/social/instruments/`. The signatures are
 * frozen: the callers are already in place and must not move.
 *
 * Every slot renders nothing when it has nothing to show, reads what it needs from
 * `LocalAppServices` / `LocalAppNavigator` / sharing's own holder, and never throws. Empty at
 * the seams commit.
 */
object SharingSlots {
    /**
     * The instrument chip on a post; nothing when `video.postInstrument == null`. [onMedia]:
     * the white-on-video style of the feed cell (`ui/social/feed/FeedCell.kt`); false on the
     * post detail (`ui/social/feed/CreatorVideoSheet.kt`).
     */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun PostInstrumentChip(video: Video, onMedia: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    }

    /**
     * The post's instrument sheet (iOS `PostInstrumentSheet`). [onStart] null hides the two play
     * buttons; the host closes its own sheets inside [onStart]. Hosts: `FeedTab.kt` and
     * `CreatorVideoSheet.kt`.
     */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun PostInstrumentSheet(video: Video, onDismiss: () -> Unit, onStart: ((PerformanceStart) -> Unit)?) {
    }

    /**
     * Post composer, after the reply toggle and before "Allow comments": "Share instrument:
     * <name>" and "Allow remixes" with their caption; nothing when [played] is null
     * (`ui/capture/PostComposerSheet.kt`, which holds the options and passes them to the post).
     */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun ComposerInstrumentToggles(
        played: PostedInstrument?,
        options: InstrumentSharingOptions,
        enabled: Boolean,
        onChange: (InstrumentSharingOptions) -> Unit,
    ) {
    }

    /** Stage top bar, before the sparkles and Presets buttons: the playing custom instrument's name. */
    @Composable
    @Suppress("UNUSED_PARAMETER")
    fun StageInstrumentChip(modifier: Modifier = Modifier) {
    }

    /**
     * Root of `HandStrudelApp`, composed for the whole life of the UI, after
     * `GrowthSlots.RootHost()`: hosts My instruments, follows the account, runs the sync.
     */
    @Composable
    fun RootHost() {
    }

    /**
     * Whether Music home shows its "Instruments" shortcut (iOS shows it always). False at the
     * seams commit, where the button would open nothing; sharing returns true once
     * [openMyInstruments] opens the screen.
     */
    val showsMyInstrumentsShortcut: Boolean get() = false

    /**
     * Opens My instruments (the Music home shortcut; an opened instrument file passes the
     * [notice] to show there). Does nothing until sharing fills it.
     */
    @Suppress("UNUSED_PARAMETER")
    fun openMyInstruments(notice: String? = null) {
    }
}
