package com.handstrudel.social.instruments

import com.handstrudel.instruments.InstrumentDocument
import com.handstrudel.instruments.InstrumentLoadException
import com.handstrudel.instruments.KeptInstrument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * My instruments (docs/android-1.0.3-parity.md 1.4; iOS `MyInstrumentsStore` and
 * `PostInstrumentTests.testStoreSyncsToTheAccountAndKeepsRefusedInstrumentsOnDevice`,
 * `testServerRowsThatDoNotLoadAreSkipped`, `testExportAndImportRoundTrip`).
 */
class MyInstrumentsStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private var time = Instant.parse("2026-11-23T10:00:00Z")
    private fun tick(): Instant { time = time.plusSeconds(1); return time }

    /** iOS `FakeRemote`: rows in memory; refuses the ids in [refuse]; [failNext] throws once. */
    private inner class FakeRemote : MyInstrumentsRemote {
        val rows = mutableListOf<MyInstrumentsRemote.Row>()
        val refuse = mutableSetOf<UUID>()
        var failNext = false
        var onFetch: () -> Unit = {}
        val calls = mutableListOf<String>()

        private fun maybeFail() { if (failNext) { failNext = false; throw IOException("offline") } }

        override suspend fun fetch(): List<MyInstrumentsRemote.Row> {
            calls += "fetch"; maybeFail(); onFetch(); return rows.toList()
        }
        override suspend fun insert(row: MyInstrumentsRemote.Row): MyInstrumentsRemote.InsertResult {
            calls += "insert ${row.id}"; maybeFail()
            if (row.id in refuse) return MyInstrumentsRemote.InsertResult.REFUSED
            if (rows.any { it.id == row.id }) return MyInstrumentsRemote.InsertResult.DUPLICATE
            val now = tick().toString()
            rows += row.copy(createdAt = now, updatedAt = now)
            return MyInstrumentsRemote.InsertResult.UPLOADED
        }
        override suspend fun update(id: UUID, spec: JsonElement) {
            calls += "update $id"; maybeFail()
            val index = rows.indexOfFirst { it.id == id }
            if (index >= 0) rows[index] = rows[index].copy(spec = spec, updatedAt = tick().toString())
        }
        override suspend fun delete(id: UUID) {
            calls += "delete $id"; maybeFail(); rows.removeAll { it.id == id }
        }
    }

    private val published = mutableListOf<List<KeptInstrument>>()

    private fun store(remote: MyInstrumentsRemote?, scope: CoroutineScope, directory: File = tmp.root) =
        MyInstrumentsStore(directory, remote, scope, clock = ::tick, publish = { published += it })

    private val document = InstrumentSamples.generated()

    @Test fun testStoreSyncsToTheAccountAndKeepsRefusedInstrumentsOnDevice() = runTest {
        val remote = FakeRemote()
        val store = store(remote, this)
        val post = UUID.randomUUID()
        val closedPost = UUID.randomUUID()

        val saved = store.save(document, post, "ana")
        assertEquals(saved.id, store.save(document, post, "ana").id)
        assertTrue(store.hasSaved(post))
        val remix = store.remix(document, closedPost, "ben")
        assertEquals(MyInstrument.Kind.REMIXED, remix.kind)
        assertNotEquals(document.spec.id, remix.document.spec.id)
        store.sync()
        assertTrue("Nothing syncs while signed out.", remote.rows.isEmpty())

        // Signing in adopts the signed-out instruments; the server refuses the no-remix one.
        remote.refuse += remix.id
        val account = UUID.randomUUID()
        store.setAccount(account)
        assertEquals(2, store.items.value.size)
        store.sync()
        assertEquals(listOf(saved.id), remote.rows.map { it.id })
        assertEquals("saved", remote.rows.first().kind)
        assertEquals(post, remote.rows.first().sourceVideoId)
        assertEquals(document.json, remote.rows.first().spec)
        assertTrue(store.isDeviceOnly(remix.id))
        assertFalse(store.isDeviceOnly(saved.id))
        assertEquals(setOf(remix.id), store.deviceOnly.value)
        assertNull(store.syncError.value)

        // Another device added one.
        val other = MyInstrumentsRemote.Row(
            UUID.randomUUID(), document.remixCopy("other1").json, "created", null, tick().toString(), time.toString(),
        )
        remote.rows += other
        store.sync()
        assertTrue(store.items.value.any { it.id == other.id && it.kind == MyInstrument.Kind.CREATED })

        // Edits and deletes reach the server.
        store.delete(saved.id)
        val mine = store.item(other.id)!!
        store.update(mine.id, mine.document.setting(listOf("name"), JsonPrimitive("Renamed")))
        store.sync()
        assertFalse(remote.rows.any { it.id == saved.id })
        assertEquals(JsonPrimitive("Renamed"), (remote.rows.first { it.id == other.id }.spec as JsonObject)["name"])

        // Deleted on another device.
        remote.rows.removeAll { it.id == other.id }
        store.sync()
        assertNull(store.item(other.id))
        assertNotNull("Device-only instruments stay.", store.item(remix.id))

        // Another account starts empty; the first account's instruments come back with it.
        store.setAccount(UUID.randomUUID())
        assertTrue(store.items.value.isEmpty())
        store.setAccount(account)
        assertEquals(listOf(remix.id), store.items.value.map { it.id })
    }

    @Test fun testServerRowsThatDoNotLoadAreSkipped() = runTest {
        val remote = FakeRemote()
        remote.rows += MyInstrumentsRemote.Row(
            UUID.randomUUID(),
            buildJsonObject {
                put("format", "handstrudel.instrument"); put("format_version", 3); put("id", "future.pads"); put("name", "Pads")
            },
            "saved", null, time.toString(), time.toString(),
        )
        // A row whose kind this version does not know is skipped too.
        remote.rows += MyInstrumentsRemote.Row(UUID.randomUUID(), document.json, "borrowed", null, time.toString(), time.toString())
        val store = store(remote, this)
        store.setAccount(UUID.randomUUID())
        store.sync()
        assertTrue("Files this version can't load stay on the server, unused.", store.items.value.isEmpty())
        assertNull(store.syncError.value)
    }

    @Test fun signedOutInstrumentsMoveIntoTheAccountAndTheDeviceFileIsCleared() = runTest {
        val store = store(null, this)
        val created = store.addCreated(document).getOrThrow()
        assertTrue(File(tmp.root, "instruments-device.json").isFile)
        val account = UUID.fromString("ABCDEF00-0000-0000-0000-000000000001")
        store.setAccount(account)
        assertEquals(listOf(created.id), store.items.value.map { it.id })
        store.setAccount(null)
        assertTrue("Signing out shows the (now empty) device list.", store.items.value.isEmpty())
        store.setAccount(account)
        // Not written yet: the account's file is written by the next change or sync, as on iOS.
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun eachAccountKeepsItsOwnFile() = runTest {
        val remote = FakeRemote()
        val store = store(remote, this)
        val first = UUID.fromString("ABCDEF00-0000-0000-0000-000000000001")
        val second = UUID.randomUUID()
        store.setAccount(first)
        val a = store.addCreated(document).getOrThrow()
        assertTrue("Files are named by the lowercase account id.", File(tmp.root, "instruments-abcdef00-0000-0000-0000-000000000001.json").isFile)
        store.setAccount(second)
        assertTrue(store.items.value.isEmpty())
        store.addCreated(document.remixCopy("second")).getOrThrow()
        store.setAccount(first)
        assertEquals(listOf(a.id), store.items.value.map { it.id })

        // The cache survives a relaunch.
        val relaunched = store(remote, this)
        relaunched.setAccount(first)
        assertEquals(listOf(a.id), relaunched.items.value.map { it.id })
        assertEquals(document, relaunched.items.value.single().document)
    }

    @Test fun savingTheSamePostTwiceKeepsOneAndAChangedFileIsANewSave() = runTest {
        val store = store(null, this)
        val post = UUID.randomUUID()
        assertFalse(store.hasSaved(post))
        val first = store.save(document, post, "ana")
        assertEquals(first.id, store.save(document, post, "ana").id)
        assertEquals(1, store.items.value.size)
        assertEquals("Saved from @ana", first.origin)
        val changed = document.setting(listOf("name"), JsonPrimitive("Other"))
        assertNotEquals(first.id, store.save(changed, post, "ana").id)
        assertTrue(store.hasSaved(post))
        assertFalse(store.hasSaved(UUID.randomUUID()))
    }

    @Test fun testExportAndImportRoundTrip() = runTest {
        val store = store(null, this)
        val file = document.exportFile(tmp.newFolder("export"))
        val imported = store.importFile(file.readBytes())
        assertEquals(MyInstrument.Kind.IMPORTED, imported.kind)
        assertEquals("Imported file", imported.origin)
        assertEquals(document, imported.document)
        assertEquals("Importing the same file twice keeps one.", imported.id, store.importFile(file.readBytes()).id)
        assertEquals(1, store.items.value.size)

        // Edit, export and import again: the edited copy is already kept.
        val edited = imported.document.setting(listOf("name"), JsonPrimitive("Orbit 2"))
        store.update(imported.id, edited)
        val again = store.item(imported.id)!!.document.exportFile(tmp.newFolder("again"))
        assertEquals(imported.id, store.importFile(again.readBytes()).id)

        assertThrows(InstrumentLoadException::class.java) {
            store.importFile(InstrumentSamples.GENERATED_JSON.replace("split_wheel", "hexagon").toByteArray())
        }
        assertThrows(InstrumentLoadException::class.java) { store.importFile("not json".toByteArray()) }
        assertEquals(1, store.items.value.size)

        // The cache survives a relaunch.
        val relaunched = store(null, this)
        relaunched.ensureLoaded()
        assertEquals(listOf("Orbit 2"), relaunched.items.value.map { it.name })
    }

    @Test fun updateChangesOnlyEditableItemsAndMarksThemEdited() = runTest {
        val remote = FakeRemote()
        val store = store(remote, this)
        store.setAccount(UUID.randomUUID())
        val saved = store.save(document, UUID.randomUUID(), "ana")
        val created = store.addCreated(document.remixCopy("c1")).getOrThrow()
        store.sync()
        remote.calls.clear()

        val renamed = document.setting(listOf("name"), JsonPrimitive("Renamed"))
        store.update(saved.id, renamed)
        assertEquals("A saved instrument is not editable.", document, store.item(saved.id)!!.document)
        store.update(UUID.randomUUID(), renamed)
        store.update(created.id, created.document)
        store.sync()
        assertEquals("Nothing changed, so nothing is sent.", listOf("fetch"), remote.calls)

        val before = store.item(created.id)!!.updatedAt
        val edited = created.document.setting(listOf("name"), JsonPrimitive("Mine"))
        store.update(created.id, edited)
        assertTrue(store.item(created.id)!!.updatedAt > before)
        remote.calls.clear()
        store.sync()
        assertEquals(listOf("update ${created.id}", "fetch"), remote.calls)
    }

    @Test fun deletesAreSentOnceAndOnlyForUploadedItems() = runTest {
        val remote = FakeRemote()
        val store = store(remote, this)
        store.setAccount(UUID.randomUUID())
        val uploaded = store.addCreated(document).getOrThrow()
        store.sync()
        val local = store.addCreated(document.remixCopy("l1")).getOrThrow()
        store.delete(local.id)
        store.delete(uploaded.id)
        remote.calls.clear()
        store.sync()
        assertEquals(listOf("delete ${uploaded.id}", "fetch"), remote.calls)
        remote.calls.clear()
        store.sync()
        assertEquals(listOf("fetch"), remote.calls)
        assertTrue(store.items.value.isEmpty())
    }

    @Test fun theNewerServerCopyWinsUnlessEditedHere() = runTest {
        val remote = FakeRemote()
        val store = store(remote, this)
        store.setAccount(UUID.randomUUID())
        val item = store.addCreated(document).getOrThrow()
        store.sync()

        // Edited on another device, later.
        val elsewhere = document.setting(listOf("name"), JsonPrimitive("Elsewhere"))
        val index = remote.rows.indexOfFirst { it.id == item.id }
        remote.rows[index] = remote.rows[index].copy(spec = elsewhere.json, updatedAt = time.plusSeconds(60).toString())
        store.sync()
        assertEquals("Elsewhere", store.item(item.id)!!.name)

        // An older server copy does not replace this device's.
        remote.rows[index] = remote.rows[index].copy(spec = document.json, updatedAt = "2020-01-01T00:00:00+00:00")
        store.sync()
        assertEquals("Elsewhere", store.item(item.id)!!.name)

        // Edited here: the server's newer copy waits until the local edit has gone up.
        val here = elsewhere.setting(listOf("name"), JsonPrimitive("Here"))
        store.update(item.id, here)
        remote.rows[index] = remote.rows[index].copy(spec = elsewhere.json, updatedAt = time.plusSeconds(600).toString())
        // The update itself fails, so the item stays edited and the merge keeps "Here".
        remote.failNext = true
        store.sync()
        assertEquals(MyInstrumentsStore.SYNC_FAILED, store.syncError.value)
        assertEquals("Here", store.item(item.id)!!.name)
    }

    @Test fun theLimitIs500() = runTest {
        val store = store(null, this)
        repeat(MyInstrumentsStore.LIMIT) { store.addCreated(document).getOrThrow() }
        val refused = store.addCreated(document)
        assertEquals("You have 500 instruments. Delete some to keep more.", refused.exceptionOrNull()?.message)
        val e = assertThrows(MyInstrumentsException::class.java) { store.save(document, UUID.randomUUID(), null) }
        assertEquals(MyInstrumentsStore.LIMIT_MESSAGE, e.message)
        assertEquals(500, store.items.value.size)
    }

    @Test fun aFailedSyncKeepsTheLocalDataAndSaysSo() = runTest {
        val remote = FakeRemote()
        val store = store(remote, this)
        store.setAccount(UUID.randomUUID())
        val item = store.addCreated(document).getOrThrow()
        remote.failNext = true
        store.sync()
        assertEquals("Couldn't sync your instruments. They're safe on this device.", store.syncError.value)
        assertEquals(listOf(item.id), store.items.value.map { it.id })
        assertFalse(store.isSyncing.value)
        store.sync()
        assertNull(store.syncError.value)
        assertEquals(listOf(item.id), remote.rows.map { it.id })
    }

    @Test fun aSyncWhoseAccountChangedMidwayIsDiscarded() = runTest {
        val remote = FakeRemote()
        val store = store(remote, this)
        val first = UUID.randomUUID()
        store.setAccount(first)
        remote.rows += MyInstrumentsRemote.Row(UUID.randomUUID(), document.json, "created", null, time.toString(), time.toString())
        remote.onFetch = { store.setAccount(UUID.randomUUID()) }
        store.sync()
        assertTrue("The other account's list is not touched by the first account's rows.", store.items.value.isEmpty())
        remote.onFetch = {}
        store.setAccount(first)
        assertTrue("Nothing was merged into the first account either.", store.items.value.isEmpty())
    }

    @Test fun everyChangeIsPublishedForThePicker() = runTest {
        val source = UUID.randomUUID()
        val store = store(null, this)
        store.save(document, source, "ana")
        assertEquals(listOf(KeptInstrument(document, source)), published.last())
        val created = store.addCreated(document.remixCopy("p1")).getOrThrow()
        assertEquals(2, published.last().size)
        store.delete(created.id)
        assertEquals(listOf(KeptInstrument(document, source)), published.last())
    }

    @Test fun signedOutEverythingIsOnThisDeviceOnly() = runTest {
        val store = store(FakeRemote(), this)
        val item = store.addCreated(document).getOrThrow()
        assertTrue(store.isDeviceOnly(item.id))
        assertEquals(setOf(item.id), store.deviceOnly.value)
        store.setAccount(UUID.randomUUID())
        assertFalse(store.isDeviceOnly(item.id))
    }

    @Test fun aCachedFileThatNoLongerLoadsIsDroppedNotTheCache() = runTest {
        val store = store(null, this)
        val kept = store.addCreated(document).getOrThrow()
        val file = File(tmp.root, "instruments-device.json")
        val text = file.readText()
        // Add a second item whose document the loader refuses.
        val bad = text.replace("\"items\":[", "\"items\":[{\"id\":\"${UUID.randomUUID()}\",\"document\":{\"format\":\"x\"},\"kind\":\"created\",\"createdAt\":\"$time\",\"updatedAt\":\"$time\"},")
        assertNotEquals(text, bad)
        file.writeText(bad)
        val relaunched = store(null, this)
        relaunched.ensureLoaded()
        assertEquals(listOf(kept.id), relaunched.items.value.map { it.id })

        // A file that is not a cache at all reads as empty.
        file.writeText("{\"items\":[]}")
        val broken = store(null, this)
        broken.ensureLoaded()
        assertTrue(broken.items.value.isEmpty())
    }

    @Test fun theCacheIsReadInTheBackgroundAtLaunch() = runTest {
        store(null, this).addCreated(document).getOrThrow()
        val launched = MyInstrumentsStore(
            tmp.root, null, this, clock = ::tick, publish = { published += it },
            io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        assertTrue(launched.items.value.isEmpty())
        launched.loadInBackground()
        advanceUntilIdle()
        assertEquals(1, launched.items.value.size)
        assertEquals(1, published.last().size)
    }

    @Test fun syncInBackgroundRunsOnTheStoresScope() = runTest {
        val remote = FakeRemote()
        val store = store(remote, this)
        store.setAccount(UUID.randomUUID())
        store.addCreated(document).getOrThrow()
        store.syncInBackground()
        advanceUntilIdle()
        assertEquals(1, remote.rows.size)
    }

    @Test fun aCancelledSyncStillWritesTheInstrumentsMovedInAtSignIn() = runTest {
        store(null, this).addCreated(document).getOrThrow()
        val stalled = object : MyInstrumentsRemote {
            override suspend fun fetch(): List<MyInstrumentsRemote.Row> = kotlinx.coroutines.awaitCancellation()
            override suspend fun insert(row: MyInstrumentsRemote.Row): MyInstrumentsRemote.InsertResult =
                kotlinx.coroutines.awaitCancellation()
            override suspend fun update(id: UUID, spec: JsonElement) = Unit
            override suspend fun delete(id: UUID) = Unit
        }
        val store = store(stalled, this)
        val account = UUID.randomUUID()
        store.setAccount(account)
        assertFalse("The device file is cleared at sign-in.", File(tmp.root, "instruments-device.json").readText().contains(document.name))
        val job = launch { store.sync() }
        runCurrent()
        assertTrue(store.isSyncing.value)
        job.cancel()
        advanceUntilIdle()
        assertFalse(store.isSyncing.value)
        assertNull("A cancellation is not a sync failure.", store.syncError.value)

        val reopened = store(null, this)
        reopened.setAccount(account)
        assertEquals(listOf(document), reopened.items.value.map { it.document })
    }

    @Test fun readsBeforeTheBackgroundLoadSeeTheKeptList() = runTest {
        val kept = store(null, this).addCreated(document).getOrThrow()
        val launched = MyInstrumentsStore(
            tmp.root, null, this, clock = ::tick, publish = { published += it },
            io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        launched.loadInBackground()
        assertTrue("The background read has not run yet.", launched.items.value.isEmpty())
        assertTrue(launched.contains(document))
        assertEquals(kept.id, launched.item(kept.id)?.id)
        assertTrue(launched.isDeviceOnly(kept.id))
        advanceUntilIdle()
        assertEquals(listOf(kept.id), launched.items.value.map { it.id })

        val other = MyInstrumentsStore(
            tmp.root, null, this, clock = ::tick, io = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
        )
        assertTrue("Through the interface ai's panel uses.", (other as MyInstrumentsApi).contains(document))
    }
}
