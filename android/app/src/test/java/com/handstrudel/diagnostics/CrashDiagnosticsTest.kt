package com.handstrudel.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Android's `app_diagnostics` rows and their upload rules (iOS `DiagnosticsFunnelTests`). */
class CrashDiagnosticsTest {
    @get:Rule val folder = TemporaryFolder()

    private val device = DiagnosticsDevice(appVersion = "1.0.2", build = "3", osVersion = "Android 14 (API 34)", deviceModel = "Google Pixel 8")
    private val backend = DiagnosticsUploader.Backend("https://example.supabase.co/", "anon-key")

    // The values of ApplicationExitInfo.REASON_* (API 30).
    private val reasonCrash = 4
    private val reasonCrashNative = 5
    private val reasonAnr = 6
    private val reasonUserRequested = 10

    private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content
    private fun JsonObject.payload() = getValue("payload").jsonObject
    private fun JsonObject.frames() = payload().getValue("frames").jsonArray.map { it.jsonPrimitive.content }

    private fun frames(count: Int, width: Int = 20) = List(count) { "com.handstrudel.Deep.call$it(${"F".repeat(width)}.kt:$it)" }

    private fun failure(): Throwable =
        try {
            try {
                try {
                    error("SECRET custom scale name: Grandma's raga")
                } catch (e: IllegalStateException) {
                    throw IOException("SECRET could not save /data/user/0/SECRET.json", e)
                }
            } catch (e: IOException) {
                throw RuntimeException("SECRET wrapper", e)
            }
        } catch (e: RuntimeException) {
            e
        }

    // ---- rows ---------------------------------------------------------------------------

    @Test fun anUncaughtExceptionBecomesACrashRow() {
        val row = DiagnosticReport.crashRow("main", failure(), device)
        assertEquals("crash", row.string("kind"))
        assertEquals("android", row.string("platform"))
        assertEquals("1.0.2", row.string("app_version"))
        assertEquals("3", row.string("build"))
        assertEquals("Android 14 (API 34)", row.string("os_version"))
        assertEquals("Google Pixel 8", row.string("device_model"))
        assertFalse(row.getValue("truncated").jsonPrimitive.boolean)

        val payload = row.payload()
        assertEquals("uncaught_exception", payload.string("source"))
        assertEquals("main", payload.string("thread"))
        val exception = payload.getValue("exception").jsonObject
        assertEquals("java.lang.RuntimeException", exception.string("type"))
        assertEquals(
            listOf("java.io.IOException", "java.lang.IllegalStateException"),
            exception.getValue("causes").jsonArray.map { it.jsonPrimitive.content },
        )
        // The frames are the root cause's: where the problem happened.
        val top = row.frames().first()
        assertTrue(top, top.startsWith("com.handstrudel.diagnostics.CrashDiagnosticsTest.failure(CrashDiagnosticsTest.kt:"))
        assertTrue(row.string("summary"), row.string("summary").startsWith("java.lang.IllegalStateException at com.handstrudel.diagnostics.CrashDiagnosticsTest.failure("))
    }

    @Test fun noExceptionMessageIsEverSent() {
        // Messages can hold user text (a custom scale name, a file path): class names and frames only.
        val row = DiagnosticReport.crashRow("worker-1", failure(), device)
        assertFalse(row.toString().contains("SECRET"))
        assertFalse(row.toString().contains("Grandma"))
    }

    @Test fun everyRowHasTheSameKeys() {
        // PostgREST rejects a bulk insert whose objects have different keys.
        val expected = setOf("kind", "platform", "app_version", "build", "os_version", "device_model", "truncated", "payload", "summary")
        val rows = listOf(
            DiagnosticReport.crashRow("main", failure(), device),
            DiagnosticReport.crashRow(null, OutOfMemoryError(), device),
            DiagnosticReport.exitRow(ExitRecord(reasonAnr, 1, ANR_TRACE), device)!!,
            DiagnosticReport.exitRow(ExitRecord(reasonAnr, 1, null), device)!!,
            DiagnosticReport.exitRow(ExitRecord(reasonCrashNative, 1), device)!!,
        )
        for (row in rows) assertEquals(expected, row.keys)
    }

    @Test fun versionsAreFilteredToWhatTheTableAccepts() {
        assertEquals("1.0.2-beta.1", DiagnosticReport.versionString("1.0.2-beta.1"))
        assertEquals("1.0.2debug", DiagnosticReport.versionString("1.0.2 (debug)"))
        assertEquals("102", DiagnosticReport.versionString("1/0/2_é"))
        assertEquals(32, DiagnosticReport.versionString("9".repeat(40))!!.length)
        assertNull(DiagnosticReport.versionString("  "))
        assertNull(DiagnosticReport.versionString(null))
        val odd = device.copy(appVersion = "1.0.2 (debug)", build = "", osVersion = " ", deviceModel = "M".repeat(80))
        val row = DiagnosticReport.crashRow("main", failure(), odd)
        assertEquals("1.0.2debug", row.string("app_version"))
        assertEquals("0", row.string("build"))
        assertEquals("unknown", row.string("os_version"))
        assertEquals(64, row.string("device_model").length)
        for (key in listOf("app_version", "build")) assertTrue(Regex("^[0-9A-Za-z.\\-]{1,32}$").matches(row.string(key)))
    }

    @Test fun deviceFields() {
        assertEquals("Android 14 (API 34)", DiagnosticReport.osVersion("14", 34))
        assertEquals("Android ? (API 29)", DiagnosticReport.osVersion(null, 29))
        assertEquals("Google Pixel 8", DiagnosticReport.deviceModel("Google", "Pixel 8"))
        assertEquals("samsung SM-S911B", DiagnosticReport.deviceModel("samsung", "SM-S911B"))
        assertEquals("OnePlus 12", DiagnosticReport.deviceModel("OnePlus", "OnePlus 12"))
        assertEquals("unknown", DiagnosticReport.deviceModel(null, null))
    }

    @Test fun summaryNamesTheTopAppFrame() {
        val stack = listOf("kotlin.collections.ArraysKt.first(Arrays.kt:1)", "com.handstrudel.audio.Engine.start(Engine.kt:42)", "android.os.Looper.loop(Looper.java:1)")
        assertEquals("java.lang.IllegalStateException at com.handstrudel.audio.Engine.start(Engine.kt:42)", DiagnosticReport.summary("java.lang.IllegalStateException", stack))
        assertEquals("java.lang.Error at android.os.Looper.loop(Looper.java:1)", DiagnosticReport.summary("java.lang.Error", stack.takeLast(1)))
        assertEquals("java.lang.Error", DiagnosticReport.summary("java.lang.Error", emptyList()))
        val long = DiagnosticReport.crashRow("main", RuntimeException().apply { stackTrace = arrayOf(StackTraceElement("com.handstrudel." + "x".repeat(300), "m", "F.kt", 1)) }, device)
        assertEquals(200, long.string("summary").length)
    }

    @Test fun framesAreWrittenTheWayRetraceReadsThem() {
        assertEquals("a.b.C.run(SourceFile:12)", DiagnosticReport.frame(StackTraceElement("a.b.C", "run", "SourceFile", 12)))
        assertEquals("a.b.C.run(Native Method)", DiagnosticReport.frame(StackTraceElement("a.b.C", "run", "C.java", -2)))
        assertEquals("a.b.C.run(C.java)", DiagnosticReport.frame(StackTraceElement("a.b.C", "run", "C.java", -1)))
        assertEquals("a.b.C.run(Unknown Source)", DiagnosticReport.frame(StackTraceElement("a.b.C", "run", null, -1)))
    }

    @Test fun aVeryDeepStackKeepsItsTop() {
        val deep = StackOverflowError().apply { stackTrace = Array(5_000) { StackTraceElement("com.handstrudel.Loop", "again", "Loop.kt", it) } }
        val row = DiagnosticReport.crashRow("main", deep, device)
        assertEquals(DiagnosticReport.MAX_FRAMES, row.frames().size)
        assertEquals("com.handstrudel.Loop.again(Loop.kt:0)", row.frames().first())
    }

    @Test fun aCauseLoopDoesNotHang() {
        val a = RuntimeException("a")
        val b = IllegalStateException("b", a)
        a.initCause(b)
        val row = DiagnosticReport.crashRow("main", a, device)
        assertEquals(listOf("java.lang.IllegalStateException"), row.payload().getValue("exception").jsonObject.getValue("causes").jsonArray.map { it.jsonPrimitive.content })
    }

    // ---- capping ------------------------------------------------------------------------

    private fun payload(frames: List<String>, trace: String? = null) = buildJsonObject {
        put("source", "exit_info")
        put("reason", "anr")
        put("frames", JsonArray(frames.map(::JsonPrimitive)))
        if (trace != null) put("anrTrace", trace)
    }

    @Test fun aSmallPayloadIsLeftAlone() {
        val small = payload(frames(10), ANR_TRACE)
        val (capped, truncated) = DiagnosticReport.cap(small)
        assertEquals(small, capped)
        assertFalse(truncated)
    }

    @Test fun firstTheTraceLosesEverythingBeyondTheMainThread() {
        val whole = ANR_TRACE + "\n" + "\"worker\" prio=5 tid=9 Waiting\n  at java.lang.Object.wait(Native method)\n\n".repeat(900)
        val big = payload(frames(10), whole)
        assertTrue(DiagnosticReport.size(big) > DiagnosticReport.MAX_PAYLOAD_BYTES)
        val (capped, truncated) = DiagnosticReport.cap(big)
        assertTrue(truncated)
        assertEquals(DiagnosticReport.mainThreadSection(ANR_TRACE), capped.string("anrTrace"))
        assertEquals("the frames are untouched", 10, capped.getValue("frames").jsonArray.size)
        assertTrue(DiagnosticReport.size(capped) <= DiagnosticReport.MAX_PAYLOAD_BYTES)
    }

    @Test fun thenDeepFramesGoAt64Then32Then16() {
        for ((width, expected) in listOf(500 to 64, 1_200 to 32, 2_500 to 16)) {
            val (capped, truncated) = DiagnosticReport.cap(payload(frames(200, width)))
            assertTrue(truncated)
            assertEquals("frames of $width", expected, capped.getValue("frames").jsonArray.size)
            assertEquals("the top of the stack is what is kept", frames(200, width).first(), capped.getValue("frames").jsonArray.first().jsonPrimitive.content)
            assertTrue(DiagnosticReport.size(capped) <= DiagnosticReport.MAX_PAYLOAD_BYTES)
        }
    }

    @Test fun thenTheFramesGoAndThenTheTrace() {
        val mainOnly = DiagnosticReport.mainThreadSection(ANR_TRACE)!!
        val (noFrames, truncated) = DiagnosticReport.cap(payload(frames(200, 4_000), mainOnly))
        assertTrue(truncated)
        assertEquals(0, noFrames.getValue("frames").jsonArray.size)
        assertEquals("the trace is worth more than nothing", mainOnly, noFrames.string("anrTrace"))

        val hugeTrace = "\"main\" prio=5 tid=1 Blocked\n" + "  at com.handstrudel.Stuck.wait(Stuck.kt:1)\n".repeat(3_000)
        val (bare, alsoTruncated) = DiagnosticReport.cap(payload(frames(200, 4_000), hugeTrace))
        assertTrue(alsoTruncated)
        assertFalse("anrTrace" in bare)
        assertEquals("anr", bare.string("reason"))
        assertTrue(DiagnosticReport.size(bare) <= DiagnosticReport.MAX_PAYLOAD_BYTES)
    }

    @Test fun aCappedRowSaysSo() {
        val wide = RuntimeException().apply { stackTrace = Array(200) { StackTraceElement("com.handstrudel." + "W".repeat(600), "m", "F.kt", it) } }
        val row = DiagnosticReport.crashRow("main", wide, device)
        assertTrue(row.getValue("truncated").jsonPrimitive.boolean)
        assertEquals(64, row.frames().size)
        assertTrue(DiagnosticReport.size(row.payload()) <= DiagnosticReport.MAX_PAYLOAD_BYTES)
    }

    // ---- exit reasons -------------------------------------------------------------------

    @Test fun anAnrBecomesAHangWithTheMainThreadsStack() {
        val row = DiagnosticReport.exitRow(ExitRecord(reasonAnr, 1_000, ANR_TRACE), device)!!
        assertEquals("hang", row.string("kind"))
        assertEquals("android", row.string("platform"))
        val payload = row.payload()
        assertEquals("exit_info", payload.string("source"))
        assertEquals("anr", payload.string("reason"))
        assertEquals("main", payload.string("thread"))
        assertEquals(
            listOf(
                "java.lang.Thread.sleep(Native method)",
                "java.lang.Thread.sleep(Thread.java:450)",
                "com.handstrudel.diagnostics.DiagnosticsDebugReceiver.blockMainThread(DiagnosticsDebugReceiver.kt:52)",
                "android.os.Handler.handleCallback(Handler.java:958)",
                "android.os.Looper.loop(Looper.java:294)",
            ),
            row.frames(),
        )
        val trace = payload.string("anrTrace")
        assertTrue(trace.startsWith("\"main\" prio=5 tid=1 Sleeping"))
        assertFalse("other threads are left out", trace.contains("Signal Catcher"))
        assertFalse("and so is the header with the build fingerprint", trace.contains("fingerprint"))
        assertEquals("ANR at com.handstrudel.diagnostics.DiagnosticsDebugReceiver.blockMainThread(DiagnosticsDebugReceiver.kt:52)", row.string("summary"))
    }

    @Test fun anAnrWithoutATraceIsStillReported() {
        val row = DiagnosticReport.exitRow(ExitRecord(reasonAnr, 1_000, null), device)!!
        assertEquals("hang", row.string("kind"))
        assertEquals("ANR", row.string("summary"))
        assertTrue(row.frames().isEmpty())
        assertFalse("anrTrace" in row.payload())
        val unreadable = DiagnosticReport.exitRow(ExitRecord(reasonAnr, 1_000, "not a trace"), device)!!
        assertEquals("ANR", unreadable.string("summary"))
        assertFalse("anrTrace" in unreadable.payload())
    }

    @Test fun aNativeCrashBecomesACrash() {
        val row = DiagnosticReport.exitRow(ExitRecord(reasonCrashNative, 1_000), device)!!
        assertEquals("crash", row.string("kind"))
        assertEquals("native crash", row.string("summary"))
        assertEquals("crash_native", row.payload().string("reason"))
    }

    @Test fun otherExitsAreNotReported() {
        // A JVM crash was already recorded by the uncaught-exception handler.
        assertNull(DiagnosticReport.exitRow(ExitRecord(reasonCrash, 1_000), device))
        assertNull(DiagnosticReport.exitRow(ExitRecord(reasonUserRequested, 1_000), device))
        for (reason in 0..20) if (reason != reasonAnr && reason != reasonCrashNative) assertNull(DiagnosticReport.exitRow(ExitRecord(reason, 1), device))
    }

    @Test fun onlyExitsSinceTheLastLaunchAreReportedOldestFirst() {
        val exits = listOf(
            ExitRecord(reasonUserRequested, 5_000),
            ExitRecord(reasonCrashNative, 4_000),
            ExitRecord(reasonCrash, 3_500),
            ExitRecord(reasonAnr, 3_000, ANR_TRACE),
            ExitRecord(reasonAnr, 2_000, ANR_TRACE), // seen at an earlier launch
            ExitRecord(reasonCrashNative, 1_000),
        )
        val scan = DiagnosticReport.exitRows(exits, lastSeen = 2_000, now = 9_000, device = device)
        assertEquals(listOf("hang", "crash"), scan.rows.map { it.string("kind") })
        assertEquals("the newest exit of any kind", 5_000, scan.lastSeen)
        // The same list at the next launch: nothing new.
        val again = DiagnosticReport.exitRows(exits, lastSeen = scan.lastSeen, now = 10_000, device = device)
        assertTrue(again.rows.isEmpty())
        assertEquals(5_000, again.lastSeen)
    }

    @Test fun theFirstLaunchReportsNothingOlder() {
        val exits = listOf(ExitRecord(reasonAnr, 3_000, ANR_TRACE), ExitRecord(reasonCrashNative, 1_000))
        val scan = DiagnosticReport.exitRows(exits, lastSeen = null, now = 9_000, device = device)
        assertTrue(scan.rows.isEmpty())
        assertEquals(9_000, scan.lastSeen)
        assertEquals(9_000, DiagnosticReport.exitRows(emptyList(), lastSeen = null, now = 9_000, device = device).lastSeen)
        assertEquals(7_000, DiagnosticReport.exitRows(emptyList(), lastSeen = 7_000, now = 9_000, device = device).lastSeen)
    }

    @Test fun exitRowsCarryTheVersionThatDied() {
        val previous = device.copy(appVersion = "1.0.1", build = "2")
        val scan = DiagnosticReport.exitRows(listOf(ExitRecord(reasonCrashNative, 3_000)), lastSeen = 1, now = 9_000, device = previous)
        assertEquals("1.0.1", scan.rows.single().string("app_version"))
        assertEquals("2", scan.rows.single().string("build"))
    }

    // ---- the pending file ---------------------------------------------------------------

    private fun store(name: String = DiagnosticsStore.FILE_NAME): Pair<DiagnosticsStore, File> {
        val file = File(folder.root, "no-backup/$name")
        return DiagnosticsStore { file } to file
    }

    private fun row(n: Int) = buildJsonObject {
        put("kind", "crash")
        put("summary", "row $n")
    }

    @Test fun pendingRowsSurviveARestart() {
        val (store, file) = store()
        assertTrue(store.load().isEmpty())
        store.append(row(1))
        store.append(row(2))
        assertTrue(file.isFile)
        assertEquals(listOf(row(1), row(2)), DiagnosticsStore { file }.load())
        assertEquals(listOf(row(1), row(2)), Json.parseToJsonElement(file.readText()).jsonArray.toList())
    }

    @Test fun atMostFiftyRowsWaitAndTheNewestAreKept() {
        val (store, _) = store()
        repeat(60) { store.append(row(it)) }
        assertEquals(DiagnosticsStore.MAX_PENDING_ROWS, store.count())
        assertEquals(50, store.count())
        assertEquals(row(10), store.load().first())
        assertEquals(row(59), store.load().last())
    }

    @Test fun clearingRemovesTheFile() {
        val (store, file) = store()
        store.append(row(1))
        store.clear()
        assertFalse(file.exists())
        assertTrue(store.load().isEmpty())
        store.clear() // nothing there: still fine
    }

    @Test fun anUnreadableFileIsTreatedAsEmpty() {
        val (store, file) = store()
        file.parentFile!!.mkdirs()
        file.writeText("""[{"kind":"crash"},""")
        assertTrue(store.load().isEmpty())
        file.writeText("""{"not":"an array"}""")
        assertTrue(store.load().isEmpty())
        store.append(row(1))
        assertEquals(listOf(row(1)), store.load())
        assertTrue(DiagnosticsStore { null }.load().isEmpty())
        DiagnosticsStore { null }.append(row(1)) // no directory: nothing happens
    }

    // ---- uploading ----------------------------------------------------------------------

    private class Network(var status: Int? = 201) {
        val requests = mutableListOf<DiagnosticsRequest>()
        var duringCall: () -> Unit = {}
        fun send(request: DiagnosticsRequest): Int {
            requests += request
            duringCall()
            return status ?: throw IOException("offline")
        }
    }

    private fun uploader(store: DiagnosticsStore, network: Network, optedIn: Boolean = true, configured: Boolean = true) =
        DiagnosticsUploader({ if (configured) backend else null }, { optedIn }, store, network::send)

    @Test fun theRequestIsAnAnonymousMinimalInsert() {
        val (store, _) = store()
        val network = Network()
        store.append(row(1))
        uploader(store, network).receive(listOf(row(2)))
        val request = network.requests.single()
        assertEquals("https://example.supabase.co/rest/v1/app_diagnostics", request.url)
        assertEquals(mapOf("Content-Type" to "application/json", "apikey" to "anon-key", "Prefer" to "return=minimal"), request.headers)
        assertFalse("no account travels with a report", request.headers.keys.any { it.equals("Authorization", ignoreCase = true) })
        assertEquals("pending rows first, then the new one", listOf(row(1), row(2)), Json.parseToJsonElement(request.body).jsonArray.toList())
    }

    @Test fun acceptedRowsAreForgotten() {
        for (status in listOf(200, 201, 204)) {
            val (store, _) = store("ok-$status.json")
            store.append(row(1))
            uploader(store, Network(status)).flushPending()
            assertEquals("HTTP $status", 0, store.count())
        }
    }

    @Test fun rowsRejectedForGoodAreForgottenToo() {
        // A retry would fail the same way (for example before the migration is applied).
        for (status in listOf(400, 401, 403, 404, 409, 422)) {
            val (store, _) = store("no-$status.json")
            store.append(row(1))
            uploader(store, Network(status)).receive(listOf(row(2)))
            assertEquals("HTTP $status", 0, store.count())
        }
    }

    @Test fun aServerErrorKeepsTheRowsForTheNextLaunch() {
        for (status in listOf(500, 502, 503)) {
            val (store, _) = store("err-$status.json")
            store.append(row(1))
            uploader(store, Network(status)).receive(listOf(row(2)))
            assertEquals("HTTP $status", listOf(row(1), row(2)), store.load())
        }
    }

    @Test fun noNetworkKeepsTheRowsForTheNextLaunch() {
        val (store, _) = store()
        val network = Network(status = null)
        val uploader = uploader(store, network)
        uploader.receive(listOf(row(1)))
        assertEquals(listOf(row(1)), store.load())
        uploader.flushPending()
        assertEquals(listOf(row(1)), store.load())
        network.status = 201
        uploader.flushPending()
        assertEquals(0, uploader.pendingCount())
        assertEquals(3, network.requests.size)
    }

    @Test fun atMostFiftyRowsAreSentAndKept() {
        val (store, _) = store()
        val network = Network(status = 503)
        repeat(45) { store.append(row(it)) }
        uploader(store, network).receive(List(20) { row(100 + it) })
        val sent = Json.parseToJsonElement(network.requests.single().body).jsonArray
        assertEquals(50, sent.size)
        assertEquals("the newest", row(119), sent.last())
        assertEquals(50, store.count())
        assertEquals(row(119), store.load().last())
    }

    @Test fun optedOutNothingIsSentAndPendingRowsAreDeleted() {
        val (store, file) = store()
        val network = Network()
        store.append(row(1))
        val uploader = uploader(store, network, optedIn = false)
        uploader.receive(listOf(row(2)))
        assertTrue(network.requests.isEmpty())
        assertFalse(file.exists())
        store.append(row(3))
        uploader.flushPending()
        assertTrue(network.requests.isEmpty())
        assertFalse(file.exists())
    }

    @Test fun switchingUsageAnalyticsOffDeletesWhatWasWaiting() {
        val (store, file) = store()
        val uploader = uploader(store, Network())
        store.append(row(1))
        uploader.optInChanged(true)
        assertEquals(1, store.count())
        uploader.optInChanged(false)
        assertFalse(file.exists())
    }

    @Test fun withoutABackendNothingIsSentOrAdded() {
        val (store, _) = store()
        val network = Network()
        val uploader = uploader(store, network, configured = false)
        uploader.receive(listOf(row(1)))
        uploader.flushPending()
        assertTrue(network.requests.isEmpty())
        assertEquals(0, store.count())
    }

    @Test fun nothingPendingSendsNothing() {
        val (store, _) = store()
        val network = Network()
        uploader(store, network).flushPending()
        uploader(store, network).receive(emptyList())
        assertTrue(network.requests.isEmpty())
    }

    @Test fun aCrashRecordedWhileAnUploadRunsIsNotLost() {
        for (status in listOf(201, 503)) {
            val (store, _) = store("race-$status.json")
            val network = Network(status)
            // The crash handler appends its row while the POST is on its way.
            network.duringCall = { store.append(row(99)) }
            store.append(row(1))
            uploader(store, network).flushPending()
            val expected = if (status == 201) listOf(row(99)) else listOf(row(1), row(99))
            assertEquals("HTTP $status", expected, store.load())
        }
    }

    // ---- the handler --------------------------------------------------------------------

    @Test fun theHandlerRecordsThenHandsOverToThePreviousHandler() {
        val order = mutableListOf<String>()
        val previous = Thread.UncaughtExceptionHandler { _, e -> order += "previous ${e.javaClass.simpleName}" }
        val handler = RecordingExceptionHandler(previous, terminate = { order += "terminate" }) { thread, e -> order += "record ${thread.name} ${e.javaClass.simpleName}" }
        handler.uncaughtException(Thread.currentThread(), IllegalStateException("boom"))
        assertEquals(listOf("record ${Thread.currentThread().name} IllegalStateException", "previous IllegalStateException"), order)
    }

    @Test fun aFailureWhileRecordingNeverSwallowsTheCrash() {
        val order = mutableListOf<String>()
        val previous = Thread.UncaughtExceptionHandler { _, _ -> order += "previous" }
        RecordingExceptionHandler(previous, terminate = { order += "terminate" }) { _, _ -> throw OutOfMemoryError() }
            .uncaughtException(Thread.currentThread(), IllegalStateException("boom"))
        assertEquals(listOf("previous"), order)
        RecordingExceptionHandler(null, terminate = { order += "terminate" }) { _, _ -> throw IOException("disk full") }
            .uncaughtException(Thread.currentThread(), IllegalStateException("boom"))
        assertEquals(listOf("previous", "terminate"), order)
    }

    @Test fun whatTheHandlerWritesIsWhatTheNextLaunchUploads() {
        val (store, _) = store()
        val handler = RecordingExceptionHandler(Thread.UncaughtExceptionHandler { _, _ -> }, terminate = {}) { thread, e ->
            store.append(DiagnosticReport.crashRow(thread.name, e, device))
        }
        handler.uncaughtException(Thread.currentThread(), failure())
        // Next launch: a new store over the same file, then the upload.
        val (next, _) = store()
        val network = Network()
        uploader(next, network).flushPending()
        val sent = Json.parseToJsonElement(network.requests.single().body).jsonArray.single().jsonObject
        assertEquals("crash", sent.string("kind"))
        assertEquals("android", sent.string("platform"))
        assertEquals("uncaught_exception", sent.payload().string("source"))
        assertFalse(network.requests.single().body.contains("SECRET"))
        assertEquals(0, next.count())
    }

    private companion object {
        /** Shaped like the text `ApplicationExitInfo.getTraceInputStream()` gives for an ANR. */
        val ANR_TRACE = """
            |----- pid 12345 at 2026-12-01 10:00:00.000000000+0000 -----
            |Cmd line: com.handstrudel.app
            |Build fingerprint: 'google/shiba/shiba:14/AP1A.240505.005/1234567:user/release-keys'
            |ABI: 'arm64'
            |
            |DALVIK THREADS (25):
            |"main" prio=5 tid=1 Sleeping
            |  | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72a3b0e8 self=0xb400007a2c
            |  | sysTid=12345 nice=-10 cgrp=top-app sched=0/0 handle=0x7b5e9f84f8
            |  at java.lang.Thread.sleep(Native method)
            |  - sleeping on <0x0d3f2a11> (a java.lang.Object)
            |  at java.lang.Thread.sleep(Thread.java:450)
            |  at com.handstrudel.diagnostics.DiagnosticsDebugReceiver.blockMainThread(DiagnosticsDebugReceiver.kt:52)
            |  at android.os.Handler.handleCallback(Handler.java:958)
            |  at android.os.Looper.loop(Looper.java:294)
            |
            |"Signal Catcher" daemon prio=10 tid=6 Runnable
            |  | group="system" sCount=0 ucsCount=0 flags=0 obj=0x12c401a8 self=0xb400007a2d
            |  native: #00 pc 000000000053a6e0  /apex/com.android.art/lib64/libart.so (art::DumpNativeStack+108)
            |
        """.trimMargin()
    }
}
