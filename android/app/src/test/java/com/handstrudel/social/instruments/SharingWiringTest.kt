package com.handstrudel.social.instruments

import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.model.PerformanceLink
import com.handstrudel.social.model.Video
import com.handstrudel.ui.nav.AppNavigator
import com.handstrudel.ui.nav.Destination
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.instruments.MyInstrumentsUi
import com.handstrudel.ui.social.instruments.remixEditorPlay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.UUID

/**
 * Sharing's app wiring (iOS `ContentView`: `openInstrumentFile`, `.task(id: auth.userId)`,
 * `showInstruments` / `instrumentsNotice`, `openInstrument`) and the remix editor's Play rule.
 */
class SharingWiringTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeNavigator : AppNavigator {
        val calls = mutableListOf<String>()
        override val destination: StateFlow<Destination> = MutableStateFlow(Destination.Music)
        override fun select(d: Destination) { calls += "select $d" }
        override fun startSession(setup: SoundSetup?, useCurrentSoundAsFallback: Boolean) = Unit
        override fun trySharedSound(setup: SoundSetup) = Unit
        override fun prepareBacking(video: Video) = Unit
        override fun openPerformance(link: PerformanceLink) = Unit
        override fun showNotice(text: String, millis: Long) = Unit
        override fun showError(title: String, message: String) { calls += "error $title: $message" }
        override fun playInstrument(request: PlayInstrumentRequest) {
            calls += "play ${request.document.name} open=${MyInstrumentsUi.isOpen}"
        }
    }

    @After fun closeUi() = MyInstrumentsUi.close()

    @Test fun aFileOpenedOverARunningSessionIsTheGlobalAlert() {
        val navigator = FakeNavigator()
        val opened = mutableListOf<String?>()
        SharingServices.presentFileNotice(navigator, running = true, notice = "Added Orbit to My instruments.") { opened += it }
        assertEquals(listOf("error HandStrudel: Added Orbit to My instruments."), navigator.calls)
        assertTrue(opened.isEmpty())
        assertFalse(MyInstrumentsUi.isOpen)
    }

    @Test fun otherwiseMusicOpensWithMyInstrumentsAndTheNotice() {
        val navigator = FakeNavigator()
        SharingServices.presentFileNotice(navigator, running = false, notice = "Added Orbit to My instruments.")
        assertEquals(listOf("select ${Destination.Music}"), navigator.calls)
        assertTrue(MyInstrumentsUi.isOpen)
        assertEquals("Added Orbit to My instruments.", MyInstrumentsUi.notice)
    }

    @Test fun closingMyInstrumentsClearsTheNotice() {
        MyInstrumentsUi.open("Added Orbit to My instruments.")
        assertTrue(MyInstrumentsUi.isOpen)
        MyInstrumentsUi.close()
        assertFalse(MyInstrumentsUi.isOpen)
        assertNull(MyInstrumentsUi.notice)
        MyInstrumentsUi.open()
        assertTrue(MyInstrumentsUi.isOpen)
        assertNull(MyInstrumentsUi.notice)
    }

    @Test fun playingFromMyInstrumentsClosesTheScreenFirst() {
        val navigator = FakeNavigator()
        MyInstrumentsUi.open("notice")
        val request = PlayInstrumentRequest(InstrumentSamples.generated(), null, null)
        SharingServices.playFromMyInstruments(navigator, request)
        assertEquals(listOf("play ${request.document.name} open=false"), navigator.calls)
        assertNull(MyInstrumentsUi.notice)
    }

    @Test fun theRemixEditorHasNoPlayWithoutAStartHandoff() {
        assertNull(remixEditorPlay(null) {})
        val order = mutableListOf<String>()
        val document = InstrumentSamples.generated()
        val play = remixEditorPlay({ start -> order += "start ${(start as PerformanceStart.Instrument).request.document.name}" }) {
            order += "close"
        }!!
        play(PlayInstrumentRequest(document, null, null))
        assertEquals(listOf("close", "start ${document.name}"), order)
    }

    @Test fun followingTheAccountSwitchesThenSyncsOnTheStoresScope() = runTest {
        val fetched = mutableListOf<String>()
        val remote = object : MyInstrumentsRemote {
            override suspend fun fetch(): List<MyInstrumentsRemote.Row> { fetched += "fetch"; return emptyList() }
            override suspend fun insert(row: MyInstrumentsRemote.Row) = MyInstrumentsRemote.InsertResult.UPLOADED
            override suspend fun update(id: UUID, spec: JsonElement) = Unit
            override suspend fun delete(id: UUID) = Unit
        }
        val store = MyInstrumentsStore(tmp.root, remote, this)
        val account = UUID.randomUUID()
        val job = SharingServices.followAccount(store, account)
        assertEquals(account, store.accountId)
        advanceUntilIdle()
        assertTrue(job.isCompleted)
        assertEquals(listOf("fetch"), fetched)
    }
}
