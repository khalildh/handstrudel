package com.handstrudel.remote

import com.handstrudel.app.InMemoryPrefsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Executors

/**
 * iOS `RemoteConfigTests` (defaults, fetching, caching, throttling, the update prompt) against
 * [RemoteConfig] with a fake fetcher, a temporary cache directory, in-memory prefs and a fake
 * clock.
 */
class RemoteConfigStoreTest {
    private lateinit var directory: File
    private lateinit var files: RemoteContentFiles
    private val prefs = InMemoryPrefsStore(mutableMapOf(RemoteInstall.PREFS_KEY to "2F6C9A7E-1B4D-4C11-9E0A-5D2B7C3E8F10"))
    private val clock = FakeClock()

    @Before fun setUp() {
        directory = Files.createTempDirectory("RemoteConfigStoreTest").toFile()
        files = RemoteContentFiles(File(directory, RemoteContentFiles.DIRECTORY))
    }

    @After fun tearDown() {
        directory.deleteRecursively()
    }

    private fun makeConfig(
        version: String = "1.0.3",
        debug: Boolean = false,
        publish: (RemoteValues) -> Unit = {},
        fetch: suspend (name: String, params: JsonObject) -> String,
    ) = RemoteConfig(RemoteFetcher { name, params -> fetch(name, params) }, files, prefs, version, clock.read, debug, publish)

    private fun rows(vararg rows: Pair<String, JsonElement>): String = JsonArray(
        rows.mapIndexed { index, (key, value) ->
            JsonObject(
                mapOf(
                    "id" to JsonPrimitive(index + 1), "key" to JsonPrimitive(key), "value" to value,
                    "rollout_percent" to JsonPrimitive(100), "priority" to JsonPrimitive(0),
                ),
            )
        },
    ).toString()

    private val offline: suspend (String, JsonObject) -> String = { _, _ -> throw IOException("offline") }

    @Test fun testDefaultsWithoutCacheOrNetworkMatchTodaysBehaviour() = runBlocking {
        val config = makeConfig(fetch = offline)
        config.refresh()
        assertTrue(config.feedEnabled)
        assertEquals(10, config.feedPageSize)
        assertEquals("Pro", config.proTitle)
        assertEquals(
            listOf("128 instruments", "Every scale, from modes to exotic", "Every chord progression", "Every preset and drum pack"),
            config.proFeatures,
        )
        assertNull(config.proNote)
        assertEquals(UpdateRequirement.None, config.updateRequirement)
        assertTrue(config.remoteInstrumentsEnabled)
        assertFalse(config.instrumentSurfacesEnabled)
        assertFalse(config.aiInstrumentsEnabled)
        assertEquals("https://apps.apple.com/app/id6764415289", config.appStoreUrl)
        assertNull(config.lastSuccess)
        assertFalse(files.exists(RemoteContentFiles.CONFIG_CACHE))
        assertEquals(RemoteValues(), config.current)
    }

    @Test fun notConfiguredSocialIsAFailedFetch() = runBlocking {
        val fetcher = SupabaseRemoteFetcher(baseUrl = { "https://example.invalid" }, anonKey = { "YOUR-KEY" }, isConfigured = { false })
        val config = RemoteConfig(fetcher, files, prefs, "1.0.3", clock.read)
        config.refresh()
        assertEquals(RemoteValues(), config.current)
        assertNull(config.lastSuccess)
        assertTrue(config.lastFetchAttempt != null)
    }

    @Test fun theRequestIsTheConfigRpcForAndroid() = runBlocking {
        var seen: Pair<String, JsonObject>? = null
        val config = makeConfig { name, params -> seen = name to params; rows() }
        config.refresh()
        assertEquals("app_config_for", seen?.first)
        assertEquals("""{"p_platform":"android","p_app_version":"1.0.3"}""", seen?.second.toString())
    }

    @Test fun theSupabaseRequestUsesTheAnonKeyInBothHeaders() {
        val fetcher = SupabaseRemoteFetcher(baseUrl = { "https://project.supabase.co/" }, anonKey = { "anon" }, isConfigured = { true })
        val request = fetcher.request("app_config_for", RemoteRpc.configParams("1.0.3"))
        assertEquals("https://project.supabase.co/rest/v1/rpc/app_config_for", request.url.toString())
        assertEquals("POST", request.method)
        assertEquals("anon", request.header("apikey"))
        assertEquals("Bearer anon", request.header("Authorization"))
        assertEquals("application/json", request.header("Content-Type"))
        val body = okio.Buffer().also { request.body!!.writeTo(it) }.readUtf8()
        assertEquals("""{"p_platform":"android","p_app_version":"1.0.3"}""", body)
        assertEquals(10L, SupabaseRemoteFetcher.TIMEOUT_SECONDS)
    }

    @Test fun testFetchAppliesValuesAndCachesThem() = runBlocking {
        val published = mutableListOf<RemoteValues>()
        val config = makeConfig(publish = { published += it }) { _, params ->
            assertEquals(JsonPrimitive("1.0.3"), params["p_app_version"])
            rows("feed.enabled" to JsonPrimitive(false), "store.pro_note" to JsonPrimitive(" Holiday sale "))
        }
        assertEquals(listOf(RemoteValues()), published)
        config.refresh()
        assertFalse(config.feedEnabled)
        assertEquals("Holiday sale", config.proNote)
        assertEquals(clock.now, config.lastSuccess)
        assertEquals(2, published.size)
        assertFalse(published.last().feedEnabled)

        // Next launch, offline: the last good copy applies before any fetch.
        val offlineConfig = makeConfig(fetch = offline)
        assertFalse(offlineConfig.feedEnabled)
        assertEquals(clock.now, offlineConfig.lastSuccess)
        offlineConfig.refresh()
        assertFalse("a failed fetch keeps the cached copy", offlineConfig.feedEnabled)
        assertEquals("Holiday sale", offlineConfig.proNote)
    }

    /** `feed.page_size` is read once at launch from the copy the previous launch cached. */
    @Test fun testLaunchValuesComeFromThePreviousLaunchsCache() = runBlocking {
        fun launchPageSize(version: String) =
            RemoteConfig.launchFeedPageSize(RemoteConfig.valuesCachedAt(files, version, "x"))
        assertEquals("first launch: default", 10, launchPageSize("1.0.3"))
        val config = makeConfig { _, _ -> rows("feed.page_size" to JsonPrimitive(15)) }
        config.refresh()
        assertEquals(15, config.feedPageSize)
        assertEquals("next launch: the fetched value", 15, launchPageSize("1.0.3"))
        assertEquals("after an app update: default until the next fetch", 10, launchPageSize("1.0.4"))
    }

    @Test fun testMalformedResponseKeepsTheLastGoodCopy() = runBlocking {
        var response = rows("feed.enabled" to JsonPrimitive(false))
        val config = makeConfig { _, _ -> response }
        config.refresh()
        val success = config.lastSuccess
        response = """{"message":"oops"}"""
        clock.now += 1000
        config.refresh()
        assertFalse(config.feedEnabled)
        assertEquals(success, config.lastSuccess)
        // The cache is untouched too.
        assertFalse(makeConfig(fetch = offline).feedEnabled)
    }

    @Test fun testAnEmptySnapshotRollsBackToDefaults() = runBlocking {
        var response = rows("feed.enabled" to JsonPrimitive(false))
        val config = makeConfig { _, _ -> response }
        config.refresh()
        assertFalse(config.feedEnabled)
        response = rows()
        config.refresh()
        assertTrue("a deleted or disabled row falls back to the default", config.feedEnabled)
    }

    @Test fun testCacheIsDroppedWhenTheAppVersionChanges() = runBlocking {
        val old = makeConfig(version = "1.0.2") { _, _ -> rows("feed.enabled" to JsonPrimitive(false)) }
        old.refresh()
        val updated = makeConfig(version = "1.0.3", fetch = offline)
        assertTrue(updated.feedEnabled)
        assertNull(updated.lastSuccess)
    }

    @Test fun aBrokenCacheFileMeansDefaults() {
        files.write(RemoteContentFiles.CONFIG_CACHE, "{not json")
        assertEquals(RemoteValues(), makeConfig(fetch = offline).current)
    }

    @Test fun testFetchesAreThrottledToOnceEvery15Minutes() = runBlocking {
        var fetches = 0
        val config = makeConfig { _, _ -> fetches++; rows() }
        config.refreshIfNeeded()
        config.refreshIfNeeded()
        assertEquals(1, fetches)
        clock.now += 14 * 60 * 1000L
        config.refreshIfNeeded()
        assertEquals(1, fetches)
        clock.now += 2 * 60 * 1000L
        config.refreshIfNeeded()
        assertEquals(2, fetches)
        // `refresh` is not throttled.
        config.refresh()
        assertEquals(3, fetches)
    }

    @Test fun testFailedFetchesAreThrottledToo() = runBlocking {
        var fetches = 0
        val config = makeConfig { _, _ -> fetches++; throw IOException("timed out") }
        config.refreshIfNeeded()
        config.refreshIfNeeded()
        assertEquals(1, fetches)
    }

    @Test fun aFetchInFlightIsSharedNotRepeated() = runBlocking {
        var fetches = 0
        val gate = CompletableDeferred<Unit>()
        val config = makeConfig { _, _ -> fetches++; gate.await(); rows("feed.enabled" to JsonPrimitive(false)) }
        val first = async { config.refresh() }
        yield()
        val second = async { config.refresh() }
        yield()
        gate.complete(Unit)
        first.await()
        second.await()
        assertEquals(1, fetches)
        assertFalse(config.feedEnabled)
    }

    @Test fun aCancelledFetchDoesNotThrottleTheNextOne() = runBlocking {
        var fetches = 0
        val started = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        val config = makeConfig { _, _ ->
            fetches++
            if (fetches == 1) { started.complete(Unit); never.await() }
            rows("feed.enabled" to JsonPrimitive(false))
        }
        val first = launch { config.refreshIfNeeded() }
        started.await()
        first.cancelAndJoin()
        assertTrue("nothing was applied", config.feedEnabled)
        assertNull("the cancelled attempt is not kept", config.lastFetchAttempt)

        config.refreshIfNeeded()
        assertEquals("the next refresh is not throttled", 2, fetches)
        assertFalse(config.feedEnabled)
        // A completed fetch still throttles.
        config.refreshIfNeeded()
        assertEquals(2, fetches)
    }

    @Test fun theResponseIsResolvedAndCachedOffTheCallersThreadAndPublishedOnIt() = runBlocking {
        var workerThread: Thread? = null
        val worker = Executors.newSingleThreadExecutor { Thread(it, "remote-background").also { thread -> workerThread = thread } }
        try {
            val clockThreads = mutableListOf<Thread>()
            var publishThread: Thread? = null
            val config = RemoteConfig(
                fetcher = { _, _ -> rows("feed.enabled" to JsonPrimitive(false)) },
                files = files, prefs = prefs, appVersion = "1.0.3",
                clock = { synchronized(clockThreads) { clockThreads += Thread.currentThread() }; clock.now },
                publish = { publishThread = Thread.currentThread() },
                background = worker.asCoroutineDispatcher(),
            )
            val caller = Thread.currentThread()
            synchronized(clockThreads) { clockThreads.clear() }
            config.refresh()
            assertFalse(config.feedEnabled)
            // `prepare` reads the clock for the cache's time stamp.
            assertTrue(clockThreads.toString(), workerThread != null && clockThreads.any { it === workerThread })
            assertEquals(caller, publishThread)
            assertNotNull("cached", RemoteConfig.readCache(files, "1.0.3"))
        } finally {
            worker.shutdown()
        }
    }

    @Test fun testInstallIDIsRandomAndStable() {
        val store = InMemoryPrefsStore()
        val first = RemoteInstall.id(store)
        assertEquals(first, UUID.fromString(first).toString().uppercase())
        assertEquals(first, RemoteInstall.id(store))
        assertEquals(first, store.getString("remoteConfigInstallID"))
        assertNotEquals(first, RemoteInstall.id(InMemoryPrefsStore()))
        // The store keeps the id it finds.
        assertEquals("2F6C9A7E-1B4D-4C11-9E0A-5D2B7C3E8F10", makeConfig(fetch = offline).installId)
    }

    @Test fun testConfigDrivesTheUpdatePrompt() = runBlocking {
        var response = rows(
            "update.recommended_version" to JsonPrimitive("1.0.4"),
            "update.message" to JsonPrimitive("New sounds inside."),
        )
        val config = makeConfig { _, _ -> response }
        config.refresh()
        assertEquals(UpdateRequirement.Recommended("1.0.4"), config.updateRequirement)
        assertEquals("New sounds inside.", config.updateMessage)

        response = rows(
            "update.minimum_version" to JsonPrimitive("1.0.4"),
            "update.app_store_url" to JsonPrimitive("https://apps.apple.com/us/app/handstrudel/id6764415289"),
        )
        config.refresh()
        assertEquals(UpdateRequirement.Required("1.0.4"), config.updateRequirement)
        assertTrue(config.appStoreUrl.startsWith("https://apps.apple.com/"))
        assertNull(config.updateMessage)
    }

    @Test fun anUnparseableAppVersionIsNeverPrompted() = runBlocking {
        val config = makeConfig(version = "1.0.3-dev") { _, _ -> rows("update.minimum_version" to JsonPrimitive("9.0.0")) }
        config.refresh()
        assertEquals(UpdateRequirement.None, config.updateRequirement)
    }

    @Test fun theDebugFixtureFileReplacesTheResponseOnlyInDebugBuilds() = runBlocking {
        files.write(RemoteContentFiles.CONFIG_FIXTURE, rows("feed.enabled" to JsonPrimitive(false)))
        var fetches = 0
        val release = makeConfig(debug = false) { _, _ -> fetches++; rows() }
        release.refresh()
        assertTrue(release.feedEnabled)
        assertEquals(1, fetches)

        val debug = makeConfig(debug = true) { _, _ -> fetches++; rows() }
        debug.refresh()
        assertFalse(debug.feedEnabled)
        assertEquals("the fixture replaces the network", 1, fetches)
    }
}
