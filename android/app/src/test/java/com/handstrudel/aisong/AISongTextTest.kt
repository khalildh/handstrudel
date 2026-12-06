package com.handstrudel.aisong

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

/** Copy, labels, share text and file names (docs/ai-songs.md 2.1, 2.8, 2.15). */
class AISongTextTest {
    private val utc = ZoneOffset.UTC
    private val us = Locale.US
    private val ready = AISongFixtures.job("get_response_ready")
    private val fake = ready.copy(provider = "fake")
    private val copy = AISongCopy()

    @Test fun labelsShareTextAndSuffixes() {
        assertEquals("AI-generated · Made with Suno", AISongText.label(ready, copy))
        assertEquals("AI-generated · Test song (not made by Suno)", AISongText.label(fake, copy))
        assertEquals("AI-generated song made with HandStrudel and Suno.", AISongText.shareText(ready, copy))
        assertEquals("Test song from HandStrudel.", AISongText.shareText(fake, copy))
        assertEquals("Made with Suno", AISongText.fileSuffix(ready, copy))
        assertEquals("test", AISongText.fileSuffix(fake, copy))
        val custom = copy.copy(label = "Server label", shareText = "Server share")
        assertEquals("Server label", AISongText.label(ready, custom))
        assertEquals("Server share", AISongText.shareText(ready, custom))
        assertEquals("a fake job never uses the server's Suno copy", AISongCopy.FAKE_LABEL, AISongText.label(fake, custom))
    }

    @Test fun fileNames() {
        val v1 = ready.versions[0]
        assertEquals("HandStrudel AI song - Lo-fi - v1 (Made with Suno).mp3", AISongText.fileName(ready, v1, copy))
        assertEquals("HandStrudel AI song - Lo-fi - v1 (test).mp3", AISongText.fileName(fake, v1, copy))
        val odd = ready.copy(style = ready.style.copy(label = "R&B / Soul: \"90s\""))
        assertEquals("HandStrudel AI song - R-B - Soul- -90s- - v2 (Made with Suno).mp3", AISongText.fileName(odd, ready.versions[1], copy))
        val badExt = v1.copy(ext = "../")
        assertTrue(AISongText.fileName(ready, badExt, copy).endsWith(".mp3"))
    }

    @Test fun stylesAndVocals() {
        val failed = AISongFixtures.job("get_response_failed")
        assertEquals("Lo-fi", AISongText.styleName(ready))
        assertEquals("dreamy synth pop", AISongText.styleName(failed))
        assertEquals("Instrumental", AISongText.vocalsName(ready))
        assertEquals("With vocals", AISongText.vocalsName(ready.copy(instrumental = false)))
        assertEquals("Lo-fi · Night jam", AISongText.libraryRowTitle(ready, "Night jam"))
        assertEquals("Lo-fi", AISongText.libraryRowTitle(ready, null))
        assertEquals("AI-generated · Made with Suno · 2 versions", AISongText.libraryRowSubtitle(ready, copy))
        assertEquals(
            "AI-generated · Made with Suno · 1 version",
            AISongText.libraryRowSubtitle(ready.copy(versions = ready.versions.take(1)), copy),
        )
        assertEquals(AISongText.ROW_MAKING, AISongText.libraryRowSubtitle(AISongFixtures.job("get_response_generating"), copy))
        assertEquals(AISongText.ROW_FAILED, AISongText.libraryRowSubtitle(failed, copy))
        assertEquals("Inspired by your take “Night jam”", AISongText.inspiredBy("Night jam"))
        assertEquals("Inspired by one of your takes", AISongText.inspiredBy(null))
    }

    @Test fun allowanceLines() {
        val resets = Instant.parse("2027-01-01T00:00:00Z")
        assertEquals("2 of 3 AI songs left this month", AISongText.allowanceLine(AISongAllowance(3, 1, 2, resets), utc, us))
        assertEquals(
            "You've made your 3 AI songs for this month. You can make more from Jan 1, 2027.",
            AISongText.allowanceLine(AISongAllowance(3, 3, 0, resets), utc, us),
        )
        assertEquals(
            "You've used this month's tries. You can try again from Jan 1, 2027.",
            AISongText.allowanceLine(AISongAllowance(3, 2, 0, resets), utc, us),
        )
    }

    @Test fun errorCodes() {
        val status = AISongFixtures.status("status_signed_in")
        for (code in listOf("SIGNED_OUT", "PROFILE_REQUIRED", "CONSENT_REQUIRED", "UPLOAD_MISSING")) {
            assertNull(code, AISongText.messageFor(code))
        }
        assertEquals(AISongText.PLUS_NOT_LINKED, AISongText.messageFor("PLUS_REQUIRED"))
        assertEquals(AISongText.ACTIVE_ELSEWHERE, AISongText.messageFor("ANOTHER_IN_PROGRESS"))
        assertEquals("2 of 3 AI songs left this month", AISongText.messageFor("ALLOWANCE_USED", null, status, utc, us))
        // 2.15: with no allowance known the server's text is not shown for ALLOWANCE_USED.
        assertEquals("You've made your AI songs for this month.", AISongText.messageFor("ALLOWANCE_USED", "Server says"))
        assertEquals(AISongText.tooShort(6.0), AISongText.messageFor("SOURCE_TOO_SHORT", null, status))
        assertEquals(AISongText.EXPORT_FAILED, AISongText.messageFor("SOURCE_FORMAT"))
        assertEquals(AISongText.GENERIC, AISongText.messageFor(null))
        assertEquals(AISongText.GENERIC, AISongText.messageFor("INTERNAL", "stack trace"))
        assertEquals("A new code's server text", AISongText.messageFor("SOMETHING_NEW", "A new code's server text"))
        assertEquals(AISongText.GENERIC, AISongText.messageFor("SOMETHING_NEW", " "))
        assertEquals(
            "Today's AI songs are all taken. Try again tomorrow.",
            AISongText.messageFor("DAILY_CAP", null, status.copy(dailyResetsAt = null)),
        )
        assertTrue("CONSENT_REQUIRED" in AISongText.REFRESH_CODES)
        assertFalse("TRY_AGAIN" in AISongText.REFRESH_CODES)
    }

    @Test fun jobFailures() {
        assertEquals("Suno couldn't use this take or style. Try a different style or another take.", AISongText.failureText("rejected", false))
        assertEquals("The test provider couldn't use this take or style. Try a different style or another take.", AISongText.failureText("rejected", true))
        assertEquals(AISongText.failureText("canceled", false), AISongText.failureText("upload_expired", false))
        assertEquals("This AI song didn't finish.", AISongText.failureText("something_new", false))
        assertEquals("This AI song didn't finish.", AISongText.failureText(null, false))
    }

    @Test fun durationsAndCounters() {
        assertEquals("2:11", AISongText.duration(131.2))
        assertEquals("0:05", AISongText.duration(5.0))
        assertNull(AISongText.duration(null))
        assertNull(AISongText.duration(Double.NaN))
        assertEquals("0:42 of 2:11", AISongText.progressValue(42.0, 131.2))
        assertNull(AISongText.progressValue(42.0, null))
        assertEquals("17/120", AISongText.counter(17, 120))
        assertEquals("17 of 120 characters", AISongText.counterDescription(17, 120))
        assertEquals("You agreed on Dec 10, 2026.", AISongText.agreedOn(Instant.parse("2026-12-10T18:03:11Z"), utc, us))
    }

    @Test fun reportReasons() {
        assertEquals(listOf("offensive", "copies_existing", "voice", "other"), AISongText.REPORT_REASONS.map { it.first })
        assertEquals(300, AISongText.REPORT_NOTE_LIMIT)
    }
}
