package com.handstrudel.diagnostics

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import com.handstrudel.BuildConfig
import com.handstrudel.app.DefaultAppAnalytics
import com.handstrudel.app.PrefsStore
import com.handstrudel.app.SharedPrefsStore
import com.handstrudel.app.UsageEventSender
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Crash and hang reports, uploaded to our own Supabase table (`public.app_diagnostics`,
 * insert-only for the app). The Android counterpart of iOS `CrashDiagnostics` (MetricKit):
 *
 * * JVM crashes: an uncaught-exception handler writes one pending row to a file as the process
 *   dies, then hands over to the handler that was there before (the system's, which ends the
 *   process as usual).
 * * Native crashes and ANRs: on Android 11+ the system keeps the reasons recent processes ended
 *   (`ActivityManager.getHistoricalProcessExitReasons`); each launch reports the new ones.
 *
 * Rows are uploaded at the next launch. Nothing is written or sent unless the player opted in
 * to Usage Analytics, and nothing carries an exception message, an account id or a device id.
 */
object CrashDiagnostics {
    internal const val LAST_EXIT_KEY = "diagnosticsLastExitTimestamp"
    internal const val LAST_VERSION_KEY = "diagnosticsLastAppVersion"
    internal const val LAST_BUILD_KEY = "diagnosticsLastBuild"
    private const val MAX_EXITS = 16
    private const val MAX_TRACE_BYTES = 1_000_000

    private val started = AtomicBoolean(false)
    private val worker: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { task -> Thread(task, "diagnostics").apply { isDaemon = true } }
    }
    @Volatile private var uploader: DiagnosticsUploader? = null

    /**
     * Called first thing in `Application.onCreate` (through `PlatformLaunch.onApplicationCreate`),
     * so a crash anywhere later in start-up is still recorded. Cheap on the calling thread: it
     * installs the handler and leaves file and network work to a background thread.
     */
    fun start(app: Application) {
        if (!started.compareAndSet(false, true)) return
        val isOptedIn = { optedIn(app) }
        val store = DiagnosticsStore { File(app.noBackupFilesDir, DiagnosticsStore.FILE_NAME) }
        val backend = { backend() }
        val uploader = DiagnosticsUploader(backend, isOptedIn, store).also { uploader = it }

        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler(
            RecordingExceptionHandler(previous) { thread, throwable ->
                if (isOptedIn() && backend() != null) store.append(DiagnosticReport.crashRow(thread.name, throwable, device()))
            },
        )

        worker.execute {
            try {
                onLaunch(app, uploader, isOptedIn)
            } catch (_: Exception) {
                // Diagnostics never get in the app's way.
            }
        }
        if (BuildConfig.DEBUG) DiagnosticsDebugReceiver.register(app)
    }

    /**
     * Called from `PlatformLaunch.start` with the Usage Analytics switch: turning it off deletes
     * the rows that were waiting, at once rather than at the next launch.
     */
    fun observeOptIn(optIn: StateFlow<Boolean>) {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            optIn.drop(1).collect { optedIn -> worker.execute { uploader?.optInChanged(optedIn) } }
        }
    }

    /** Debug hook (`DiagnosticsDebugReceiver`): upload what is pending now, and say how many rows are left. */
    internal fun flushNow(onDone: (pending: Int) -> Unit) {
        val uploader = uploader ?: return onDone(-1)
        worker.execute {
            uploader.flushPending()
            onDone(uploader.pendingCount())
        }
    }

    private fun onLaunch(app: Application, uploader: DiagnosticsUploader, isOptedIn: () -> Boolean) {
        // Process exits are recorded by the system from Android 11 on.
        val exits: ((Long?) -> List<ExitRecord>)? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            { since -> recentExits(app, since, readTraces = isOptedIn()) }
        } else {
            null
        }
        // Our own keys in the app's preferences file (`AppPrefs` is frozen and does not know them).
        onLaunch(SharedPrefsStore(app), device(), uploader, System.currentTimeMillis(), exits)
    }

    /**
     * What every launch does, without the framework: report the exits the system recorded since
     * the last launch ([exits] gets the timestamp seen then; null before Android 11), remember
     * where that list ends and which build is running now, and upload.
     */
    internal fun onLaunch(
        state: PrefsStore,
        current: DiagnosticsDevice,
        uploader: DiagnosticsUploader,
        now: Long,
        exits: ((since: Long?) -> List<ExitRecord>)?,
    ) {
        val rows = if (exits != null) {
            // The process that ended ran the build saved at the previous launch.
            val previous = current.copy(
                appVersion = state.getString(LAST_VERSION_KEY) ?: current.appVersion,
                build = state.getString(LAST_BUILD_KEY) ?: current.build,
            )
            val lastSeen = state.getString(LAST_EXIT_KEY)?.toLongOrNull()
            val scan = DiagnosticReport.exitRows(exits(lastSeen), lastSeen, now, previous)
            state.putString(LAST_EXIT_KEY, scan.lastSeen.toString())
            scan.rows
        } else {
            emptyList()
        }
        state.putString(LAST_VERSION_KEY, current.appVersion)
        state.putString(LAST_BUILD_KEY, current.build)
        // `receive` returns early without rows, so the pending ones are flushed separately.
        if (rows.isEmpty()) uploader.flushPending() else uploader.receive(rows)
    }

    @Suppress("NewApi") // Called on API 30+ only.
    private fun recentExits(app: Application, since: Long?, readTraces: Boolean): List<ExitRecord> {
        val manager = app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return emptyList()
        return manager.getHistoricalProcessExitReasons(app.packageName, 0, MAX_EXITS).map { info ->
            val wanted = readTraces && since != null && info.timestamp > since && info.reason == ApplicationExitInfo.REASON_ANR
            ExitRecord(info.reason, info.timestamp, if (wanted) trace(info) else null)
        }
    }

    @Suppress("NewApi")
    private fun trace(info: ApplicationExitInfo): String? = try {
        info.traceInputStream?.use { stream ->
            val bytes = ByteArray(MAX_TRACE_BYTES)
            var length = 0
            while (length < bytes.size) {
                val read = stream.read(bytes, length, bytes.size - length)
                if (read < 0) break
                length += read
            }
            String(bytes, 0, length, Charsets.UTF_8)
        }
    } catch (_: Exception) {
        null
    }

    private fun device() = DiagnosticsDevice(
        appVersion = BuildConfig.VERSION_NAME,
        build = BuildConfig.VERSION_CODE.toString(),
        osVersion = DiagnosticReport.osVersion(Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
        deviceModel = DiagnosticReport.deviceModel(Build.MANUFACTURER, Build.MODEL),
    )

    private fun backend(): DiagnosticsUploader.Backend? =
        if (UsageEventSender.isBackendConfigured(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)) {
            DiagnosticsUploader.Backend(BuildConfig.SUPABASE_URL, BuildConfig.SUPABASE_ANON_KEY)
        } else {
            null
        }

    /**
     * The Usage Analytics switch, read from the app's preferences file directly: this runs before
     * `AppServices` exists, and in the crash handler. `SharedPrefsStore(context)` is the file
     * `AppServices` gives `StoreBackedAppPrefs`.
     */
    private fun optedIn(context: Context): Boolean = optedIn(SharedPrefsStore(context))

    /**
     * On only for the exact value `StoreBackedAppPrefs` writes for "on" under the key the
     * Usage Analytics switch uses. Unset (never asked) and anything else are off.
     */
    internal fun optedIn(appPrefs: PrefsStore): Boolean = appPrefs.getString(DefaultAppAnalytics.OPT_IN_KEY) == "true"
}

/**
 * Records the crash, then lets the previous handler do what it always did (on Android, show
 * the system's crash dialog or end the process). Recording can never stop that from happening.
 */
internal class RecordingExceptionHandler(
    private val previous: Thread.UncaughtExceptionHandler?,
    /** Only without a previous handler, which Android always installs: end the process ourselves. */
    private val terminate: () -> Unit = {
        Process.killProcess(Process.myPid())
        exitProcess(10)
    },
    private val record: (Thread, Throwable) -> Unit,
) : Thread.UncaughtExceptionHandler {
    override fun uncaughtException(thread: Thread, throwable: Throwable) {
        try {
            record(thread, throwable)
        } catch (_: Throwable) {
            // Out of memory, a full disk, a second failure: the crash itself still gets reported.
        }
        if (previous != null) previous.uncaughtException(thread, throwable) else terminate()
    }
}
