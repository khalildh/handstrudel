package com.handstrudel.ui.social.instruments

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

// Owner: sharing (docs/android-1.0.3-parity.md 2.4 "SharingSlots.RootHost").

/**
 * Whether My instruments is open, and the notice it shows (iOS `ContentView.showInstruments` and
 * `instrumentsNotice`). `SharingSlots.RootHost` shows the screen; the Music home shortcut and a
 * file open set it. Main thread only.
 */
object MyInstrumentsUi {
    var isOpen by mutableStateOf(false)
        private set

    /** The notice row (a file open's result); cleared when the screen closes. */
    var notice by mutableStateOf<String?>(null)
        private set

    fun open(notice: String? = null) {
        this.notice = notice
        isOpen = true
    }

    /** iOS `onDismiss: { instrumentsNotice = nil }`. */
    fun close() {
        isOpen = false
        notice = null
    }
}
