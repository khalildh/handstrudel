package com.handstrudel.social.daily

import com.handstrudel.models.HAND_THEMES
import com.handstrudel.models.HandTheme
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.data.RestJson
import com.handstrudel.social.model.Video
import com.handstrudel.store.StreakThemeLoan
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale

// Port of iOS `Social/DailySound.swift` (models, same-sound rule, formatting) and of the copy
// in `Social/DailySoundCard.swift`. Owner: discovery (1.0.2 #112).

/**
 * iOS `DailySoundPayload`: today's featured sound, its takes and the viewer's streak, from the
 * `daily_sound_today` RPC. Days roll over at 00:00 UTC for everyone; every time in here comes
 * from the server.
 */
data class DailySoundPayload(
    /** The UTC date, "yyyy-MM-dd". */
    val day: String,
    val startsAt: Instant,
    val endsAt: Instant,
    val serverNow: Instant,
    val sound: DailySound?,
    val takeCount: Int,
    val takes: List<Video>,
    /** Null when signed out. */
    val streak: DailyStreak?,
) {
    companion object {
        /**
         * Decodes the RPC body. Like iOS, `day` and the three times are required (a `null` body,
         * or one without them, throws [SerializationException]); everything else is lenient,
         * and one malformed take never hides the whole card.
         */
        fun decode(body: String): DailySoundPayload {
            val row = RestJson.parseToJsonElement(body) as? JsonObject ?: throw SerializationException("No daily sound payload")
            fun time(key: String): Instant =
                row.string(key)?.let(Video::parseTimestamp) ?: throw SerializationException("Bad date for $key")
            return DailySoundPayload(
                day = row.string("day") ?: throw SerializationException("Missing day"),
                startsAt = time("starts_at"),
                endsAt = time("ends_at"),
                serverNow = time("server_now"),
                sound = row.obj("sound")?.let(DailySound::from),
                takeCount = row.int("take_count") ?: 0,
                takes = row.array("takes")?.mapNotNull(::videoOrNull) ?: emptyList(),
                streak = row.obj("streak")?.let(DailyStreak::from),
            )
        }
    }
}

/** iOS `DailySound`. */
data class DailySound(
    /** Null when this app version can't play the sound. */
    val setup: SoundSetup?,
    val title: String?,
    val note: String?,
    /** "scheduled" by the owner or picked "auto"matically. */
    val source: String = "auto",
    /** The featured post. Null when it's gone, hidden, or its creator is blocked either way. */
    val video: Video?,
) {
    val displayTitle: String
        get() {
            // iOS trims `.whitespaces` (spaces and tabs, not line breaks).
            if (title != null && title.any { !(Character.getType(it) == Character.SPACE_SEPARATOR.toInt() || it == '\t') }) return title
            return setup?.instrumentName ?: "Today's sound"
        }

    companion object {
        fun from(row: JsonObject): DailySound = DailySound(
            setup = SoundSetup.decodeValidOrNull(row.obj("setup")),
            title = row.string("title"),
            note = row.string("note"),
            source = row.string("source") ?: "auto",
            video = row.obj("video")?.let(::videoOrNull),
        )
    }
}

/** iOS `DailyStreak`. */
data class DailyStreak(
    val current: Int,
    val best: Int,
    val postedToday: Boolean,
    val alive: Boolean,
    /** Missed days the week's freeze is holding until the next take ("yyyy-MM-dd"). */
    val freezeCovering: List<String> = emptyList(),
    val freezeAvailable: Boolean = true,
    /** The day this week's freeze covered, once used. */
    val freezeUsedOn: String? = null,
    /** When the streak ends without another take. */
    val endsAt: Instant? = null,
    val badges: List<Int> = emptyList(),
    val nextMilestone: Int? = null,
    val themeGrant: ThemeGrant? = null,
) {
    data class ThemeGrant(val themeId: String, val expiresAt: Instant) {
        val theme: HandTheme? get() = HAND_THEMES.firstOrNull { it.id == themeId }

        /**
         * iOS `StreakThemeLoan.init(themeID:expiresAt:serverNow:uptime:)`: what is left of the
         * grant at [serverNow], timed from [fetchedAtElapsedMs] on the monotonic clock.
         */
        fun loan(serverNow: Instant, fetchedAtElapsedMs: Long): StreakThemeLoan =
            StreakThemeLoan(themeId, fetchedAtElapsedMs + Duration.between(serverNow, expiresAt).toMillis())
    }

    companion object {
        val MILESTONES = listOf(3, 7, 30)

        /** Every field is optional on the wire (a missing `freeze_available` reads as false, as on iOS). */
        fun from(row: JsonObject): DailyStreak = DailyStreak(
            current = row.int("current") ?: 0,
            best = row.int("best") ?: 0,
            postedToday = row.bool("posted_today") ?: false,
            alive = row.bool("alive") ?: false,
            freezeCovering = row.array("freeze_covering")?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content } ?: emptyList(),
            freezeAvailable = row.bool("freeze_available") ?: false,
            freezeUsedOn = row.string("freeze_used_on"),
            endsAt = row.string("ends_at")?.let(Video::parseTimestamp),
            badges = row.array("badges")?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.intOrNull } ?: emptyList(),
            nextMilestone = row.int("next_milestone"),
            themeGrant = row.obj("theme_grant")?.let { grant ->
                val id = grant.string("theme_id") ?: return@let null
                val expires = grant.string("expires_at")?.let(Video::parseTimestamp) ?: return@let null
                ThemeGrant(id, expires)
            },
        )
    }
}

/** iOS `DailyStreakProfile`: a creator's public streak, from `daily_streak_profile`. */
@Serializable
data class DailyStreakProfile(val current: Int = 0, val best: Int = 0, val badges: List<Int> = emptyList())

/**
 * iOS `SoundSetup.isSameDailySound(as:)`: true when a post with this setup is a take on a daily
 * sound with [other] — the same instrument, key, scale and progression. Tempo, mode and mix may
 * differ. Mirrors `daily_internal.sound_signature` on the server.
 */
fun SoundSetup.isSameDailySound(other: SoundSetup): Boolean {
    if (useSoundFont != other.useSoundFont) return false
    if (if (useSoundFont) instrument != other.instrument else waveform != other.waveform) return false
    if (key != other.key || scale != other.scale || progression != other.progression) return false
    return progression != "custom" || customDegrees == other.customDegrees
}

/** iOS `DailySoundFormat`. */
object DailySoundFormat {
    /** "5h 12m", "48m", or "under a minute". */
    fun timeLeft(seconds: Double): String {
        val minutes = (seconds / 60).toInt()
        if (minutes < 1) return "under a minute"
        val hours = minutes / 60
        return if (hours > 0) "${hours}h ${minutes % 60}m" else "${minutes}m"
    }

    /** The weekday of a UTC day such as "2026-11-19" ("Thursday"), or null when it isn't a date. */
    fun weekday(day: String, locale: Locale = Locale.getDefault()): String? =
        runCatching { LocalDate.parse(day) }.getOrNull()?.dayOfWeek?.getDisplayName(TextStyle.FULL, locale)

    /**
     * Foundation `date.formatted(date: .abbreviated, time: .omitted)`: the date with a short
     * month name, in the order [locale] writes it ("Nov 28, 2026" in the US, "28 Nov 2026" in
     * the UK).
     */
    fun abbreviatedDate(instant: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(instant.atZone(zone))
}

/** The copy of iOS `DailySoundCard`, `DailyStreakSummary`, `DailyBadgeRow`, the profile strip and `DailyTakeHint`. */
object DailySoundText {
    const val EYEBROW = "TODAY'S SOUND"
    const val UPDATE_APP = "Update HandStrudel to play today's sound."
    const val START_STREAK = "Post a take on today's sound to start a streak."
    const val SIGN_IN = "Sign in to keep a streak"

    /** [leftSeconds] is `DailySoundStore.timeLeft`. */
    fun countdown(leftSeconds: Double): String =
        if (leftSeconds > 0) "New sound in ${DailySoundFormat.timeLeft(leftSeconds)}" else "New sound ready"

    fun playButton(locked: Boolean): String = if (locked) "Unlock & play today's sound" else "Play today's sound"

    fun takeCount(count: Int, locale: Locale = Locale.getDefault()): String = when (count) {
        0 -> "No takes yet today. Post the first one."
        1 -> "1 take today"
        else -> "${String.format(locale, "%,d", count)} takes today"
    }

    fun streakTitle(current: Int): String = if (current == 1) "1-day streak" else "$current-day streak"

    /** [timeLeftSeconds] null: the time is unknown. */
    fun statusLine(streak: DailyStreak, timeLeftSeconds: Double?): String {
        if (streak.postedToday) return "Today's take counted. Come back tomorrow."
        if (streak.alive && streak.current > 0) {
            val left = timeLeftSeconds?.let { " in the next ${DailySoundFormat.timeLeft(it)}" } ?: " today"
            return "Post a take$left to keep your streak."
        }
        return START_STREAK
    }

    fun freezeLine(streak: DailyStreak, locale: Locale = Locale.getDefault()): String {
        streak.freezeCovering.lastOrNull()?.let { day ->
            return "Your freeze is covering ${DailySoundFormat.weekday(day, locale) ?: day}. Post today to keep your streak."
        }
        streak.freezeUsedOn?.let { day ->
            return "This week's freeze covered ${DailySoundFormat.weekday(day, locale) ?: day}. It's back on Monday."
        }
        return if (streak.freezeAvailable) "1 freeze this week: one missed day won't reset your streak."
        else "This week's freeze is used. It's back on Monday."
    }

    fun milestoneLine(next: Int, current: Int): String {
        val days = next - current
        val reward = if (next == 7) "the 7-day badge and a week of a HandStrudel+ hand theme" else "the $next-day badge"
        return if (days == 1) "1 more day to $reward." else "$days more days to $reward."
    }

    /** "Fire & Ice hand theme unlocked until Nov 28, 2026"; shown after the emoji, spoken after "7-day reward: ". */
    fun themeLoan(theme: HandTheme, expiresAt: Instant, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "${theme.name} hand theme unlocked until ${DailySoundFormat.abbreviatedDate(expiresAt, zone, locale)}"

    fun badgesLabel(badges: List<Int>): String =
        if (badges.isEmpty()) "No streak badges yet" else "Streak badges: " + badges.joinToString(", ") { "$it days" }

    /** The profile strip's title. */
    fun profileStreak(current: Int): String = if (current > 0) "$current-day streak" else "No streak today"

    fun best(best: Int): String = "Best $best"

    fun takeHint(sharesPreset: Boolean): String =
        if (sharesPreset) "Uses today's sound: this take counts toward your streak."
        else "Share the playable preset for this take to count toward your streak."
}

/**
 * What happens to the selected hand theme when it is no longer unlocked (iOS `ContentView`'s
 * `.onReceive($themeLoan)`). iOS drops any selected theme that is not unlocked. Android keeps
 * the selection across launches and learns what is owned after launch, so it has two rules:
 * [lockedFallback] is the iOS rule, for when the store has loaded what the player owns, and
 * [fallback] is the narrow one for a loan that ended before the store could say so.
 * `StreakThemeLoanCoordinator` decides which applies.
 */
object StreakThemeLoanRules {
    /**
     * The theme to fall back to, or null to keep [selected]. [endedLoanThemeId] is the theme of
     * the loan that just ended or changed; [isUnlocked] is `StoreGate.isThemeUnlocked` after the
     * new loan (if any) was handed to the store.
     */
    fun fallback(selected: HandTheme, endedLoanThemeId: String?, isUnlocked: (HandTheme) -> Boolean): String? =
        if (endedLoanThemeId == selected.id && !isUnlocked(selected)) HAND_THEMES[0].id else null

    /**
     * iOS `if !storeManager.isUnlocked(theme: engine.selectedHandTheme) { engine.selectedHandTheme
     * = HAND_THEMES[0] }`: the theme to fall back to, or null to keep [selected]. Only to be asked
     * once the store's "locked" can be believed.
     */
    fun lockedFallback(selected: HandTheme, isUnlocked: (HandTheme) -> Boolean): String? =
        if (!isUnlocked(selected)) HAND_THEMES[0].id else null
}

private fun videoOrNull(element: JsonElement): Video? =
    runCatching { RestJson.decodeFromJsonElement(Video.serializer(), element) }.getOrNull()

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
private fun JsonObject.bool(key: String): Boolean? = (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
