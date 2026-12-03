package com.handstrudel.diagnostics

import android.app.ApplicationExitInfo
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** What a row says about the app and the device (iOS `DiagnosticsUploader.Environment`, minus the backend). */
data class DiagnosticsDevice(
    val appVersion: String,
    val build: String,
    val osVersion: String,
    val deviceModel: String,
)

/** One `ApplicationExitInfo`, reduced to what a row needs, so the mapping is testable off-device. */
data class ExitRecord(val reason: Int, val timestamp: Long, val trace: String? = null)

/** The rows to upload for a list of exits, and the timestamp to remember for the next launch. */
data class ExitScan(val rows: List<JsonObject>, val lastSeen: Long)

/**
 * Builds `public.app_diagnostics` rows for Android (iOS `DiagnosticsUploader.row`). Pure: no
 * framework calls, so every rule here is unit tested.
 *
 * Privacy: a row carries class names and stack frames only. It never carries an exception
 * message (messages can contain user text such as a custom scale name), an account id or a
 * device id.
 */
object DiagnosticReport {
    /**
     * Compact-JSON cap per diagnostic. The database allows 64 KB of jsonb text, which spaces out
     * a little more than compact JSON; this leaves room for that (iOS `maxPayloadBytes`).
     */
    const val MAX_PAYLOAD_BYTES = 48_000

    const val PLATFORM = "android"
    const val KIND_CRASH = "crash"
    const val KIND_HANG = "hang"
    const val SOURCE_UNCAUGHT = "uncaught_exception"
    const val SOURCE_EXIT = "exit_info"
    const val REASON_ANR = "anr"
    const val REASON_NATIVE = "crash_native"

    /** Frames kept before any capping; a StackOverflowError has thousands. */
    const val MAX_FRAMES = 256
    private const val MAX_CAUSES = 8
    private const val APP_PACKAGE = "com.handstrudel."

    // ---- rows ---------------------------------------------------------------------------

    /** The row for an uncaught exception on [threadName], stamped with the running app's [device]. */
    fun crashRow(threadName: String?, throwable: Throwable, device: DiagnosticsDevice): JsonObject {
        val chain = causeChain(throwable)
        // The deepest cause is where the problem happened; the wrappers above it mostly add
        // framework frames ("Unable to start activity").
        val origin = chain.last()
        val frames = origin.stackTrace.take(MAX_FRAMES).map(::frame)
        val payload = buildJsonObject {
            put("source", SOURCE_UNCAUGHT)
            put("exception", buildJsonObject {
                put("type", throwable.javaClass.name)
                put("causes", JsonArray(chain.drop(1).map { JsonPrimitive(it.javaClass.name) }))
            })
            if (!threadName.isNullOrBlank()) put("thread", threadName.trim().take(64))
            put("frames", JsonArray(frames.map(::JsonPrimitive)))
        }
        return row(KIND_CRASH, payload, summary(origin.javaClass.name, frames), device)
    }

    /**
     * The row for a process exit the system recorded, or null for a reason we do not report.
     * `REASON_CRASH` (a JVM crash) is skipped on purpose: the uncaught-exception handler already
     * wrote a row for it, with a better stack.
     */
    fun exitRow(exit: ExitRecord, device: DiagnosticsDevice): JsonObject? = when (exit.reason) {
        ApplicationExitInfo.REASON_ANR -> {
            val section = exit.trace?.let(::mainThreadSection)
            val frames = section?.let(::framesFromTrace).orEmpty().take(MAX_FRAMES)
            val payload = buildJsonObject {
                put("source", SOURCE_EXIT)
                put("reason", REASON_ANR)
                put("thread", "main")
                put("frames", JsonArray(frames.map(::JsonPrimitive)))
                if (section != null) put("anrTrace", section)
            }
            // Only an app frame says more than "ANR": the top of a blocked main thread is
            // usually a framework wait.
            row(KIND_HANG, payload, summary("ANR", frames.filter { it.startsWith(APP_PACKAGE) }), device)
        }
        ApplicationExitInfo.REASON_CRASH_NATIVE -> {
            val payload = buildJsonObject {
                put("source", SOURCE_EXIT)
                put("reason", REASON_NATIVE)
                put("frames", JsonArray(emptyList()))
            }
            row(KIND_CRASH, payload, "native crash", device)
        }
        else -> null
    }

    /**
     * Rows for the exits recorded since [lastSeen] (oldest first), stamped with [device]: the
     * version saved at the previous launch, which is the one that died. The first time this runs
     * ([lastSeen] null) nothing is reported: older exits belong to builds that did not record
     * their version.
     */
    fun exitRows(exits: List<ExitRecord>, lastSeen: Long?, now: Long, device: DiagnosticsDevice): ExitScan {
        val newest = exits.maxOfOrNull { it.timestamp }
        if (lastSeen == null) return ExitScan(emptyList(), maxOf(now, newest ?: now))
        val fresh = exits.filter { it.timestamp > lastSeen }.sortedBy { it.timestamp }
        return ExitScan(rows = fresh.mapNotNull { exitRow(it, device) }, lastSeen = maxOf(lastSeen, newest ?: lastSeen))
    }

    private fun row(kind: String, payload: JsonObject, summary: String, device: DiagnosticsDevice): JsonObject {
        val (capped, truncated) = cap(payload, MAX_PAYLOAD_BYTES)
        // Every row has the same keys: PostgREST rejects a bulk insert whose objects differ.
        return buildJsonObject {
            put("kind", kind)
            put("platform", PLATFORM)
            put("app_version", versionString(device.appVersion) ?: "0")
            put("build", versionString(device.build) ?: "0")
            put("os_version", clip(device.osVersion, 64))
            put("device_model", clip(device.deviceModel, 64))
            put("truncated", truncated)
            put("payload", capped)
            put("summary", clip(summary, 200))
        }
    }

    // ---- capping ------------------------------------------------------------------------

    /**
     * Keeps a payload under [limit] bytes of compact JSON, dropping detail in order of value:
     * first whatever the ANR trace holds beyond the main thread, then deep frames (64, 32, 16),
     * then the frames, then the trace itself (iOS `DiagnosticsUploader.cap`).
     */
    fun cap(payload: JsonObject, limit: Int = MAX_PAYLOAD_BYTES): Pair<JsonObject, Boolean> {
        if (size(payload) <= limit) return payload to false
        var current = payload

        val trace = (current["anrTrace"] as? JsonPrimitive)?.contentOrNull
        if (trace != null) {
            val section = mainThreadSection(trace)
            if (section != null && section.length < trace.length) {
                current = current.with("anrTrace", JsonPrimitive(section))
                if (size(current) <= limit) return current to true
            }
        }

        val frames = current["frames"] as? JsonArray
        if (frames != null) {
            for (depth in FRAME_DEPTHS) {
                if (frames.size <= depth) continue
                current = current.with("frames", JsonArray(frames.take(depth)))
                if (size(current) <= limit) return current to true
            }
            current = current.with("frames", JsonArray(emptyList()))
            if (size(current) <= limit) return current to true
        }

        current = JsonObject(current - "anrTrace")
        if (size(current) <= limit) return current to true
        // Nothing sensible is this large; keep what says what happened.
        return JsonObject(current.filterKeys { it == "source" || it == "reason" }) to true
    }

    private val FRAME_DEPTHS = listOf(64, 32, 16)

    fun size(payload: JsonObject): Int = payload.toString().toByteArray(Charsets.UTF_8).size

    private fun JsonObject.with(key: String, value: JsonElement) = JsonObject(this + (key to value))

    // ---- fields -------------------------------------------------------------------------

    /** `class.method(File.kt:12)`, the form `retrace` reads. */
    fun frame(element: StackTraceElement): String {
        val file = element.fileName
        val location = when {
            element.isNativeMethod -> "Native Method"
            file != null && element.lineNumber >= 0 -> "$file:${element.lineNumber}"
            file != null -> file
            else -> "Unknown Source"
        }
        return "${element.className}.${element.methodName}($location)"
    }

    /** The exception and its causes, outermost first, without loops. */
    private fun causeChain(throwable: Throwable): List<Throwable> {
        val chain = mutableListOf(throwable)
        var next = throwable.cause
        while (next != null && chain.size <= MAX_CAUSES && chain.none { it === next }) {
            chain += next
            next = next.cause
        }
        return chain
    }

    /** `java.lang.IllegalStateException at <top app frame>`; the top frame when no app frame is on the stack. */
    fun summary(what: String, frames: List<String>): String {
        val top = frames.firstOrNull { it.startsWith(APP_PACKAGE) } ?: frames.firstOrNull()
        return if (top == null) what else "$what at $top"
    }

    /**
     * The `"main"` thread's block of an ANR trace (the text `ApplicationExitInfo.getTraceInputStream`
     * gives): from its header line to the next blank line. Null when the trace has none.
     */
    fun mainThreadSection(trace: String): String? {
        val lines = trace.lines()
        val start = lines.indexOfFirst { it.startsWith("\"main\" ") }
        if (start < 0) return null
        val end = (start + 1 until lines.size).firstOrNull { lines[it].isBlank() } ?: lines.size
        return lines.subList(start, end).joinToString("\n")
    }

    /** The JVM frames (`  at class.method(File.kt:12)`) of a trace section, top of stack first. */
    fun framesFromTrace(section: String): List<String> =
        section.lineSequence().map { it.trim() }.filter { it.startsWith("at ") }.map { it.removePrefix("at ") }.toList()

    /** iOS `versionString`: ASCII letters, digits, `.` and `-` only, at most 32; null when nothing is left. */
    fun versionString(value: String?): String? {
        val allowed = value.orEmpty().filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '.' || it == '-' }
        return allowed.take(32).ifEmpty { null }
    }

    /** iOS `clip`: trimmed, at most [max] characters, `unknown` when empty. */
    fun clip(value: String?, max: Int): String = value.orEmpty().trim().ifEmpty { "unknown" }.take(max)

    /** `Android <release> (API <n>)`. */
    fun osVersion(release: String?, sdk: Int): String =
        clip("Android ${release.orEmpty().trim().ifEmpty { "?" }} (API $sdk)", 64)

    /** `<manufacturer> <model>`, without repeating a manufacturer the model already starts with. */
    fun deviceModel(manufacturer: String?, model: String?): String {
        val maker = manufacturer.orEmpty().trim()
        val name = model.orEmpty().trim()
        return clip(if (maker.isEmpty() || name.startsWith(maker, ignoreCase = true)) name else "$maker $name", 64)
    }
}
