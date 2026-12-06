package com.handstrudel.ui.slots

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.handstrudel.aisong.AISongServices
import com.handstrudel.aisong.AISongVisibility
import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.drafts.RecordingDrafts
import com.handstrudel.ui.aisong.AISongDraftButton
import com.handstrudel.ui.aisong.AISongRootHost

/**
 * Where AI songs (1.0.2, docs/ai-songs.md 2.3) appear in other screens. Each slot renders nothing
 * unless the server's last successful answer allows it, and nothing at all without a configured
 * backend, so with the feature switched off the app looks exactly as before.
 */
object AISongSlots {
    /**
     * Draft editor, its own full-width row between the post action and Save / Share. [busy] is
     * true while the editor is busy or cannot export; [onWillPresent] stops the preview.
     */
    @Composable
    fun DraftButton(
        draft: RecordingDraft,
        drafts: RecordingDrafts,
        outputSeconds: Double?,
        busy: Boolean,
        onWillPresent: () -> Unit,
    ) {
        AISongDraftButton(draft, drafts, outputSeconds, busy, onWillPresent)
    }

    /**
     * Music home's fourth library shortcut "AI songs": the opener when the library rule holds,
     * else null (the caller then keeps today's three-shortcut layout).
     */
    @Composable
    fun libraryShortcut(): (() -> Unit)? {
        val holder = AISongServices.current ?: return null
        val status by holder.center.status.collectAsState()
        val remembered by holder.center.rememberedLibrary.collectAsState()
        return if (AISongVisibility.showsLibrary(status, remembered)) holder.center::openLibrary else null
    }

    /** Root of `HandStrudelApp`: the library, the push link, refresh on foreground. */
    @Composable
    fun RootHost() {
        AISongRootHost()
    }
}
