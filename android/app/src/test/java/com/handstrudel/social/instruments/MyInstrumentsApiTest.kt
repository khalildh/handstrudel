package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLibrary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/**
 * The My instruments seam (docs/android-1.0.3-parity.md 3.7; iOS `MyInstrument` in
 * `Social/MyInstruments.swift`): the item model other workstreams read, and the interface's
 * defaults before sharing installs its store.
 *
 * Created by the 1.0.3 seams commit; owner: sharing (`MyInstrumentsStoreTest` covers the store).
 */
class MyInstrumentsApiTest {
    private val document = InstrumentDocument.fromSpec(
        InstrumentLibrary.scaleWheel.copy(id = "community.deep-wheel", name = "Deep Wheel"),
    )
    private val now = Instant.parse("2026-11-23T10:00:00Z")

    private fun item(kind: MyInstrument.Kind, username: String? = null, document: InstrumentDocument = this.document) =
        MyInstrument(UUID.randomUUID(), document, kind, sourceUsername = username, createdAt = now, updatedAt = now)

    @Test fun originSaysWhereAnInstrumentCameFrom() {
        assertEquals("Saved from @maker", item(MyInstrument.Kind.SAVED, "maker").origin)
        assertEquals("Saved from a post", item(MyInstrument.Kind.SAVED).origin)
        assertEquals("Remix of @maker's instrument", item(MyInstrument.Kind.REMIXED, "maker").origin)
        assertEquals("Remix", item(MyInstrument.Kind.REMIXED).origin)
        assertEquals("Created by you", item(MyInstrument.Kind.CREATED, "maker").origin)
        assertEquals("Imported file", item(MyInstrument.Kind.IMPORTED).origin)
    }

    @Test fun everythingButASavedInstrumentCanBeEdited() {
        assertFalse(item(MyInstrument.Kind.SAVED).isEditable)
        for (kind in listOf(MyInstrument.Kind.CREATED, MyInstrument.Kind.REMIXED, MyInstrument.Kind.IMPORTED)) {
            assertTrue(kind.raw, item(kind).isEditable)
        }
        assertEquals("Deep Wheel", item(MyInstrument.Kind.CREATED).name)
    }

    @Test fun kindsUseTheServersNames() {
        assertEquals(listOf("saved", "created", "remixed", "imported"), MyInstrument.Kind.entries.map { it.raw })
        assertEquals(MyInstrument.Kind.REMIXED, MyInstrument.Kind.from("remixed"))
        assertNull(MyInstrument.Kind.from("borrowed"))
        assertNull(MyInstrument.Kind.from(null))
    }

    @Test fun untilSharingInstallsItsStoreNothingIsKept() = runTest {
        val api = MyInstrumentsApi.current
        assertSame(MyInstrumentsApi.Unavailable, api)
        assertTrue(api.items.value.isEmpty())
        assertNull(api.syncError.value)
        assertFalse(api.contains(document))

        val refused = api.addCreated(document)
        assertTrue(refused.isFailure)
        assertEquals("My instruments is unavailable in this build.", refused.exceptionOrNull()?.message)
        api.update(UUID.randomUUID(), document)
        api.sync()
        assertTrue(api.items.value.isEmpty())
    }

    @Test fun containsComparesDocumentsNotNames() {
        val other = document.edited { it["x_future"] = JsonPrimitive("kept") }
        val api = object : MyInstrumentsApi {
            override val items: StateFlow<List<MyInstrument>> = MutableStateFlow(listOf(item(MyInstrument.Kind.CREATED)))
            override val syncError: StateFlow<String?> = MutableStateFlow(null)
            override fun addCreated(document: InstrumentDocument) = Result.success(item(MyInstrument.Kind.CREATED, document = document))
            override fun update(id: UUID, document: InstrumentDocument) = Unit
            override suspend fun sync() = Unit
        }
        assertTrue(api.contains(document))
        // The same document read from its bytes is the same; one extra field makes it another.
        assertTrue(api.contains(InstrumentDocument.fromBytes(document.data)))
        assertFalse(api.contains(other))
    }
}
