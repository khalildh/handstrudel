package com.handstrudel.aisong

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Every fixed string of the AI songs UI (docs/ai-songs.md section 2), word for word the same as
 * iOS, plus the mapping from error codes and job failures to copy (2.15). Pure JVM.
 */
object AISongText {
    const val ALERT_TITLE = "AI song"
    const val FEATURE = "AI songs"
    const val BUTTON = "Make an AI song"
    const val BUTTON_IN_PROGRESS = "AI song in the making…"
    const val PLUS_BADGE = "PLUS"
    const val CREATE_TITLE = "Make an AI song"
    const val CREATE_BUTTON = "Make AI song"
    const val STYLE_SECTION = "Style"
    const val STYLE_OWN = "Your own"
    const val STYLE_PLACEHOLDER = "Describe the sound, like dreamy synth pop with soft drums"
    const val STYLE_HINT = "Describe the sound and mood. No artist or song names."
    const val STYLE_FIELD_LABEL = "Describe the style"
    const val VOCALS_SECTION = "Vocals"
    const val VOCALS_TOGGLE = "Add vocals"
    const val PRIVACY = "Privacy"
    const val CANCEL = "Cancel"
    const val DONE = "Done"
    const val CLOSE = "Close"
    const val NOT_NOW = "Not now"

    const val PREPARING = "Preparing audio…"
    const val UPLOADING = "Uploading…"
    const val STARTING = "Starting…"
    const val PREPARING_INTERRUPTED = "Preparing was interrupted. Try again."
    const val UPLOAD_FAILED = "The upload didn't finish. Check your connection and try again."

    const val ACTIVE_ELSEWHERE = "You already have an AI song in the making. You can start another when it's done."
    const val SEE_IT = "See it"
    const val STATUS_FAILED = "Couldn't check AI songs right now. Check your connection and try again."
    const val CONSENT_SAVE_FAILED = "Couldn't save your choice. Try again."

    const val PLUS_TITLE = "AI songs come with HandStrudel+"
    const val PLUS_OPEN = "See HandStrudel+"
    const val PLUS_NOT_LINKED = "Your HandStrudel+ membership isn't linked to this account yet. Open HandStrudel+ and tap Restore purchases, then try again."

    const val WAITING_TITLE = "Making your AI song"
    const val WAITING_LONG = "This is taking longer than usual. You can close this; it keeps going."
    const val WAITING_PUSH = "You can close this. We'll send a notification when it's done."
    const val WAITING_NO_PUSH = "You can close this. Your AI song will be waiting under AI songs on the Music tab."
    const val WAITING_CANT_CHECK = "Can't check on it right now. It's still being made; we'll keep trying."
    const val INSTRUMENTAL = "Instrumental"
    const val WITH_VOCALS = "With vocals"

    const val RESULT_TITLE = "Your AI song"
    const val FAILED_TITLE = "This AI song didn't work"
    const val INSPIRED_UNKNOWN = "Inspired by one of your takes"
    const val REPORTED_VERSION = "You reported this version. It's hidden while we take a look."
    const val LOADING = "Loading…"
    const val SAVE = "Save"
    const val SHARE = "Share"
    const val SAVED = "Saved."
    const val DOWNLOAD_FAILED = "Couldn't load this version. Try again."
    /** The bytes could not be written where the player chose (2.11 names no copy for it). */
    const val SAVE_FAILED = "Couldn't save this version. Try again."
    // ---- Embed versions (4.5, 15.10): played in Suno's player inside the app ----
    /** The note under an embed version, where Save would be: it has no file on this device. */
    const val PLAYS_FROM_SUNO = "Plays from Suno"
    const val EMBED_LOADING = "Loading the player…"
    const val EMBED_FAILED = "Couldn't load the player. Check your connection and try again."
    const val TRY_AGAIN = "Try again"
    /** An unknown `playback.kind`, or an embed without a usable link. */
    const val VERSION_UNAVAILABLE = "This version can't be played in this version of HandStrudel."

    /** TalkBack name of a version's embed player. */
    fun embedDescription(n: Int): String = "Suno player for version $n"

    /** Share of an embed version: the share text and the song's public page (2.1, 4.5). */
    fun embedShareText(job: AISongJob, copy: AISongCopy, songUrl: String): String = "${shareText(job, copy)} $songUrl"

    const val REPORT = "Report a problem"
    const val DELETE = "Delete AI song"
    const val DELETE_TITLE = "Delete this AI song?"
    const val DELETE_MESSAGE = "Its versions are removed from HandStrudel. Copies you saved or shared stay where you put them. Deleting doesn't give back the AI song it used."
    const val REMOVE = "Remove"
    const val REMOVE_TITLE = "Remove this from your AI songs?"
    const val MORE = "More"

    const val LIBRARY_EMPTY = "No AI songs yet."
    const val LIBRARY_EMPTY_HINT = "Open a take in Private drafts and tap Make an AI song."
    const val LIBRARY_LOAD_FAILED = "Couldn't load your AI songs. Pull to try again."
    const val LINK_LOAD_FAILED = "Couldn't load your AI songs. Check your connection and try again."
    const val ROW_MAKING = "In the making…"
    const val ROW_FAILED = "Didn't work"

    const val PRIVACY_TITLE = "AI songs and privacy"
    const val WITHDRAW = "Withdraw permission"
    const val WITHDRAW_TITLE = "Withdraw permission?"
    const val WITHDRAW_MESSAGE = "You'll be asked again before your next AI song. An AI song that hasn't been sent yet is stopped. AI songs you already made stay in your library until you delete them. Audio already sent to Suno can't be recalled."

    const val REPORT_SEND = "Send report"
    const val REPORT_THANKS = "Thanks. We'll take a look."
    const val REPORT_NOTE_LIMIT = 300

    /** Report reasons of 2.14, in order. */
    val REPORT_REASONS: List<Pair<String, String>> = listOf(
        "offensive" to "It's offensive or inappropriate",
        "copies_existing" to "It sounds like an existing song",
        "voice" to "It uses someone's voice",
        "other" to "Something else",
    )

    const val GENERIC = "Something went wrong. Try again."
    const val ALLOWANCE_USED_UNKNOWN = "You've made your AI songs for this month."
    const val EXPORT_FAILED = "This take's audio couldn't be prepared. Try another take."

    // ---- Eligibility (2.4) ----
    const val NO_AUDIO = "This take has no sound, so there's nothing to turn into an AI song."
    const val UNKNOWN_MIC = "This take was recorded before HandStrudel kept track of the microphone, so it can't be turned into an AI song. Record a new take."
    const val LEARN = "Takes recorded in Learn mode follow an existing tune, so they can't be turned into AI songs."
    const val PLAY_ALONG = "Play-along takes include another creator's sound, so they can't be turned into AI songs."
    const val MICROPHONE = "This take was recorded with the microphone on. To keep voices private, only takes recorded with “Include microphone” off can be turned into AI songs."

    fun tooShort(minSeconds: Double): String =
        "AI songs need at least ${wholeSeconds(minSeconds)} seconds of music. Record a longer take or widen the trim."

    fun tooLong(maxSeconds: Double): String = "AI songs can use up to ${wholeSeconds(maxSeconds)} seconds. Trim this take first."

    /** 2.5 step 2; with no `daily_resets_at`, [DAILY_FULL_NO_TIME]. */
    fun dailyFull(resetsAt: Instant?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        if (resetsAt == null) {
            DAILY_FULL_NO_TIME
        } else {
            "Today's AI songs are all taken. New ones open at ${shortTime(resetsAt, zone, locale)}."
        }

    const val DAILY_FULL_NO_TIME = "Today's AI songs are all taken. Try again tomorrow."

    // ---- Allowance (2.8) ----

    fun allowanceLine(allowance: AISongAllowance, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        val date = mediumDate(allowance.resetsAt, zone, locale)
        return when {
            allowance.remaining > 0 -> "${allowance.remaining} of ${allowance.limit} AI songs left this month"
            allowance.used >= allowance.limit -> "You've made your ${allowance.limit} AI songs for this month. You can make more from $date."
            else -> "You've used this month's tries. You can try again from $date."
        }
    }

    // ---- Errors (2.15) ----

    /** Copy for an error code; null where 2.15 says "(none)" and the caller acts instead. */
    fun messageFor(
        code: String?,
        serverError: String? = null,
        status: AISongStatus? = null,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String? = when (code) {
        "SIGNED_OUT", "PROFILE_REQUIRED", "CONSENT_REQUIRED", "UPLOAD_MISSING" -> null
        "PLUS_REQUIRED" -> PLUS_NOT_LINKED
        "PLUS_CHECK_FAILED" -> "Couldn't check your HandStrudel+ membership. Try again in a moment."
        "AI_SONG_UNAVAILABLE" -> "AI songs aren't available right now."
        "UPDATE_REQUIRED" -> "Update HandStrudel to make AI songs."
        "ANOTHER_IN_PROGRESS" -> ACTIVE_ELSEWHERE
        "STILL_IN_PROGRESS" -> "This AI song is still being made. You can delete it when it's done."
        // 2.15: with no allowance known, fixed text; the server's `error` is not shown for this code.
        "ALLOWANCE_USED" -> status?.allowance?.let { allowanceLine(it, zone, locale) } ?: ALLOWANCE_USED_UNKNOWN
        "DAILY_CAP" -> dailyFull(status?.dailyResetsAt, zone, locale)
        "RATE_LIMITED" -> "Too many tries. Try again in about an hour."
        "STYLE_INVALID" -> "Use 3 to 120 letters, numbers and simple punctuation to describe the style."
        "STYLE_BLOCKED" -> "That description can't be used. Describe the sound and mood, without names, links or offensive words."
        "VOCALS_UNAVAILABLE" -> "Vocals aren't available right now. Make an instrumental instead."
        "SOURCE_TOO_SHORT" -> tooShort(status?.source?.minSeconds ?: DEFAULT_MIN_SECONDS)
        "SOURCE_TOO_LONG" -> tooLong(status?.source?.maxSeconds ?: DEFAULT_MAX_SECONDS)
        "SOURCE_TOO_LARGE", "SOURCE_FORMAT" -> EXPORT_FAILED
        "NOT_FOUND" -> "This AI song is no longer available."
        "TRY_AGAIN", "INTERNAL", "BAD_REQUEST", null -> GENERIC
        else -> serverError?.takeIf { it.isNotBlank() } ?: GENERIC
    }

    /** Codes after which `status` is refreshed (2.15 "Extra behaviour"). */
    val REFRESH_CODES = setOf(
        "CONSENT_REQUIRED", "AI_SONG_UNAVAILABLE", "UPDATE_REQUIRED", "ANOTHER_IN_PROGRESS", "ALLOWANCE_USED",
        "DAILY_CAP", "VOCALS_UNAVAILABLE", "SOURCE_TOO_LARGE", "SOURCE_FORMAT",
    )

    /** The failed job's text (2.15, "Job failures"). */
    fun failureText(failure: String?, fake: Boolean): String = when (failure) {
        "rejected" -> "${if (fake) "The test provider" else "Suno"} couldn't use this take or style. Try a different style or another take."
        "provider_error" -> "Something went wrong while this AI song was being made."
        "timeout" -> "This AI song took too long and was stopped."
        "source_invalid" -> "This take's audio couldn't be read. It didn't use one of your AI songs. Try another take."
        "daily_cap" -> "Today's AI songs were all taken before this one could start. It didn't use one of your AI songs."
        "unavailable" -> "AI songs were paused before this one could start. It didn't use one of your AI songs."
        "canceled", "upload_expired" -> "This AI song was stopped before it started. It didn't use one of your AI songs."
        else -> "This AI song didn't finish."
    }

    // ---- Labels, share text and file names (2.1) ----

    fun label(job: AISongJob?, copy: AISongCopy): String = if (job?.isFake == true) AISongCopy.FAKE_LABEL else copy.label

    fun shareText(job: AISongJob, copy: AISongCopy): String = if (job.isFake) AISongCopy.FAKE_SHARE_TEXT else copy.shareText

    fun fileSuffix(job: AISongJob, copy: AISongCopy): String = if (job.isFake) AISongCopy.FAKE_FILE_SUFFIX else copy.fileSuffix

    /** The style part of a job: the preset's label, or the player's own text. */
    fun styleName(job: AISongJob): String = if (job.style.preset == null) job.style.text?.takeIf { it.isNotBlank() } ?: job.style.label else job.style.label

    fun vocalsName(job: AISongJob): String = if (job.instrumental) INSTRUMENTAL else WITH_VOCALS

    /** `HandStrudel AI song - <style label> - v<n> (<file suffix>).<ext>`, unsafe characters as `-`. */
    fun fileName(job: AISongJob, version: AISongVersion, copy: AISongCopy): String {
        val base = "HandStrudel AI song - ${job.style.label} - v${version.n} (${fileSuffix(job, copy)})"
        val safe = buildString {
            base.codePoints().forEach { cp ->
                val ok = Character.isLetterOrDigit(cp) || cp == ' '.code || cp == '-'.code || cp == '('.code || cp == ')'.code
                if (ok) appendCodePoint(cp) else append('-')
            }
        }
        // Already cleaned when the version decoded; applied again for versions built in code.
        val ext = AISongVersion.fileExtension(version.ext, version.contentType)
        return "$safe.$ext"
    }

    fun inspiredBy(draftTitle: String?): String = if (draftTitle != null) "Inspired by your take “$draftTitle”" else INSPIRED_UNKNOWN

    fun versionTitle(n: Int): String = "Version $n"

    fun libraryRowTitle(job: AISongJob, draftTitle: String?): String =
        styleName(job) + (draftTitle?.let { " · $it" } ?: "")

    fun libraryRowSubtitle(job: AISongJob, copy: AISongCopy): String = when (job.status) {
        AISongJobStatus.QUEUED, AISongJobStatus.GENERATING, AISongJobStatus.AWAITING_UPLOAD -> ROW_MAKING
        AISongJobStatus.READY -> {
            val count = job.versions.size
            "${label(job, copy)} · $count ${if (count == 1) "version" else "versions"}"
        }
        AISongJobStatus.FAILED -> ROW_FAILED
    }

    /** `m:ss`. */
    fun duration(seconds: Double?): String? {
        if (seconds == null || seconds.isNaN() || seconds < 0) return null
        val total = seconds.roundToLong()
        return "${total / 60}:${(total % 60).toString().padStart(2, '0')}"
    }

    /** TalkBack value of the play button: "0:42 of 2:11". */
    fun progressValue(position: Double, length: Double?): String? {
        val now = duration(position) ?: return null
        val all = duration(length) ?: return null
        return "$now of $all"
    }

    fun counter(count: Int, max: Int): String = "$count/$max"
    fun counterDescription(count: Int, max: Int): String = "$count of $max characters"

    fun agreedOn(at: Instant?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String =
        "You agreed on ${mediumDate(at, zone, locale)}."

    // ---- Formatting ----

    private const val DEFAULT_MIN_SECONDS = 6.0
    private const val DEFAULT_MAX_SECONDS = 60.0

    /** The server's numbers shown as whole seconds (2.4). */
    fun wholeSeconds(seconds: Double): String = seconds.roundToLong().toString()

    fun shortTime(at: Instant, zone: ZoneId, locale: Locale): String {
        return DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(at.atZone(zone))
    }

    fun mediumDate(at: Instant?, zone: ZoneId, locale: Locale): String {
        if (at == null) return "next month"
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(at.atZone(zone))
    }

    fun shortDate(at: Instant?, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String {
        if (at == null) return ""
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale).format(at.atZone(zone))
    }
}
