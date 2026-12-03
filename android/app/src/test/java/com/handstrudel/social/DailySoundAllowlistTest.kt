package com.handstrudel.social

import com.handstrudel.models.CHORD_PROGRESSIONS
import com.handstrudel.models.HAND_THEMES
import com.handstrudel.models.SOUNDFONT_INSTRUMENTS
import com.handstrudel.models.Scale
import com.handstrudel.models.WAVEFORMS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * iOS `DailySoundTests.testServerFreeSoundListMatchesTheAppCatalog`. The server only auto-picks
 * sounds a player without Pro can open; its allowlist must match this app's catalog, or the
 * daily sound could show "Unlock" to free players (or name a sound Android cannot play).
 */
class DailySoundAllowlistTest {
    /** The migration, found from the test's working directory (`android/app`) upwards. */
    private val sql: String by lazy {
        val name = "supabase/migrations/20261121040000_daily_sound_streaks.sql"
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, name).isFile) dir = dir.parentFile
        File(checkNotNull(dir) { "$name not found above ${File("").absolutePath}" }, name).readText()
    }

    private val server: Map<String, Set<String>> by lazy {
        val block = sql.substringAfter("-- BEGIN FREE SOUND VALUES").substringBefore("-- END FREE SOUND VALUES")
        Regex("""\('(\w+)', '([^']+)'\)""").findAll(block)
            .groupBy({ it.groupValues[1] }, { it.groupValues[2] })
            .mapValues { it.value.toSet() }
    }

    @Test fun theServerListsTheFourKindsOfSoundValue() {
        assertEquals(setOf("soundfont", "waveform", "scale", "progression"), server.keys)
        assertEquals(8, server.getValue("soundfont").size)
        assertEquals(38, server.getValue("waveform").size)
    }

    @Test fun freeSoundFontsMatchTheCatalog() {
        assertEquals(SOUNDFONT_INSTRUMENTS.filter { it.packId == null }.map { it.id }.toSet(), server["soundfont"])
    }

    @Test fun freeWaveformsMatchTheCatalog() {
        assertEquals(WAVEFORMS.filter { it.packId == null }.map { it.id }.toSet(), server["waveform"])
    }

    @Test fun freeScalesMatchTheCatalog() {
        assertEquals(Scale.entries.filter { it.packId == null }.map { it.rawValue }.toSet(), server["scale"])
    }

    @Test fun freeProgressionsMatchTheCatalog() {
        assertEquals((CHORD_PROGRESSIONS.filter { it.packId == null }.map { it.id } + "custom").toSet(), server["progression"])
    }

    @Test fun everyThemeTheServerLendsExistsAndIsWorthLending() {
        val lent = Regex("""themes constant text\[\] := array\[([^\]]+)\]""").find(sql)!!.groupValues[1]
            .split(",").map { it.trim().trim('\'') }
        assertEquals(listOf("fire_ice", "purple_gold", "matrix", "sunset", "ocean"), lent)
        for (id in lent) {
            val theme = HAND_THEMES.firstOrNull { it.id == id }
            assertTrue("Hand theme $id is missing", theme != null)
            assertTrue("Hand theme $id is free, so lending it gives nothing", theme!!.isPremium)
        }
    }
}
