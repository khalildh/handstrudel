package com.handstrudel.aisong

import com.handstrudel.app.InMemoryPrefsStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** The holder and the visibility rule (docs/ai-songs.md 2.2, 2.3). */
@OptIn(ExperimentalCoroutinesApi::class)
class AISongCenterTest {
    private val account = UUID.fromString("AAAAAAAA-1111-2222-3333-444444444444")
    private val signedIn = AISongFixtures.status("status_signed_in")
    private val signedOut = AISongFixtures.status("status_signed_out_available")

    /** Runs the holder's background work, retries included (`advanceUntilIdle` skips `backgroundScope`). */
    private fun TestScope.settle() {
        advanceTimeBy(60_000)
        runCurrent()
    }

    @Test fun visibilityRule() {
        assertFalse(AISongVisibility.canCreate(null))
        assertFalse(AISongVisibility.canCreate(AISongFixtures.status("status_signed_in_off_with_library")))
        assertTrue(AISongVisibility.canCreate(signedIn))

        assertFalse("no answer, nothing remembered", AISongVisibility.showsLibrary(null, null))
        assertTrue("no answer yet: what the device remembers", AISongVisibility.showsLibrary(null, true))
        assertFalse(AISongVisibility.showsLibrary(null, false))
        assertFalse("an answer wins over the remembered flag", AISongVisibility.showsLibrary(signedOut, true))
        assertTrue(AISongVisibility.showsLibrary(AISongFixtures.status("status_signed_in_off_with_library"), false))
    }

    @Test fun nullUntilAnAnswerThenKeptThroughFailures() = runTest {
        val service = FakeAISongService()
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        center.accountChanged(null)
        settle()
        assertNull("failures never produce an answer", center.status.value)
        assertEquals("one call plus retries after 2, 5 and 15 s", 4, service.calls.size)

        service.onStatus = { signedOut }
        assertSame(signedOut, center.refresh())
        assertSame(signedOut, center.status.value)

        service.onStatus = { throw AISongException(null) }
        assertNull(center.refresh())
        assertSame("a failed refresh keeps the previous answer", signedOut, center.status.value)
    }

    @Test fun retriesFollowTheSchedule() = runTest {
        val service = FakeAISongService()
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        center.accountChanged(null)
        runCurrent()
        assertEquals(1, service.calls.size)
        advanceTimeBy(1_999); runCurrent()
        assertEquals(1, service.calls.size)
        advanceTimeBy(1); runCurrent()
        assertEquals(2, service.calls.size)
        advanceTimeBy(5_000); runCurrent()
        assertEquals(3, service.calls.size)
        advanceTimeBy(15_000); runCurrent()
        assertEquals(4, service.calls.size)
        advanceTimeBy(60_000); runCurrent()
        assertEquals("no more after the third retry", 4, service.calls.size)
    }

    @Test fun noRetriesInTheBackground() = runTest {
        val service = FakeAISongService()
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        center.isForeground = false
        center.accountChanged(null)
        settle()
        assertEquals(1, service.calls.size)
    }

    @Test fun theAccountChangeResetsAndTheLibraryFlagIsRemembered() = runTest {
        val prefs = InMemoryPrefsStore()
        val service = FakeAISongService().apply { onStatus = { signedOut } }
        val center = AISongCenter(service, prefs, backgroundScope)
        center.accountChanged(null)
        settle()
        assertSame(signedOut, center.status.value)

        // Signed in: the previous account's answer is gone at once, the remembered flag shows.
        prefs.putString(AISongCenter.libraryKey(account), "true")
        service.onStatus = { throw AISongException(null) }
        center.accountChanged(account)
        assertNull(center.status.value)
        assertEquals(true, center.rememberedLibrary.value)
        assertTrue(AISongVisibility.showsLibrary(center.status.value, center.rememberedLibrary.value))
        settle()

        val off = AISongFixtures.status("status_signed_in_first_use")
        service.onStatus = { off }
        center.refresh()
        assertSame(off, center.status.value)
        assertEquals("false", prefs.getString("aiSongs.library.aaaaaaaa-1111-2222-3333-444444444444"))
        assertEquals(false, center.rememberedLibrary.value)
    }

    @Test fun anAnswerForAnotherSignInStateIsDropped() = runTest {
        val service = FakeAISongService().apply { onStatus = { signedOut } }
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        center.accountChanged(account)
        settle()
        assertNull(center.status.value)
        service.onStatus = { signedIn }
        center.refresh()
        assertSame(signedIn, center.status.value)
    }

    @Test fun theEditorRefreshesAtMostOncePerMinute() = runTest {
        var now = 1_000_000L
        val service = FakeAISongService().apply { onStatus = { signedOut } }
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope, clock = { now })
        center.accountChanged(null)
        settle()
        service.calls.clear()
        center.editorOpened(); settle()
        center.editorOpened(); settle()
        now += 59_999
        center.editorOpened(); settle()
        assertEquals(1, service.calls.size)
        now += 1
        center.editorOpened(); settle()
        assertEquals(2, service.calls.size)
    }

    @Test fun theCreateRuleIsLatchedFromTheCurrentAnswer() = runTest {
        val service = FakeAISongService().apply { onStatus = { signedIn } }
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        assertFalse(center.latchCreateRule())
        center.accountChanged(account)
        settle()
        val latched = center.latchCreateRule()
        assertTrue(latched)
        service.onStatus = { AISongFixtures.status("status_signed_in_off_with_library") }
        center.refresh()
        assertTrue("the editor keeps what it latched", latched)
        assertFalse(center.latchCreateRule())
    }

    @Test fun theLinkOpensTheLibraryOnceAnAnswerSaysSo() = runTest {
        val service = FakeAISongService().apply { onStatus = { signedIn } }
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        center.accountChanged(account)
        settle()
        center.openFromLink()
        settle()
        assertTrue(center.libraryOpen.value)
        assertNull(center.alert.value)
    }

    @Test fun aClosedLibraryStaysClosedForAHostComposedAgain() = runTest {
        val center = AISongCenter(FakeAISongService(), InMemoryPrefsStore(), backgroundScope)
        assertFalse(center.libraryOpen.value)
        center.openLibrary()
        assertTrue(center.libraryOpen.value)
        center.openLibrary()
        assertTrue("a second request while open keeps one library", center.libraryOpen.value)
        center.libraryClosed()
        // The root host keeps no counter of its own: a new composition (activity recreated)
        // reads this flag and finds nothing to open.
        assertFalse(center.libraryOpen.value)
        center.openLibrary()
        assertTrue("it opens again on the next request", center.libraryOpen.value)
    }

    @Test fun theLinkDoesNothingWhenTheLibraryRuleDoesNotHold() = runTest {
        val service = FakeAISongService().apply { onStatus = { AISongFixtures.status("status_signed_in_first_use") } }
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        center.accountChanged(account)
        settle()
        center.openFromLink()
        settle()
        assertFalse(center.libraryOpen.value)
        assertNull(center.alert.value)
    }

    @Test fun theLinkWaitsForAnAnswerThenSaysItCouldNotLoad() = runTest {
        val service = FakeAISongService()
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        center.accountChanged(account)
        runCurrent()
        center.openFromLink()
        advanceTimeBy(7_999); runCurrent()
        assertNull(center.alert.value)
        advanceTimeBy(2); runCurrent()
        assertEquals(AISongText.LINK_LOAD_FAILED, center.alert.value)
        assertFalse(center.libraryOpen.value)
        center.dismissAlert()
        assertNull(center.alert.value)
    }

    @Test fun theLinkUsesALateAnswer() = runTest {
        val service = FakeAISongService()
        val center = AISongCenter(service, InMemoryPrefsStore(), backgroundScope)
        center.accountChanged(account)
        runCurrent()
        center.openFromLink()
        runCurrent()
        service.onStatus = { signedIn }
        advanceTimeBy(2_001); runCurrent()
        assertTrue(center.libraryOpen.value)
        assertNull(center.alert.value)
    }
}
