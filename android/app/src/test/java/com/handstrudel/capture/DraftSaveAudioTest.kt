package com.handstrudel.capture

import android.provider.MediaStore
import com.handstrudel.capture.drafts.MediaStoreEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class DraftSaveAudioTest {
    private val utc = TimeZone.getTimeZone("UTC")
    // 2026-12-06 14:05:09 UTC.
    private val createdAt = 1_796_565_909_000L

    @Test fun unnamedTakeIsNamedByWhenItWasRecorded() {
        assertEquals("HandStrudel 2026-12-06 14.05.09.m4a", MediaStoreEntry.audioFileName(null, createdAt, utc))
        assertEquals("HandStrudel 2026-12-06 14.05.09.m4a", MediaStoreEntry.audioFileName("   ", createdAt, utc))
        assertEquals("HandStrudel 2026-12-06 14.05.09.m4a", MediaStoreEntry.audioFileName("/:*?", createdAt, utc))
    }

    @Test fun dateUsesTheGivenZone() {
        val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
        assertEquals("HandStrudel 2026-12-06 23.05.09.m4a", MediaStoreEntry.audioFileName(null, createdAt, tokyo))
    }

    @Test fun namedTakeUsesItsPrivateName() {
        assertEquals("HandStrudel - Night groove.m4a", MediaStoreEntry.audioFileName("Night groove", createdAt, utc))
    }

    @Test fun nameDropsCharactersFileSystemsReject() {
        assertEquals("HandStrudel - AC DC riff v2.m4a", MediaStoreEntry.audioFileName("AC/DC: riff\t\"v2\"?", createdAt, utc))
        assertEquals("HandStrudel - take.m4a", MediaStoreEntry.audioFileName("  ..take..  ", createdAt, utc))
        assertEquals("HandStrudel - a b.m4a", MediaStoreEntry.audioFileName("a\n\nb", createdAt, utc))
    }

    @Test fun longNameIsCutWithoutSplittingAnEmoji() {
        val name = MediaStoreEntry.audioFileName("x".repeat(79) + "🎹🎹", createdAt, utc)
        val stem = name.removePrefix("HandStrudel - ").removeSuffix(".m4a")
        assertEquals("x".repeat(79), stem)
        assertFalse(Character.isHighSurrogate(stem.last()))
        val long = MediaStoreEntry.audioFileName("y".repeat(200), createdAt, utc)
        assertEquals("HandStrudel - " + "y".repeat(MediaStoreEntry.TITLE_LIMIT) + ".m4a", long)
    }

    @Test fun audioGoesToMusicHandStrudelAsM4A() {
        val entry = MediaStoreEntry.audio("HandStrudel - x.m4a")
        assertEquals(MediaStoreEntry.Collection.AUDIO, entry.collection)
        assertEquals("Music/HandStrudel", entry.relativePath)
        assertEquals("audio/mp4", entry.mimeType)
    }

    @Test fun videoKeepsItsGalleryValues() {
        val entry = MediaStoreEntry.video("HandStrudel-1.mp4")
        assertEquals(MediaStoreEntry.Collection.VIDEO, entry.collection)
        assertEquals(
            mapOf(
                MediaStore.MediaColumns.DISPLAY_NAME to "HandStrudel-1.mp4",
                MediaStore.MediaColumns.MIME_TYPE to "video/mp4",
                MediaStore.MediaColumns.RELATIVE_PATH to "Movies/HandStrudel",
                MediaStore.MediaColumns.IS_PENDING to 1,
            ),
            entry.pendingValues(),
        )
    }

    @Test fun rowIsInsertedPendingAndPublishedAfterwards() {
        val values = MediaStoreEntry.audio("HandStrudel - x.m4a").pendingValues()
        assertEquals("_display_name", MediaStore.MediaColumns.DISPLAY_NAME)
        assertEquals("HandStrudel - x.m4a", values[MediaStore.MediaColumns.DISPLAY_NAME])
        assertEquals("audio/mp4", values[MediaStore.MediaColumns.MIME_TYPE])
        assertEquals("Music/HandStrudel", values[MediaStore.MediaColumns.RELATIVE_PATH])
        assertEquals(1, values[MediaStore.MediaColumns.IS_PENDING])
        assertEquals(mapOf(MediaStore.MediaColumns.IS_PENDING to 0), MediaStoreEntry.publishedValues())
        assertTrue(values.values.all { it is String || it is Int })
    }
}
