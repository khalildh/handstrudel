package com.handstrudel.instruments

import com.handstrudel.models.SoundSetup
import java.util.UUID

// Owner: format (docs/android-1.0.3-parity.md 3.4). Complete from the 1.0.3 seams commit.

/**
 * iOS `PlayInstrumentRequest`: asks the Music tab to play an instrument (a post's, one of My
 * instruments, a generated one). With [sound], the post's sound too ("Play this exactly");
 * without it the player's own sound stays. Hand it to `AppNavigator.playInstrument`, or wrap it
 * in `PerformanceStart.Instrument` where a screen hands starts to its host.
 */
data class PlayInstrumentRequest(
    val document: InstrumentDocument,
    /** The post the instrument came from, for credit on the next take. */
    val sourceVideoId: UUID? = null,
    val sound: SoundSetup? = null,
)
