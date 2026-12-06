package com.handstrudel.diagnostics

import com.handstrudel.app.DefaultAppAnalytics
import com.handstrudel.app.InMemoryPrefsStore
import com.handstrudel.app.StoreBackedAppPrefs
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

    @Test fun anAnrTraceCarriesNothingThatIsTheSameForEveryReportOfOneInstall() {
        // The main thread was in native code: the system's trace names each library by its path,
        // and for installed code that path has random parts that stay for the life of the install.
        val row = DiagnosticReport.exitRow(ExitRecord(reasonAnr, 1_000, NATIVE_ANR_TRACE), device)!!
        val trace = row.payload().string("anrTrace")
        for (identifying in listOf("~~", "==", "Zx8Qk1", "9aBcD", "Qq7", "Rr8", "Aa1", "Bb2", "2f1c9a3e", "/user/10/", "/mnt/expand")) {
            assertFalse(identifying, row.toString().contains(identifying))
        }
        // What a reader needs is still there: which library, in which package.
        val native = trace.lines().filter { it.trim().startsWith("native:") }.map { it.substringAfter("  /").substringBefore(" (") }
        assertEquals(
            listOf(
                "apex/com.android.runtime/lib64/bionic/libc.so",
                "data/app/com.handstrudel.app/lib/arm64/libhandstrudel_core.so",
                "data/app/com.handstrudel.app/oat/arm64/base.odex",
                "data/app/com.google.android.webview/base.apk!libwebviewchromium.so",
                "data/data/com.handstrudel.app/code_cache/startup.so",
                "data/app/com.handstrudel.app/lib/arm64/libsynth.so",
            ),
            native,
        )
        assertTrue(trace, trace.contains("(hs_engine_render+128) (BuildId: 77aa)"))
        assertEquals(
            listOf(
                "com.handstrudel.engine.NativeBridge.render(Native method)",
                "com.handstrudel.engine.HandStrudelEngine.tick(HandStrudelEngine.kt:412)",
                "android.os.Looper.loop(Looper.java:294)",
            ),
            row.frames(),
        )
        assertEquals("ANR at com.handstrudel.engine.NativeBridge.render(Native method)", row.string("summary"))
    }

    @Test fun scrubbingATrace() {
        // Android 11+: two random directories. Before that: one, or a counter.
        assertEquals("/data/app/com.handstrudel.app/base.apk", DiagnosticReport.scrubTrace("/data/app/~~a_B-c==/com.handstrudel.app-d-E_f==/base.apk"))
        assertEquals("/data/app/com.handstrudel.app/lib/arm/libx.so", DiagnosticReport.scrubTrace("/data/app/com.handstrudel.app-Xy_z-AbC==/lib/arm/libx.so"))
        assertEquals("/data/app/com.handstrudel.app/base.apk", DiagnosticReport.scrubTrace("/data/app/com.handstrudel.app-1/base.apk"))
        // The app's data directory, for any Android user and on adopted storage.
        assertEquals("/data/data/com.handstrudel.app/x.so", DiagnosticReport.scrubTrace("/data/user/0/com.handstrudel.app/x.so"))
        assertEquals("/data/data/com.handstrudel.app/x.so", DiagnosticReport.scrubTrace("/data/user_de/11/com.handstrudel.app/x.so"))
        assertEquals("/data/data/com.handstrudel.app/x.so", DiagnosticReport.scrubTrace("/mnt/expand/2f1c9a3e-7b44/user/0/com.handstrudel.app/x.so"))
        // System code has no per-install path and is left as it is.
        for (system in listOf(
            "/apex/com.android.art/lib64/libart.so (art::DumpNativeStack+108)",
            "/system/lib64/libutils.so (android::Looper::pollInner(int)+184)",
            "/system/framework/arm64/boot-framework.oat (android.os.MessageQueue.nativePollOnce+140)",
            "/product/app/webview-stub/webview-stub.apk",
            "/memfd:jit-cache (deleted) (com.handstrudel.Loop.run+12)",
            "at com.handstrudel.data.app.Foo-Bar.baz(Foo.kt:1)",
        )) {
            assertEquals(system, DiagnosticReport.scrubTrace(system))
        }
        // Once is enough, and a trace without native frames comes through untouched.
        val scrubbed = DiagnosticReport.scrubTrace(NATIVE_ANR_TRACE)
        assertEquals(scrubbed, DiagnosticReport.scrubTrace(scrubbed))
        assertEquals(ANR_TRACE, DiagnosticReport.scrubTrace(ANR_TRACE))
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

    private class Network(var status: Int? = 201, var errorBody: String = "") {
        val requests = mutableListOf<DiagnosticsRequest>()
        var duringCall: () -> Unit = {}
        fun send(request: DiagnosticsRequest): DiagnosticsResponse {
            requests += request
            duringCall()
            return DiagnosticsResponse(status ?: throw IOException("offline"), errorBody)
        }
    }

    /** PostgREST's body for a row that fails a check of the table (HTTP 400). */
    private fun checkViolation(constraint: String, code: String = "23514") =
        """{"code":"$code","details":"Failing row contains (5b1f…, 2026-12-06 10:00:00+00, crash, android, 1.0.2, 3, 15, Pixel 8, null, f, {…}).",""" +
            """"hint":null,"message":"new row for relation \"app_diagnostics\" violates check constraint \"$constraint\""}"""

    private val platformCheckViolation = checkViolation("app_diagnostics_platform_check")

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
        // A retry would fail the same way.
        for (status in listOf(400, 401, 403, 404, 409, 422)) {
            val (store, _) = store("no-$status.json")
            store.append(row(1))
            uploader(store, Network(status)).receive(listOf(row(2)))
            assertEquals("HTTP $status", 0, store.count())
        }
    }

    @Test fun aRowTheTableRefusesForItsContentIsForgotten() {
        // A check that is about the row itself: too large a payload, an unknown kind.
        for (constraint in listOf("app_diagnostics_payload_check", "app_diagnostics_kind_check")) {
            val (store, _) = store("$constraint.json")
            store.append(row(1))
            uploader(store, Network(400, checkViolation(constraint))).receive(listOf(row(2)))
            assertEquals(constraint, 0, store.count())
        }
    }

    @Test fun aBackendThatDoesNotTakeAndroidRowsYetKeepsThemForLater() {
        // The app was released before `20261201010000_app_diagnostics_android.sql` was applied:
        // the table's platform check still only allows `ios`. Nothing is wrong with the rows.
        val (store, _) = store()
        val network = Network(400, platformCheckViolation)
        val uploader = uploader(store, network)
        store.append(row(1))
        uploader.receive(listOf(row(2)))
        assertEquals(listOf(row(1), row(2)), store.load())
        uploader.flushPending()
        assertEquals("still waiting, in the same order", listOf(row(1), row(2)), store.load())

        // The migration is applied: the next launch delivers them.
        network.status = 201
        network.errorBody = ""
        uploader.flushPending()
        assertEquals(0, store.count())
        assertEquals(listOf(row(1), row(2)), sentRows(network).takeLast(2))
        assertEquals(3, network.requests.size)
    }

    @Test fun rowsKeptForAnOlderBackendAreStillCappedAndDeletedOnOptOut() {
        val (store, file) = store()
        val network = Network(400, platformCheckViolation)
        repeat(45) { store.append(row(it)) }
        uploader(store, network).receive(List(20) { row(100 + it) })
        assertEquals(50, store.count())
        assertEquals("the newest are kept", row(119), store.load().last())
        uploader(store, network, optedIn = false).flushPending()
        assertFalse(file.exists())
    }

    @Test fun aCrashRecordedWhileAnOlderBackendRefusesIsNotLost() {
        val (store, _) = store()
        val network = Network(400, platformCheckViolation)
        network.duringCall = { store.append(row(99)) }
        store.append(row(1))
        uploader(store, network).flushPending()
        assertEquals(listOf(row(1), row(99)), store.load())
    }

    @Test fun onlyThePlatformCheckOfThisTableCountsAsAnOlderBackend() {
        fun lacksAndroid(status: Int, body: String) = DiagnosticsUploader.backendLacksAndroid(DiagnosticsResponse(status, body))
        assertTrue(lacksAndroid(400, platformCheckViolation))
        assertEquals("app_diagnostics_platform_check", DiagnosticsUploader.PLATFORM_CHECK)

        assertFalse("another check", lacksAndroid(400, checkViolation("app_diagnostics_kind_check")))
        assertFalse("another error with the same words", lacksAndroid(400, checkViolation("app_diagnostics_platform_check", code = "23502")))
        assertTrue("the error decides, not which 4xx carries it", lacksAndroid(409, platformCheckViolation))
        assertFalse("a server error is retried anyway", lacksAndroid(500, platformCheckViolation))
        assertFalse("not a refusal", lacksAndroid(201, platformCheckViolation))
        assertFalse("no body", lacksAndroid(400, ""))
        assertFalse("not JSON", lacksAndroid(400, "<html>Bad Request app_diagnostics_platform_check 23514</html>"))
        assertFalse("a cut-off body", lacksAndroid(400, platformCheckViolation.dropLast(10)))
        assertFalse("not an object", lacksAndroid(400, """["23514","app_diagnostics_platform_check"]"""))
        assertFalse("a number is not the code", lacksAndroid(400, """{"code":23514,"message":"app_diagnostics_platform_check"}"""))
        assertFalse("no message", lacksAndroid(400, """{"code":"23514","message":null}"""))
        // The name in a row's own text (PostgreSQL quotes the failing row in `details`) does not count.
        assertFalse(lacksAndroid(400, """{"code":"23514","details":"app_diagnostics_platform_check","message":"violates check constraint \"app_diagnostics_kind_check\""}"""))
    }

    @Test fun whichAnswersEndAnUpload() {
        fun isFinal(status: Int, body: String = "") = DiagnosticsUploader.isFinal(DiagnosticsResponse(status, body))
        listOf(200, 201, 204, 400, 401, 403, 404, 409, 413, 422, 429).forEach { assertTrue("HTTP $it", isFinal(it)) }
        listOf(100, 301, 304, 500, 502, 503, 504).forEach { assertFalse("HTTP $it", isFinal(it)) }
        assertFalse(isFinal(400, platformCheckViolation))
        assertTrue(isFinal(400, checkViolation("app_diagnostics_payload_check")))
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

    // ---- a launch -----------------------------------------------------------------------

    private fun sentRows(network: Network) = network.requests.flatMap { Json.parseToJsonElement(it.body).jsonArray.map { row -> row.jsonObject } }

    @Test fun theFirstLaunchRemembersTheBuildAndReportsNothingOlder() {
        val (store, _) = store()
        val network = Network()
        val state = InMemoryPrefsStore()
        val asked = mutableListOf<Long?>()
        CrashDiagnostics.onLaunch(state, device, uploader(store, network), now = 9_000) { since ->
            asked += since
            listOf(ExitRecord(reasonCrashNative, 3_000), ExitRecord(reasonAnr, 2_000, ANR_TRACE))
        }
        assertEquals("no earlier launch to count from", listOf<Long?>(null), asked)
        assertTrue("exits of builds that did not record their version are not reported", network.requests.isEmpty())
        assertEquals("9000", state.getString(CrashDiagnostics.LAST_EXIT_KEY))
        assertEquals("1.0.2", state.getString(CrashDiagnostics.LAST_VERSION_KEY))
        assertEquals("3", state.getString(CrashDiagnostics.LAST_BUILD_KEY))
    }

    @Test fun anExitSinceTheLastLaunchIsReportedWithTheBuildThatDied() {
        val (store, _) = store()
        val network = Network()
        val state = InMemoryPrefsStore()
        CrashDiagnostics.onLaunch(state, device, uploader(store, network), now = 2_000) { emptyList() }
        assertEquals("2000", state.getString(CrashDiagnostics.LAST_EXIT_KEY))

        // 1.0.2 (3) crashed twice, then the app was updated; 1.0.3 (4) is what starts now.
        val updated = device.copy(appVersion = "1.0.3", build = "4")
        val exits = listOf(
            ExitRecord(reasonCrashNative, 5_000),
            ExitRecord(reasonAnr, 4_000, ANR_TRACE),
            ExitRecord(reasonUserRequested, 3_000),
            ExitRecord(reasonCrashNative, 1_000), // before the launch that started counting
        )
        val asked = mutableListOf<Long?>()
        CrashDiagnostics.onLaunch(state, updated, uploader(store, network), now = 9_000) { since ->
            asked += since
            exits
        }
        assertEquals(listOf<Long?>(2_000), asked)
        val rows = sentRows(network)
        assertEquals("oldest first", listOf("hang", "crash"), rows.map { it.string("kind") })
        assertEquals(listOf("1.0.2", "1.0.2"), rows.map { it.string("app_version") })
        assertEquals(listOf("3", "3"), rows.map { it.string("build") })
        assertEquals("the newest exit", "5000", state.getString(CrashDiagnostics.LAST_EXIT_KEY))
        assertEquals("1.0.3", state.getString(CrashDiagnostics.LAST_VERSION_KEY))
        assertEquals("4", state.getString(CrashDiagnostics.LAST_BUILD_KEY))

        // The system still lists the same exits at the next launch: nothing is reported twice.
        CrashDiagnostics.onLaunch(state, updated, uploader(store, network), now = 10_000) { exits }
        assertEquals(1, network.requests.size)
        assertEquals("5000", state.getString(CrashDiagnostics.LAST_EXIT_KEY))
    }

    @Test fun aLaunchWithoutNewExitsStillUploadsWhatACrashLeftBehind() {
        val (store, _) = store()
        val network = Network()
        val state = InMemoryPrefsStore().apply { putString(CrashDiagnostics.LAST_EXIT_KEY, "2000") }
        store.append(row(1)) // written by the uncaught-exception handler as the last process died
        CrashDiagnostics.onLaunch(state, device, uploader(store, network), now = 9_000) { listOf(ExitRecord(reasonCrash, 5_000)) }
        assertEquals(listOf(row(1)), sentRows(network))
        assertEquals(0, store.count())
        assertEquals("the JVM crash's exit record is seen, not reported again", "5000", state.getString(CrashDiagnostics.LAST_EXIT_KEY))
    }

    @Test fun beforeAndroid11ThereAreNoExitRecords() {
        val (store, _) = store()
        val network = Network()
        val state = InMemoryPrefsStore()
        store.append(row(1))
        CrashDiagnostics.onLaunch(state, device, uploader(store, network), now = 9_000, exits = null)
        assertEquals("the handler's row is still uploaded", listOf(row(1)), sentRows(network))
        assertNull(state.getString(CrashDiagnostics.LAST_EXIT_KEY))
        assertEquals("1.0.2", state.getString(CrashDiagnostics.LAST_VERSION_KEY))
        assertEquals("3", state.getString(CrashDiagnostics.LAST_BUILD_KEY))
    }

    @Test fun optedOutALaunchSendsNothingAndKeepsNothing() {
        val (store, file) = store()
        val network = Network()
        val state = InMemoryPrefsStore().apply { putString(CrashDiagnostics.LAST_EXIT_KEY, "2000") }
        store.append(row(1))
        CrashDiagnostics.onLaunch(state, device, uploader(store, network, optedIn = false), now = 9_000) {
            listOf(ExitRecord(reasonCrashNative, 5_000))
        }
        assertTrue(network.requests.isEmpty())
        assertFalse(file.exists())
        // Opting in later does not bring back what happened while opted out.
        assertEquals("5000", state.getString(CrashDiagnostics.LAST_EXIT_KEY))
        CrashDiagnostics.onLaunch(state, device, uploader(store, network), now = 10_000) { listOf(ExitRecord(reasonCrashNative, 5_000)) }
        assertTrue(network.requests.isEmpty())
    }

    @Test fun aDamagedTimestampCountsAsAFirstLaunch() {
        val (store, _) = store()
        val network = Network()
        val state = InMemoryPrefsStore().apply { putString(CrashDiagnostics.LAST_EXIT_KEY, "yesterday") }
        CrashDiagnostics.onLaunch(state, device, uploader(store, network), now = 9_000) { listOf(ExitRecord(reasonCrashNative, 5_000)) }
        assertTrue(network.requests.isEmpty())
        assertEquals("9000", state.getString(CrashDiagnostics.LAST_EXIT_KEY))
    }

    // ---- the opt-in ---------------------------------------------------------------------

    @Test fun theOptInIsReadTheWayTheUsageAnalyticsSwitchWritesIt() {
        // Diagnostics read the switch straight from the app's preferences (they start before
        // `AppServices`, and run in the crash handler). The key and the encoding must be the
        // ones `StoreBackedAppPrefs` uses, or reporting silently stops, or starts unasked.
        val store = InMemoryPrefsStore()
        assertFalse("never switched on: off", CrashDiagnostics.optedIn(store))
        val prefs = StoreBackedAppPrefs(store)
        assertFalse(prefs.appUsageAnalyticsEnabled.value)

        prefs.setAppUsageAnalyticsEnabled(true)
        assertTrue(CrashDiagnostics.optedIn(store))
        assertEquals("true", store.getString("appUsageAnalyticsEnabled"))
        assertEquals("appUsageAnalyticsEnabled", DefaultAppAnalytics.OPT_IN_KEY)

        prefs.setAppUsageAnalyticsEnabled(false)
        assertFalse(CrashDiagnostics.optedIn(store))
    }

    @Test fun whateverIsStoredDiagnosticsAndTheSwitchAgree() {
        for (raw in listOf(null, "true", "false", "TRUE", "True", "1", "yes", "", " true")) {
            val store = InMemoryPrefsStore()
            store.putString(DefaultAppAnalytics.OPT_IN_KEY, raw)
            val shown = StoreBackedAppPrefs(store).appUsageAnalyticsEnabled.value
            assertEquals("stored: $raw", shown, CrashDiagnostics.optedIn(store))
            assertEquals("stored: $raw", raw == "true", shown)
        }
    }

    @Test fun theUploaderFollowsTheSwitchThroughTheSamePreferences() {
        val (store, file) = store()
        val network = Network()
        val appPrefs = InMemoryPrefsStore()
        val prefs = StoreBackedAppPrefs(appPrefs)
        val uploader = DiagnosticsUploader({ backend }, { CrashDiagnostics.optedIn(appPrefs) }, store, network::send)

        store.append(row(1))
        uploader.flushPending()
        assertTrue("off by default: nothing is sent", network.requests.isEmpty())
        assertFalse("and what was waiting is deleted", file.exists())

        prefs.setAppUsageAnalyticsEnabled(true)
        store.append(row(2))
        uploader.flushPending()
        assertEquals(listOf(row(2)), sentRows(network))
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

        /** The same, with the main thread blocked in native code: its block lists library paths. */
        val NATIVE_ANR_TRACE = """
            |----- pid 12345 at 2026-12-01 10:00:00.000000000+0000 -----
            |Cmd line: com.handstrudel.app
            |
            |DALVIK THREADS (25):
            |"main" prio=5 tid=1 Native
            |  | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72a3b0e8 self=0xb400007a2c
            |  | sysTid=12345 nice=-10 cgrp=top-app sched=0/0 handle=0x7b5e9f84f8
            |  | state=S schedstat=( 1 2 3 ) utm=1 stm=1 core=2 HZ=100
            |  | stack=0x7fd1c3a000-0x7fd1c3c000 stackSize=8188KB
            |  | held mutexes=
            |  native: #00 pc 000000000009c5a8  /apex/com.android.runtime/lib64/bionic/libc.so (__futex_wait_ex+8) (BuildId: 5a1b)
            |  native: #01 pc 00000000000d1234  /data/app/~~Zx8Qk1_abc-DEFgh==/com.handstrudel.app-9aBcD_eF-gHiJ==/lib/arm64/libhandstrudel_core.so (hs_engine_render+128) (BuildId: 77aa)
            |  native: #02 pc 0000000000001234  /data/app/~~Zx8Qk1_abc-DEFgh==/com.handstrudel.app-9aBcD_eF-gHiJ==/oat/arm64/base.odex (com.handstrudel.engine.NativeBridge.render+84)
            |  native: #03 pc 0000000000005678  /data/app/~~Qq7==/com.google.android.webview-Rr8==/base.apk!libwebviewchromium.so (offset 0x1000)
            |  native: #04 pc 0000000000009abc  /data/user/10/com.handstrudel.app/code_cache/startup.so (fn+4)
            |  native: #05 pc 000000000000def0  /mnt/expand/2f1c9a3e-7b44-4c0d-9e1a-5d6f7a8b9c0d/app/~~Aa1==/com.handstrudel.app-Bb2==/lib/arm64/libsynth.so (render+8)
            |  at com.handstrudel.engine.NativeBridge.render(Native method)
            |  at com.handstrudel.engine.HandStrudelEngine.tick(HandStrudelEngine.kt:412)
            |  at android.os.Looper.loop(Looper.java:294)
            |
            |"Signal Catcher" daemon prio=10 tid=6 Runnable
            |  | group="system" sCount=0 ucsCount=0 flags=0 obj=0x12c401a8 self=0xb400007a2d
            |
        """.trimMargin()
    }
}
