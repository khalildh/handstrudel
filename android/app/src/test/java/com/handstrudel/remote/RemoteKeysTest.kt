package com.handstrudel.remote

import com.handstrudel.social.data.FeedService
import com.handstrudel.support.SharedFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

/**
 * [RemoteKeys], the one thing other workstreams read of remote config
 * (docs/android-1.0.3-parity.md 3.3; iOS `RemoteConfig`'s typed accessors and
 * `launchFeedPageSize`). The defaults are checked against the repo's
 * `shared/remote-config/keys.json`, never against a copy.
 *
 * Created by the 1.0.3 seams commit; owner: remote (`RemoteConfigKeysTest` checks the whole
 * key table once the resolver exists).
 */
class RemoteKeysTest {
    @Before @After fun restore() = RemoteKeys.resetForTests()

    private val keys = Json.parseToJsonElement(SharedFiles.file("shared/remote-config/keys.json").readText())
        .jsonObject.getValue("keys").jsonObject

    private fun default(key: String): JsonElement = keys.getValue(key).jsonObject.getValue("default")

    @Test fun theDefaultsAreTheSharedKeyTable() {
        val values = RemoteValues()
        assertEquals(default("feed.enabled").jsonPrimitive.boolean, values.feedEnabled)
        assertEquals(default("feed.page_size").jsonPrimitive.int, values.feedPageSize)
        assertEquals(default("store.pro_title").jsonPrimitive.content, values.proTitle)
        assertEquals(default("store.pro_features").jsonArray.map { it.jsonPrimitive.content }, values.proFeatures)
        assertEquals(default("instruments.remote_enabled").jsonPrimitive.boolean, values.remoteInstrumentsEnabled)
        assertEquals(default("instruments.surfaces_enabled").jsonPrimitive.boolean, values.instrumentSurfacesEnabled)
        assertEquals(default("ai_instruments.enabled").jsonPrimitive.boolean, values.aiInstrumentsEnabled)
        // docs/listen.md: both Listen switches ship off.
        assertEquals(default("listen.enabled").jsonPrimitive.boolean, values.listenEnabled)
        assertEquals(default("listen.creator_controls").jsonPrimitive.boolean, values.listenCreatorControls)

        // An empty string means "no line"; no version means "no update prompt".
        assertEquals("", default("store.pro_note").jsonPrimitive.content)
        assertNull(values.proNote)
        assertEquals("", default("update.message").jsonPrimitive.content)
        assertNull(values.updateMessage)
        assertEquals(JsonNull, default("update.minimum_version"))
        assertEquals(JsonNull, default("update.recommended_version"))
        assertEquals(UpdateRequirement.None, values.updateRequirement)
    }

    @Test fun untilRemotePublishesEveryReaderSeesTheDefaults() {
        assertEquals(RemoteValues(), RemoteKeys.current)
        assertEquals(RemoteValues(), RemoteKeys.values.value)
        assertEquals(10, RemoteKeys.launchFeedPageSize)
        // What 1.0.2 paged by.
        assertEquals(10, FeedService.PAGE_SIZE)
    }

    @Test fun publishReplacesTheLiveValues() {
        val published = RemoteValues(
            feedEnabled = false, feedPageSize = 20, proTitle = "Pro for everyone", proNote = "Includes every future pack",
            updateRequirement = UpdateRequirement.Recommended("1.0.4"), updateMessage = "Faster starts.",
            remoteInstrumentsEnabled = false, instrumentSurfacesEnabled = true, aiInstrumentsEnabled = true,
        )
        RemoteKeys.publish(published)
        assertSame(published, RemoteKeys.current)
        assertSame(published, RemoteKeys.values.value)

        // Paging does not follow a live change: it stays what the launch read.
        assertEquals(10, RemoteKeys.launchFeedPageSize)
    }

    @Test fun theLaunchPageSizeIsReadOnceAndThenFixed() {
        var reads = 0
        RemoteKeys.setLaunchFeedPageSize { reads++; 20 }
        assertEquals(0, reads)
        assertEquals(20, RemoteKeys.launchFeedPageSize)
        assertEquals(20, FeedService.PAGE_SIZE)
        assertEquals(1, reads)

        // Too late: lists already page by 20 for the life of the process.
        RemoteKeys.setLaunchFeedPageSize { 30 }
        RemoteKeys.publish(RemoteValues(feedPageSize = 30))
        assertEquals(20, RemoteKeys.launchFeedPageSize)
        assertEquals(1, reads)
    }

    @Test fun aLaunchPageSizeThatCannotBeReadIsTen() {
        RemoteKeys.setLaunchFeedPageSize { error("no cached config") }
        assertEquals(10, RemoteKeys.launchFeedPageSize)

        for (nonsense in listOf(0, -5)) {
            RemoteKeys.resetForTests()
            RemoteKeys.setLaunchFeedPageSize { nonsense }
            assertEquals(10, RemoteKeys.launchFeedPageSize)
        }
    }
}
