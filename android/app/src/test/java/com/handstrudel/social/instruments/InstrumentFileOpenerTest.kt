package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentSpec
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException

/** Opening a `.handstrudel-instrument` file from another app (docs/android-1.0.3-parity.md 1.4; iOS `openInstrumentFile`). */
class InstrumentFileOpenerTest {
    @get:Rule val tmp = TemporaryFolder()

    private val document = InstrumentSamples.generated()

    @Test fun onlyContentAndFileUrlsAreFiles() {
        assertTrue(InstrumentFileOpener.accepts("content://com.android.providers.downloads.documents/document/12"))
        assertTrue(InstrumentFileOpener.accepts("file:///sdcard/Download/Orbit.handstrudel-instrument"))
        assertTrue(InstrumentFileOpener.accepts("CONTENT://x/y"))
        assertFalse(InstrumentFileOpener.accepts("https://handstrudel.com/watch?v=abc"))
        assertFalse(InstrumentFileOpener.accepts("handstrudel://invite/ABC"))
    }

    @Test fun anOpenedFileIsImportedAndTheNoticeNamesIt() = runTest {
        val store = MyInstrumentsStore(tmp.root, null, this)
        val notices = mutableListOf<String>()
        val read = mutableListOf<String>()
        var syncs = 0
        val opener = InstrumentFileOpener(
            read = { read += it; document.exportFile(tmp.newFolder()).readBytes() },
            importFile = store::importFile, sync = { syncs++ }, scope = this, present = { notices += it },
            io = StandardTestDispatcher(testScheduler),
        )
        val url = "content://files/Orbit.handstrudel-instrument"
        assertTrue(opener.open(url))
        advanceUntilIdle()
        assertEquals(listOf(url), read)
        assertEquals(listOf("Added Orbit to My instruments."), notices)
        assertEquals(1, syncs)
        assertEquals(MyInstrument.Kind.IMPORTED, store.items.value.single().kind)

        // The same file again: the kept one, not a duplicate.
        opener.open(url)
        advanceUntilIdle()
        assertEquals(1, store.items.value.size)
        assertEquals("Added Orbit to My instruments.", notices.last())

        assertFalse(opener.open("https://handstrudel.com/watch?v=x"))
        advanceUntilIdle()
        assertEquals(2, notices.size)
    }

    @Test fun aFileThatDoesNotLoadShowsTheLoadersText() = runTest {
        val store = MyInstrumentsStore(tmp.root, null, this)
        val notices = mutableListOf<String>()
        var syncs = 0
        fun opener(bytes: () -> ByteArray) = InstrumentFileOpener(
            read = { bytes() }, importFile = store::importFile, sync = { syncs++ }, scope = this, present = { notices += it },
            io = StandardTestDispatcher(testScheduler),
        )
        opener { "not json".toByteArray() }.open("file:///a.handstrudel-instrument")
        opener { InstrumentSamples.GENERATED_JSON.replace("\"format_version\":1", "\"format_version\":3").toByteArray() }.open("file:///b")
        opener { ByteArray(InstrumentFileOpener.READ_LIMIT) { ' '.code.toByte() } }.open("file:///c")
        opener { throw FileNotFoundException() }.open("content://gone")
        advanceUntilIdle()
        assertEquals(
            listOf(
                "This isn't a HandStrudel instrument this app can play.",
                "This instrument was made with a newer HandStrudel. Update the app to play it.",
                "This instrument file is too large.",
                "Couldn't open this instrument file.",
            ),
            notices,
        )
        assertEquals(0, syncs)
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun theLimitIsTheNotice() = runTest {
        val store = MyInstrumentsStore(tmp.root, null, this)
        repeat(MyInstrumentsStore.LIMIT) { store.addCreated(document.remixCopy("n$it")).getOrThrow() }
        val notices = mutableListOf<String>()
        InstrumentFileOpener(
            read = { document.data }, importFile = store::importFile, sync = {}, scope = this, present = { notices += it },
            io = StandardTestDispatcher(testScheduler),
        ).open("content://x")
        advanceUntilIdle()
        assertEquals(listOf("You have 500 instruments. Delete some to keep more."), notices)
    }

    @Test fun readingStopsOneByteAfterTheImportLimit() {
        assertEquals(InstrumentSpec.BYTE_LIMIT * 4 + 1, InstrumentFileOpener.READ_LIMIT)
        val big = ByteArray(InstrumentFileOpener.READ_LIMIT * 3) { 1 }
        assertEquals(InstrumentFileOpener.READ_LIMIT, InstrumentFileOpener.readLimited(ByteArrayInputStream(big)).size)
        val small = "{}".toByteArray()
        assertEquals("{}", String(InstrumentFileOpener.readLimited(ByteArrayInputStream(small))))
    }
}
