package com.handstrudel.ui.nav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.handstrudel.app.AppServices
import com.handstrudel.app.DeepLinkRouter
import com.handstrudel.app.Funnel
import com.handstrudel.app.LinkHooks
import com.handstrudel.engine.CameraIssue
import com.handstrudel.engine.PlayInput
import com.handstrudel.engine.StudioMode
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.models.ScaleSelection
import com.handstrudel.models.SoundSetup
import com.handstrudel.social.SocialEntryPoints
import com.handstrudel.social.model.LearnToPlayRequest
import com.handstrudel.social.model.PerformanceLink
import com.handstrudel.social.model.ReplyTakeRequest
import com.handstrudel.social.model.ReplyTarget
import com.handstrudel.social.model.Video
import com.handstrudel.store.LockedSoundOffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * The app's [AppNavigator] (iOS `ContentView` actions and `@State`). Owner: shell.
 * App-scoped (created once in `HandStrudelApplication`) so tab, session and alert state
 * survive activity recreation. The activity attaches a [PermissionHost] while it exists.
 *
 * Besides the interface it exposes host state ([notice], [error], [sheet],
 * [isStartingSession], [feedFullscreen], [lockedSound]) that the root composable renders.
 *
 * 1.0.2: frozen after the seams commit. The parts that belong to one workstream live in their
 * own files and this class only delegates to them: [LockedSoundFlow] (store), [LearnFlow]
 * (stage), [ReplyFlow] (growth). See docs/android-1.0.2-parity.md 3.2 S3.
 */
class DefaultAppNavigator(
    private val services: AppServices,
    private val scope: CoroutineScope,
    private val appContext: Context,
) : AppNavigator {

    data class Notice(val text: String, val id: Long = System.nanoTime())
    data class ErrorAlert(val title: String, val message: String, val id: Long = System.nanoTime())
    sealed interface Sheet {
        data class Post(val video: Video) : Sheet
        data class Comments(val video: Video) : Sheet
        /** A post opened from a "Challenge a friend" link (iOS `linkedChallenge`). */
        data class Challenge(val video: Video) : Sheet
    }

    /**
     * Launches a runtime-permission request; implemented by the current activity, which
     * reports the answer through [onPermissionResult]. The pending callback lives here
     * (app-scoped), so an answer still lands if the activity is recreated meanwhile.
     */
    fun interface PermissionHost {
        fun launch(permission: String)
    }

    var permissionHost: PermissionHost? = null
    private var pendingPermission: String? = null
    private val pendingPermissionCallbacks = mutableListOf<(Boolean) -> Unit>()

    /** Social seams, replaceable for tests and the debug fake (see `DebugFakeSocial`). */
    var socialConfigured: () -> Boolean = { services.auth.isConfigured }
    var fetchVideo: suspend (UUID) -> Video? = { SocialEntryPoints.loadVideo(it) }

    private val _destination = MutableStateFlow(Destination.Music)
    override val destination: StateFlow<Destination> = _destination
    private val _startingSession = MutableStateFlow(false)
    /** iOS `startingSession`: tabs and Start are disabled until the engine runs or errors. */
    override val isStartingSession: StateFlow<Boolean> = _startingSession
    private val _feedFullscreen = MutableStateFlow(false)
    /** iOS `feedFullscreen`: hides the status bar and blacks out the background. */
    val feedFullscreen: StateFlow<Boolean> = _feedFullscreen
    private val _notice = MutableStateFlow<Notice?>(null)
    val notice: StateFlow<Notice?> = _notice
    private val _error = MutableStateFlow<ErrorAlert?>(null)
    val error: StateFlow<ErrorAlert?> = _error
    private val _sheet = MutableStateFlow<Sheet?>(null)
    val sheet: StateFlow<Sheet?> = _sheet

    private var noticeJob: Job? = null
    private var linkJob: Job? = null
    private var startWatchdog: Job? = null

    /**
     * iOS `pendingLearn` / `pendingReply` as one action: what to do once the session opened by
     * [trySharedSound] is running. Main thread only, like the rest of this class.
     */
    private var pendingOnRunning: (() -> Unit)? = null
    /** True while [trySharedSound] is inside [startSession]; any other start drops the waiting action. */
    private var openingSharedSound = false

    // 1.0.2: one file per workstream. Declared before `init`, whose collectors may run at once.
    /** Owner: store. */
    internal val lockedSounds = LockedSoundFlow(this, services, scope)
    /** Owner: stage. */
    internal val learn = LearnFlow(this, services, scope)
    /** Owner: growth. */
    internal val replies = ReplyFlow(this, services, scope)
    /** 1.0.3. Owner: format. */
    internal val instruments = InstrumentFlow(this, services, scope)

    /** iOS `lockedSound`: the unlock screen `StoreEntryPoints.LockedSoundPaywallHost` shows, or null. */
    val lockedSound: StateFlow<LockedSoundOffer?> get() = lockedSounds.offer
    override val replyTarget: StateFlow<ReplyTarget?> get() = replies.target

    init {
        val engine = services.engine
        // iOS onChange(of: engine.isRunning) / onChange(of: engine.status).
        scope.launch {
            combine(engine.isRunning, engine.status) { running, status -> running to status }.collect { (running, status) ->
                if (running || status.startsWith("error:")) endStarting()
            }
        }
        scope.launch {
            engine.isRunning.drop(1).distinctUntilChanged().collect { running ->
                if (running) {
                    // The session opened by `trySharedSound(setup, onRunning)` is up: the reply
                    // target is set and the lesson starts now (iOS `onChange(of: engine.isRunning)`).
                    val action = pendingOnRunning
                    pendingOnRunning = null
                    action?.invoke()
                    // 1.0.3: then the instrument waiting for a session (iOS `pendingInstrument`).
                    instruments.onSessionRunning()
                } else {
                    replies.onSessionEnded()
                    learn.onSessionEnded()
                    services.capture.onSessionEnded()
                }
            }
        }
        // iOS `.onChange(of: auth.userId) { draftPostNotice = nil }`.
        scope.launch {
            services.auth.userId.drop(1).distinctUntilChanged().collect { clearNotice() }
        }
    }

    override fun select(d: Destination) {
        if (_startingSession.value) return // iOS disables the tab bar while starting.
        _destination.value = d
        if (d != Destination.Feed) _feedFullscreen.value = false
    }

    /** Feed's `onFullscreenChanged` (only honoured on the Feed tab, like iOS). */
    fun setFeedFullscreen(fullscreen: Boolean) {
        _feedFullscreen.value = fullscreen && _destination.value == Destination.Feed
    }

    override fun startSession(setup: SoundSetup?, useCurrentSoundAsFallback: Boolean) {
        val engine = services.engine
        if (engine.isRunning.value || _startingSession.value) return
        // A session started any other way (Start, a retake) never runs a waiting lesson or reply.
        if (!openingSharedSound) pendingOnRunning = null
        // iOS: a posted sound that needs Pro gets the unlock screen instead of a dead-end error.
        if (setup != null && !useCurrentSoundAsFallback && services.store.isLocked(setup)) {
            lockedSounds.offer(setup)
            return
        }
        val applied = setup?.let { engine.applySoundSetup(it, services.store) } ?: false
        if (setup != null && !applied && !useCurrentSoundAsFallback) {
            showError(ALERT_TITLE, SETUP_UNAVAILABLE)
            return
        }
        limitScaleToEntitlement()
        beginStarting()
        _destination.value = Destination.Music
        _feedFullscreen.value = false
        _sheet.value = null
        if (!applied) engine.switchMode(StudioMode.SCALE)
        val input = services.prefs.studioPlayInput.value
        if (input == PlayInput.AIR && !isGranted(Manifest.permission.CAMERA)) {
            // Lazily, only when a session starts with Air input. Denial plays by touch (iOS fallBackToTouch).
            requestPermission(Manifest.permission.CAMERA) { granted ->
                if (engine.isRunning.value) return@requestPermission
                if (!granted) engine.reportCameraIssue(CameraIssue.PERMISSION_DENIED)
                engine.start(if (granted) PlayInput.AIR else PlayInput.TOUCH)
            }
        } else {
            engine.start(input)
        }
    }

    override fun changePlayInput(input: PlayInput) {
        val engine = services.engine
        services.prefs.setStudioPlayInput(input) // iOS sets `preferredInput` first, even if access is then denied.
        if (input == PlayInput.AIR && engine.isRunning.value && !isGranted(Manifest.permission.CAMERA)) {
            requestPermission(Manifest.permission.CAMERA) { _ ->
                // Granted: the engine starts the camera. Denied: its access check reports
                // PERMISSION_DENIED and falls back to touch (iOS `startSession` → `fallBackToTouch`).
                if (engine.isRunning.value) engine.setPlayInput(PlayInput.AIR)
            }
            return
        }
        engine.setPlayInput(input)
    }

    /** iOS `limitScaleToEntitlement`: an unentitled scale becomes Pentatonic. */
    private fun limitScaleToEntitlement() {
        val engine = services.engine
        val pack = engine.selectedScale.value.packId ?: return
        if (!services.store.isUnlocked(pack)) engine.setScale(ScaleSelection.PENTATONIC)
    }

    override fun trySharedSound(setup: SoundSetup) {
        if (services.engine.isRunning.value || _startingSession.value) {
            pendingOnRunning = null
            instruments.dropPending()
            showError(ALERT_TITLE, CLOSE_SESSION_FIRST)
            return
        }
        openingSharedSound = true
        try {
            startSession(setup)
        } finally {
            openingSharedSound = false
        }
        // iOS: keep a lesson or reply waiting while its sound's unlock screen is up.
        if (!_startingSession.value && !services.engine.isRunning.value && !lockedSounds.hasPendingUnlock) {
            pendingOnRunning = null
        }
    }

    override fun trySharedSound(setup: SoundSetup, onRunning: () -> Unit) {
        pendingOnRunning = onRunning
        trySharedSound(setup)
    }

    override fun learnToPlay(request: LearnToPlayRequest) = trySharedSound(request.setup) { learn.begin(request) }

    override fun replyWithTake(request: ReplyTakeRequest) = replies.start(request)

    /**
     * 1.0.3 (iOS `openInstrument`). The request waits in [InstrumentFlow], apart from
     * [pendingOnRunning]: iOS keeps `pendingInstrument` beside `pendingLearn` and `pendingReply`
     * and clears it in fewer places (docs/android-1.0.3-parity.md 0.3).
     */
    override fun playInstrument(request: PlayInstrumentRequest) = instruments.play(request)

    override fun cancelReply() = replies.cancel()

    /** The unlock screen closed (`StoreEntryPoints.LockedSoundPaywallHost`; iOS `resumeUnlockedSound`). */
    fun onLockedSoundDismissed() = lockedSounds.onDismissed()

    /** For [LockedSoundFlow]: the sound stayed locked, so the lesson, reply or instrument waiting for it is dropped. */
    internal fun dropPendingAction() {
        pendingOnRunning = null
        instruments.dropPending()
    }

    override fun prepareBacking(video: Video) {
        _sheet.value = null
        _destination.value = Destination.Music
        _feedFullscreen.value = false
        services.capture.prepareBacking(video)
    }

    override fun openPerformance(link: PerformanceLink) {
        if (!socialConfigured()) {
            Log.i(TAG, "openPerformance ignored (social unavailable): $link")
            return
        }
        Log.i(TAG, "openPerformance $link")
        linkJob?.cancel()
        linkJob = scope.launch {
            val video = try {
                fetchVideo(link.videoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.i(TAG, "openPerformance fetch failed: ${e.javaClass.simpleName}")
                showError(ALERT_TITLE, DeepLinkRouter.LINK_FAILED)
                return@launch
            }
            when (val outcome = DeepLinkRouter.resolve(link, video)) {
                is DeepLinkRouter.Outcome.ShowPost -> _sheet.value = Sheet.Post(outcome.video)
                is DeepLinkRouter.Outcome.ShowChallenge -> {
                    _sheet.value = Sheet.Challenge(outcome.video)
                    Funnel.challengeLinkOpened()
                }
                is DeepLinkRouter.Outcome.ShowComments -> _sheet.value = Sheet.Comments(outcome.video)
                is DeepLinkRouter.Outcome.PlayAlong -> prepareBacking(outcome.video)
                is DeepLinkRouter.Outcome.TrySound -> trySharedSound(outcome.setup)
                is DeepLinkRouter.Outcome.Error -> showError(ALERT_TITLE, outcome.message)
            }
        }
    }

    override fun openLink(url: String): Boolean {
        // Listen (docs/listen.md 3.1): a deep link or push tap closes it first, so nothing the
        // link shows (sheets, notices, alerts, instrument and invite flows) opens under it.
        // Does nothing unless Listen is open.
        com.handstrudel.social.listen.ListenController.close()
        // 1.0.3: an instrument file first (iOS `openSocialLink` order), then invites, then posts.
        if (LinkHooks.instrumentFile(url)) return true
        if (LinkHooks.inviteCapture(url)) return true
        val link = PerformanceLink.parse(url) ?: return false
        openPerformance(link)
        return true
    }

    fun dismissSheet() { _sheet.value = null }
    fun dismissError() { _error.value = null }

    override fun showNotice(text: String, millis: Long) {
        val notice = Notice(text)
        _notice.value = notice
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(millis)
            if (_notice.value == notice) _notice.value = null
        }
    }

    private fun clearNotice() {
        noticeJob?.cancel()
        _notice.value = null
    }

    override fun showError(title: String, message: String) { _error.value = ErrorAlert(title, message) }

    override fun requestPermission(permission: String, onResult: (granted: Boolean) -> Unit) {
        if (isGranted(permission)) return onResult(true)
        val host = permissionHost ?: return onResult(false)
        when (pendingPermission) {
            null -> {
                pendingPermission = permission
                pendingPermissionCallbacks += onResult
                host.launch(permission)
            }
            permission -> pendingPermissionCallbacks += onResult // already asking: share the answer
            else -> onResult(false) // one system dialog at a time
        }
    }

    /** The activity's permission launcher result. */
    fun onPermissionResult(granted: Boolean) {
        val callbacks = pendingPermissionCallbacks.toList()
        pendingPermission = null
        pendingPermissionCallbacks.clear()
        callbacks.forEach { it(granted) }
    }

    private fun isGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    /**
     * System back (Android only; iOS has no equivalent). Returns true when consumed:
     * during a session it never ends the performance by accident (✕ does), on Feed or
     * Account it returns to Music. On Music it falls through and the app goes to the background.
     */
    fun handleBack(): Boolean {
        if (services.engine.isRunning.value) {
            showNotice(BACK_DURING_SESSION, 2000)
            return true
        }
        if (_destination.value != Destination.Music) {
            select(Destination.Music)
            return true
        }
        return false
    }

    private fun beginStarting() {
        _startingSession.value = true
        startWatchdog?.cancel()
        // Safety net: never leave the tab bar disabled if an engine start is silently dropped.
        startWatchdog = scope.launch {
            delay(START_TIMEOUT_MS)
            if (!services.engine.isRunning.value) {
                _startingSession.value = false
                pendingOnRunning = null
            }
        }
    }

    private fun endStarting() {
        startWatchdog?.cancel()
        val wasStarting = _startingSession.value
        _startingSession.value = false
        // The start ended without a session (an engine error): nothing is left to wait for.
        if (wasStarting && !services.engine.isRunning.value) pendingOnRunning = null
    }

    companion object {
        private const val TAG = "AppNavigator"
        private const val START_TIMEOUT_MS = 20_000L
        const val ALERT_TITLE = "HandStrudel"
        const val SETUP_UNAVAILABLE = "This setup is unavailable or requires a sound pack you don't own."
        const val CLOSE_SESSION_FIRST = "Close your current session, then open this sound again."
        const val BACK_DURING_SESSION = "Tap ✕ to end the session."
    }
}
