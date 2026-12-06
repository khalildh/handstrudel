package com.handstrudel.remote

import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentIssue
import com.handstrudel.instruments.InstrumentLibrary
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.remote.InstrumentCatalog.SkipReason
import com.handstrudel.support.SharedFiles
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executors

/**
 * iOS `InstrumentCatalogTests`: validation with the bundled loader, version skipping, merge
 * order and caching, plus the request parameters and what is published to
 * [InstalledInstruments].
 */
class InstrumentCatalogTest {
    private lateinit var directory: File
    private lateinit var files: RemoteContentFiles

    @Before fun setUp() {
        directory = Files.createTempDirectory("InstrumentCatalogTest").toFile()
        files = RemoteContentFiles(File(directory, RemoteContentFiles.DIRECTORY))
        // The bundled library as shipped (the files of shared/instruments/library).
        InstrumentLibrary.installFrom(SharedFiles.instrumentLibrary().map { it.readBytes() })
    }

    @After fun tearDown() {
        directory.deleteRecursively()
        InstrumentLibrary.resetForTests()
        InstalledInstruments.setCatalog(emptyList())
    }

    private fun body(
        id: String,
        name: String = "Remote Wheel",
        version: Int = 1,
        radius: Double = 1.0,
        extra: Map<String, JsonElement> = emptyMap(),
    ): String {
        val file = sortedMapOf<String, JsonElement>(
            "format" to JsonPrimitive("handstrudel.instrument"),
            "format_version" to JsonPrimitive(version),
            "id" to JsonPrimitive(id),
            "name" to JsonPrimitive(name),
            "surface" to obj("type" to JsonPrimitive("split_wheel"), "radius" to JsonPrimitive(radius),
                "rest_radius" to JsonPrimitive(0.3), "octave_band_radius" to JsonPrimitive(0.75)),
            "chords" to obj("side" to JsonPrimitive("right")),
            "notes" to obj("source" to JsonPrimitive("scale_one_octave"), "octave_band" to JsonPrimitive(true)),
        )
        file.putAll(extra)
        return JsonObject(file).toString()
    }

    private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(sortedMapOf(*pairs))

    private fun row(id: String, version: Int = 1, body: String? = null) =
        InstrumentCatalogRow(id, version, body ?: body(id, version = version), sortOrder = 0)

    private val bundledIds: Set<String> get() = InstrumentLibrary.all.map { it.id }.toSet()

    private fun encode(rows: List<InstrumentCatalogRow>): String =
        RemoteConfig.json.encodeToString(ListSerializer(InstrumentCatalogRow.serializer()), rows)

    private val published = mutableListOf<List<InstrumentSpec>>()

    private fun makeCatalog(
        enabled: () -> Boolean = { true },
        version: String = "1.0.3",
        debug: Boolean = false,
        fetch: suspend (String, JsonObject) -> String = { _, _ -> throw IOException("timed out") },
    ) = InstrumentCatalog(
        fetcher = { name, params -> fetch(name, params) },
        files = files,
        appVersion = version,
        bundled = { InstrumentLibrary.all },
        isEnabled = enabled,
        debug = debug,
        publish = { published += it },
    )

    // Validation

    @Test fun testValidFileIsAcceptedAndMergedAfterTheBundledLibrary() {
        val result = InstrumentCatalog.accept(listOf(row("community.big-wheel")), bundledIds)
        assertEquals(listOf("community.big-wheel"), result.instruments.map { it.id })
        assertTrue(result.skipped.isEmpty())
        assertEquals(InstrumentSpec.Side.RIGHT, result.instruments.first().chords.side)

        val merged = InstalledInstruments.merge(InstrumentLibrary.all, result.instruments)
        assertEquals(InstrumentLibrary.all.map { it.id } + "community.big-wheel", merged.map { it.id })
    }

    @Test fun testMalformedFilesAreRejected() {
        val rows = listOf(
            row("community.truncated", body = """{"format":"handstrudel.instrument","format_version":1,"""),
            row("community.not-instrument", body = """{"format":"something.else","format_version":1}"""),
            row("community.bad-surface", body = body("community.bad-surface",
                extra = mapOf("surface" to obj("type" to JsonPrimitive("piano"), "radius" to JsonPrimitive(1))))),
            row("community.no-name", body = body("community.no-name", name = "   ")),
            row("community.huge", body = body("community.huge",
                extra = mapOf("padding" to JsonPrimitive("x".repeat(InstrumentSpec.BYTE_LIMIT))))),
        )
        val result = InstrumentCatalog.accept(rows, bundledIds)
        assertTrue(result.instruments.isEmpty())
        assertEquals(
            listOf(
                SkipReason.Rejected(listOf(InstrumentIssue.MALFORMED)),
                SkipReason.Rejected(listOf(InstrumentIssue.UNSUPPORTED_FORMAT)),
                SkipReason.Rejected(listOf(InstrumentIssue.MALFORMED)),
                SkipReason.Rejected(listOf(InstrumentIssue.NAME_MISSING)),
                SkipReason.Rejected(listOf(InstrumentIssue.TOO_LARGE)),
            ),
            result.skipped.map { it.reason },
        )
        assertEquals(rows.map { it.id }, result.skipped.map { it.id })
    }

    @Test fun testFutureFormatFilesAreSkipped() {
        val rows = listOf(
            row("community.future", version = 3),
            // A row that claims format 1 but carries a format 3 file.
            row("community.sneaky", version = 1, body = body("community.sneaky", version = 3)),
        )
        val result = InstrumentCatalog.accept(rows, bundledIds)
        assertTrue(result.instruments.isEmpty())
        assertEquals(
            listOf(SkipReason.NewerFormat(3), SkipReason.Rejected(listOf(InstrumentIssue.UNSUPPORTED_VERSION))),
            result.skipped.map { it.reason },
        )
        // An app that reads only format 1 skips a format 2 row before loading it.
        val older = InstrumentCatalog.accept(listOf(row("community.v2", version = 2)), bundledIds, supportedFormat = 1)
        assertEquals(listOf(SkipReason.NewerFormat(2)), older.skipped.map { it.reason })
    }

    @Test fun testOutOfRangeValuesAreRepairedLikeBundledFiles() {
        val result = InstrumentCatalog.accept(listOf(row("community.wide", body = body("community.wide", radius = 3.0))), bundledIds)
        assertEquals(1.0, result.instruments.single().surface.radius, 0.0)
    }

    @Test fun testBundledFilesWinAndReservedIdsAreRefused() {
        val wide = SharedFiles.file("shared/instruments/library/wide-wheel.json").readText()
        val rows = listOf(
            row("demo.wide-wheel", body = wide.replace("Wide Wheel", "Hijacked")),
            row("builtin.scale-wheel", body = body("builtin.scale-wheel")),
            row("community.mismatch", body = body("community.other")),
            row("community.twice"),
            row("community.twice"),
        )
        val result = InstrumentCatalog.accept(rows, bundledIds)
        assertEquals(listOf("community.twice"), result.instruments.map { it.id })
        assertEquals(
            listOf(SkipReason.BundledCollision, SkipReason.ReservedId, SkipReason.IdMismatch, SkipReason.Duplicate),
            result.skipped.map { it.reason },
        )
        // A file whose own id is reserved is refused even when the row id is not.
        val sneaky = InstrumentCatalog.accept(listOf(row("community.x", body = body("builtin.x"))), bundledIds)
        assertEquals(listOf(SkipReason.ReservedId), sneaky.skipped.map { it.reason })

        val merged = InstalledInstruments.merge(InstrumentLibrary.all, listOf(InstrumentLibrary.splitWheel) + result.instruments)
        assertEquals(1, merged.count { it.id == InstrumentLibrary.SPLIT_WHEEL_ID })
        assertEquals("Wide Wheel", merged.first { it.id == "demo.wide-wheel" }.name)
    }

    /** Every shared instrument fixture is accepted or rejected the same way when it arrives from the catalogue as when it is bundled. */
    @Test fun testSharedFixturesBehaveTheSameWhenDownloaded() {
        val fixtures = SharedFiles.instrumentFixtures()
        assertTrue(fixtures.size >= 10)
        val failures = mutableListOf<String>()
        val pendingInLoader = mutableListOf<String>()
        for (file in fixtures) {
            val fixture = Json.parseToJsonElement(file.readText()).jsonObject
            val input = fixture.getValue("input")
            val expected = fixture.getValue("expect").jsonObject.getValue("accepted").jsonPrimitive.boolean
            val objectInput = input as? JsonObject
            val originalId = (objectInput?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content
            val id = originalId?.let { "remote.$it" } ?: "remote.unknown"
            val body = if (objectInput == null) JsonObject(emptyMap()) else if (originalId != null) {
                JsonObject(objectInput + ("id" to JsonPrimitive(id)))
            } else objectInput
            val row = InstrumentCatalogRow(id, formatVersion = 1, body = body.toString())
            val accepted = InstrumentCatalog.accept(listOf(row), bundledIds = emptySet()).instruments.isNotEmpty()
            // The same file as a bundled one: the catalogue never decides differently from the loader.
            val asBundled = InstrumentSpec.load(body.toString().toByteArray()).accepted
            if (accepted != asBundled) failures += "${file.name}: catalogue accepted=$accepted, loader accepted=$asBundled"
            if (asBundled != expected) {
                // The loader itself does not meet this fixture yet: format-2 layout checks are
                // format's (`InstrumentLayout.validated`, a stub until android/1.0.3-format
                // lands, docs/android-1.0.3-parity.md 3.2). Format's fixture tests own that
                // failure; once merged, every fixture is checked against `expect` here too.
                pendingInLoader += file.name
                continue
            }
            if (accepted != expected) failures += "${file.name}: expected accepted=$expected"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        // The exemption is pinned to exactly the fixtures format's stub cannot decide yet, so any
        // change in the loader fails here and no other fixture can hide behind it.
        // TODO(integrator): after merging android/1.0.3-format this set must be empty; then delete
        // `pendingInLoader` and the `continue` above so every fixture is checked against `expect`,
        // as iOS `InstrumentCatalogTests` does.
        assertEquals(
            "fixtures the loader decides against their `expect` (format's stub)",
            setOf("v2-orbs-drift-overlap.json", "v2-overlap.json", "v2-zone-invalid.json", "v2-zones-missing.json"),
            pendingInLoader.toSet(),
        )
    }

    // Fetching and caching

    @Test fun theRequestIsTheCatalogueRpcForAndroid() = runBlocking {
        var seen: Pair<String, JsonObject>? = null
        val catalog = makeCatalog { name, params -> seen = name to params; "[]" }
        catalog.refresh()
        assertEquals("instrument_catalog_for", seen?.first)
        assertEquals("""{"p_platform":"android","p_app_version":"1.0.3","p_max_format_version":2}""", seen?.second.toString())
    }

    @Test fun testDownloadedFilesAreCachedAndRevalidated() = runBlocking {
        val catalog = makeCatalog { _, params ->
            assertEquals(JsonPrimitive("1.0.3"), params["p_app_version"])
            encode(listOf(row("community.big-wheel"), row("community.future", version = 3)))
        }
        catalog.refresh()
        assertEquals(listOf("community.big-wheel"), catalog.remote.value.map { it.id })
        assertEquals("community.big-wheel", catalog.all.last().id)
        assertEquals(listOf("community.big-wheel"), published.last().map { it.id })

        val offline = makeCatalog()
        assertEquals("next launch starts from the cache", listOf("community.big-wheel"), offline.remote.value.map { it.id })
        assertEquals(listOf("community.big-wheel"), published.last().map { it.id })
        offline.refresh()
        assertEquals("a failed fetch keeps it", listOf("community.big-wheel"), offline.remote.value.map { it.id })

        val afterUpdate = makeCatalog(version = "1.0.4")
        assertTrue("a different app version refetches", afterUpdate.remote.value.isEmpty())
    }

    @Test fun cachedRowsAreValidatedAgainAtStart() {
        // A cache written by an earlier build that accepted a file the rules now refuse.
        val cached = InstrumentCatalog.CachedCatalog(
            "1.0.3", 1L,
            listOf(row("community.ok"), row("demo.wide-wheel", body = body("demo.wide-wheel")), row("community.bad", body = "{}")),
        )
        files.write(RemoteContentFiles.CATALOG_CACHE, RemoteConfig.json.encodeToString(InstrumentCatalog.CachedCatalog.serializer(), cached))
        assertEquals(listOf("community.ok"), makeCatalog().remote.value.map { it.id })
    }

    @Test fun testUnpublishedFilesDisappearOnTheNextFetch() = runBlocking {
        var rows = listOf(row("community.a"), row("community.b"))
        val catalog = makeCatalog { _, _ -> encode(rows) }
        catalog.refresh()
        rows = rows.drop(1)
        catalog.refresh()
        assertEquals(listOf("community.b"), catalog.remote.value.map { it.id })
        assertEquals(listOf("community.b"), published.last().map { it.id })
    }

    @Test fun testSwitchedOffHidesDownloadsAndSkipsFetching() = runBlocking {
        var fetches = 0
        val catalog = makeCatalog(enabled = { false }) { _, _ -> fetches++; encode(listOf(row("community.a"))) }
        catalog.refreshIfNeeded()
        assertEquals(0, fetches)
        catalog.apply(listOf(row("community.a")))
        assertEquals(InstrumentLibrary.all.map { it.id }, catalog.all.map { it.id })
        assertTrue(published.last().isEmpty())
    }

    @Test fun turningTheKeyOffAndOnRepublishes() = runBlocking {
        var enabled = true
        val catalog = makeCatalog(enabled = { enabled }) { _, _ -> encode(listOf(row("community.a"))) }
        catalog.refresh()
        assertEquals(listOf("community.a"), published.last().map { it.id })
        enabled = false
        catalog.publishCurrent()
        assertTrue(published.last().isEmpty())
        enabled = true
        catalog.publishCurrent()
        assertEquals(listOf("community.a"), published.last().map { it.id })
    }

    @Test fun testMalformedResponseKeepsTheLastGoodSet() = runBlocking {
        var response = encode(listOf(row("community.a")))
        val catalog = makeCatalog { _, _ -> response }
        catalog.refresh()
        response = "not json"
        catalog.refresh()
        assertEquals(listOf("community.a"), catalog.remote.value.map { it.id })
        response = """{"message":"oops"}"""
        catalog.refresh()
        assertEquals(listOf("community.a"), catalog.remote.value.map { it.id })
    }

    @Test fun catalogueFetchesAreThrottledLikeConfig() = runBlocking {
        val clock = FakeClock()
        var fetches = 0
        val catalog = InstrumentCatalog(
            fetcher = { _, _ -> fetches++; "[]" }, files = files, appVersion = "1.0.3",
            bundled = { InstrumentLibrary.all }, isEnabled = { true }, clock = clock.read,
        )
        catalog.refreshIfNeeded()
        catalog.refreshIfNeeded()
        assertEquals(1, fetches)
        clock.now += 15 * 60 * 1000L
        catalog.refreshIfNeeded()
        assertEquals(2, fetches)
    }

    @Test fun filesAreCheckedAndCachedOffTheCallersThreadAndPublishedOnIt() = runBlocking {
        var workerThread: Thread? = null
        val worker = Executors.newSingleThreadExecutor { Thread(it, "catalog-background").also { thread -> workerThread = thread } }
        try {
            val bundledThreads = mutableListOf<Thread>()
            val publishThreads = mutableListOf<Thread>()
            val catalog = InstrumentCatalog(
                fetcher = { _, _ -> encode(listOf(row("community.a"))) },
                files = files, appVersion = "1.0.3",
                bundled = { synchronized(bundledThreads) { bundledThreads += Thread.currentThread() }; InstrumentLibrary.all },
                isEnabled = { true },
                publish = { publishThreads += Thread.currentThread() },
                background = worker.asCoroutineDispatcher(),
            )
            val caller = Thread.currentThread()
            synchronized(bundledThreads) { bundledThreads.clear() }
            publishThreads.clear()
            catalog.refresh()
            assertEquals(listOf("community.a"), catalog.remote.value.map { it.id })
            // `accept` reads the bundled ids; it ran on the background dispatcher.
            assertEquals(listOf(workerThread), bundledThreads)
            assertEquals(listOf(caller), publishThreads)
            assertEquals(listOf("community.a"), InstrumentCatalog.readCache(files, "1.0.3")?.map { it.id })
        } finally {
            worker.shutdown()
        }
    }

    @Test fun theDebugFixtureFileReplacesTheResponseOnlyInDebugBuilds() = runBlocking {
        files.write(RemoteContentFiles.CATALOG_FIXTURE, encode(listOf(row("community.fixture"))))
        val release = makeCatalog { _, _ -> "[]" }
        release.refresh()
        assertTrue(release.remote.value.isEmpty())
        val debug = makeCatalog(debug = true) { _, _ -> "[]" }
        debug.refresh()
        assertEquals(listOf("community.fixture"), debug.remote.value.map { it.id })
    }

    @Test fun theLaunchWiringPublishesToInstalledInstruments() {
        RemoteContent.onCatalog(InstrumentCatalog.accept(listOf(row("community.a")), bundledIds).instruments)
        assertEquals(listOf("community.a"), InstalledInstruments.catalog.value.map { it.id })
        assertEquals("community.a", InstalledInstruments.all.value.last().id)
    }
}
