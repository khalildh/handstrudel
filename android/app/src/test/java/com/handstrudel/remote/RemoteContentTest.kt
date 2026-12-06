package com.handstrudel.remote

import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.instruments.InstrumentLibrary
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The wiring `RemoteLaunch.start` sets up: config values reach [RemoteKeys], the catalogue
 * reaches [InstalledInstruments], and `instruments.remote_enabled` turning off empties it.
 */
class RemoteContentTest {
    private lateinit var directory: File

    @Before fun setUp() {
        directory = Files.createTempDirectory("RemoteContentTest").toFile()
        RemoteKeys.resetForTests()
        RemoteContent.resetForTests()
    }

    @After fun tearDown() {
        directory.deleteRecursively()
        RemoteKeys.resetForTests()
        RemoteContent.resetForTests()
        InstalledInstruments.setCatalog(emptyList())
        InstrumentLibrary.resetForTests()
    }

    private fun configRow(id: Int, key: String, value: Boolean) =
        """{"id":$id,"key":"$key","value":$value,"rollout_percent":100,"priority":0}"""

    private val catalogBody =
        """{"format":"handstrudel.instrument","format_version":1,"id":"community.a","name":"A",""" +
            """"surface":{"type":"split_wheel","radius":1,"rest_radius":0.3,"octave_band_radius":0.75},""" +
            """"chords":{"side":"left"},"notes":{"source":"scale_one_octave","octave_band":true}}"""

    @Test fun storesPublishThroughTheProcessHolder() = runBlocking {
        val files = RemoteContentFiles(File(directory, RemoteContentFiles.DIRECTORY))
        var configResponse = "[" + configRow(1, "feed.enabled", false) + "]"
        val fetcher = RemoteFetcher { name, _ ->
            when (name) {
                RemoteRpc.APP_CONFIG -> configResponse
                else -> """[{"id":"community.a","format_version":1,"body":${JsonPrimitive(catalogBody)},"sort_order":0}]"""
            }
        }
        val config = RemoteConfig(fetcher, files, InMemoryPrefsStore(), "1.0.3", publish = RemoteContent::onValues)
        val catalog = InstrumentCatalog(fetcher, files, "1.0.3", publish = RemoteContent::onCatalog)
        RemoteContent.install(config, catalog)

        RemoteContent.refreshIfNeeded()
        assertFalse(RemoteKeys.current.feedEnabled)
        assertEquals(listOf("community.a"), InstalledInstruments.catalog.value.map { it.id })

        configResponse = "[" + configRow(1, "instruments.remote_enabled", false) + "]"
        config.refresh()
        assertTrue(RemoteKeys.current.feedEnabled)
        assertFalse(RemoteKeys.current.remoteInstrumentsEnabled)
        assertTrue("switched off: nothing downloaded is installed", InstalledInstruments.catalog.value.isEmpty())
    }

    @Test fun beforeLaunchRefreshingDoesNothing() = runBlocking {
        RemoteContent.refreshIfNeeded()
        assertEquals(RemoteValues(), RemoteKeys.current)
    }
}
