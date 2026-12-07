package com.handstrudel.ui.aisong

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.handstrudel.R
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.handstrudel.aisong.AISongChoice
import com.handstrudel.aisong.AISongCreateRunner
import com.handstrudel.aisong.AISongEligibility
import com.handstrudel.aisong.AISongException
import com.handstrudel.aisong.AISongFlow
import com.handstrudel.aisong.AISongPlusGate
import com.handstrudel.aisong.AISongServices
import com.handstrudel.aisong.AISongSourceAudio
import com.handstrudel.aisong.AISongStatus
import com.handstrudel.aisong.AISongStyleRule
import com.handstrudel.aisong.AISongTapRunner
import com.handstrudel.aisong.AISongText
import com.handstrudel.capture.drafts.RecordingDraft
import com.handstrudel.capture.drafts.RecordingDrafts
import com.handstrudel.push.Push
import com.handstrudel.social.SocialEntryPoints
import com.handstrudel.ui.store.StoreEntryPoints
import com.handstrudel.ui.studio.common.PickerCategoryChip
import com.handstrudel.ui.studio.common.StudioActionButton
import com.handstrudel.ui.studio.common.StudioSheet
import com.handstrudel.ui.theme.IosBorderedButton
import com.handstrudel.ui.theme.IosSwitch
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * "Make an AI song" in the draft editor (docs/ai-songs.md 2.3 item 1, 2.5). Renders nothing
 * unless the create rule held when the editor appeared. Owns its sheets: sign-in, the alert and
 * the one flow sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AISongDraftButton(
    draft: RecordingDraft,
    drafts: RecordingDrafts,
    outputSeconds: Double?,
    busy: Boolean,
    onWillPresent: () -> Unit,
) {
    val holder = AISongServices.current ?: return
    val center = holder.center
    // 2.2 "No pop-in while editing": the create rule is read once, when the editor appears.
    val latched = remember { center.latchCreateRule() }
    LaunchedEffect(Unit) { center.editorOpened() }
    if (!latched) return

    val palette = LocalStudioPalette.current
    val scope = rememberCoroutineScope()
    val status by center.status.collectAsState()
    val storeState by holder.services.store.state.collectAsState()
    var alert by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf<AISongFlow.Page?>(null) }
    var signIn by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var tapping by remember { mutableStateOf<Job?>(null) }

    val inProgress = status?.activeJob?.sourceId == draft.id
    @Suppress("UNUSED_VARIABLE") val storeRead = storeState // recompose on purchases
    // 2.3: "1 free AI song" while one is left, the PLUS capsule once it is used (15.14), as iOS.
    val badge = AISongPlusGate.badge(status, holder.services.store.hasPlusFeatures)

    fun tap() {
        if (tapping != null || outputSeconds == null) return
        tapping = scope.launch {
            try {
                onWillPresent()
                val hasAudio = AISongSourceAudio.hasAudioTrack(drafts, draft)
                val runner = AISongTapRunner(
                    status = { center.status.value },
                    eligibility = { source -> AISongEligibility.evaluate(draft, hasAudio, outputSeconds, source) },
                    signedIn = { holder.auth.isSignedIn },
                    needsProfileSetup = { holder.auth.needsProfileSetup },
                    presentSignIn = {
                        val closed = CompletableDeferred<Unit>()
                        signIn = closed
                        closed.await()
                        holder.auth.awaitRestored()
                    },
                    refresh = { center.refresh() },
                    hasPlus = { holder.services.store.hasPlusFeatures },
                )
                when (val step = runner.run(draft.id)) {
                    is AISongFlow.Step.Alert -> alert = step.message
                    is AISongFlow.Step.Sheet -> page = step.page
                    else -> Unit
                }
            } finally {
                tapping = null
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        IosBorderedButton(
            onClick = ::tap,
            enabled = !busy && outputSeconds != null && tapping == null,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("draft-ai-song"),
        ) { ink ->
            // The badge wraps under the title when both do not fit (large text), instead of squeezing it.
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(Modifier.align(Alignment.CenterVertically), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.AutoAwesome, null, tint = ink, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (inProgress) AISongText.BUTTON_IN_PROGRESS else AISongText.BUTTON, color = ink, fontSize = 17.sp)
                }
                when (badge) {
                    is AISongPlusGate.Badge.Free -> FreeCapsule(badge.remaining, Modifier.align(Alignment.CenterVertically))
                    AISongPlusGate.Badge.Plus -> PlusCapsule(Modifier.align(Alignment.CenterVertically))
                    null -> Unit
                }
            }
        }
        Text(
            (status?.copy ?: com.handstrudel.aisong.AISongCopy()).buttonNote,
            fontSize = 12.sp, color = palette.muted,
        )
    }

    alert?.let { AISongAlert(it) { alert = null } }
    signIn?.let { waiting ->
        SocialEntryPoints.SignInSheet(onDismiss = {
            signIn = null
            waiting.complete(Unit)
        })
    }
    page?.let { start ->
        AISongFlowSheet(
            start = start,
            draft = draft,
            drafts = drafts,
            outputSeconds = outputSeconds,
            onDismiss = { page = null },
        )
    }
}

/**
 * The one flow sheet (2.5): consent, HandStrudel+, create and the job screen are its pages. It
 * is presented once and changes its page; each presentation gets its own request id (4.11).
 */
@Composable
internal fun AISongFlowSheet(
    start: AISongFlow.Page,
    draft: RecordingDraft?,
    drafts: RecordingDrafts?,
    outputSeconds: Double?,
    onDismiss: () -> Unit,
) {
    val holder = AISongServices.current ?: return
    var page by remember { mutableStateOf(start) }
    var running by remember { mutableStateOf(false) }
    val cancel = remember { CancelBox() }
    var privacy by remember { mutableStateOf(false) }
    // The HandStrudel+ page came from `create` answering PLUS_REQUIRED: it also announces
    // "You've used your free AI song." (2.7, as iOS).
    var plusFromCreate by remember { mutableStateOf(false) }
    val title = when (page) {
        is AISongFlow.Page.Create -> AISongText.CREATE_TITLE
        is AISongFlow.Page.Job -> AISongText.FEATURE
        is AISongFlow.Page.Plus -> AISongText.FEATURE
        else -> AISongText.ALERT_TITLE
    }
    val isCreate = page is AISongFlow.Page.Create
    StudioSheet(
        title = title,
        onDismiss = { if (!running) onDismiss() },
        // While the create page works the sheet cannot be swiped away (iOS interactiveDismissDisabled):
        // a hidden but composed sheet would keep its window over the editor and take every touch.
        canDismiss = { !running },
        // Back acts as the page's Cancel while preparing or uploading, is ignored while starting
        // (2.9: no cancel then), and otherwise closes the sheet.
        onBack = { cancel.onCancel?.invoke() == true || running },
        leadingAction = if (isCreate) AISongText.CANCEL to { if (cancel.onCancel?.invoke() != true) onDismiss() } else null,
        trailingAction = if (isCreate) null else AISongText.DONE to onDismiss,
        trailingTag = "ai-song-done",
    ) {
        when (val current = page) {
            is AISongFlow.Page.ActiveElsewhere -> AISongPage(tag = "ai-song-active-elsewhere") {
                BodyText(AISongText.ACTIVE_ELSEWHERE)
                StudioActionButton(Modifier.testTag("ai-song-see-active"), onClick = { page = AISongFlow.Page.Job(current.jobId) }) {
                    ActionLabel(AISongText.SEE_IT)
                }
                TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(AISongText.CLOSE, color = LocalStudioPalette.current.accent)
                }
            }
            is AISongFlow.Page.Consent -> ConsentPage(onNext = { page = it }, onDecline = onDismiss)
            is AISongFlow.Page.Plus -> PlusPage(fromCreate = plusFromCreate, onNext = { page = AISongFlow.Page.Create }, onDecline = onDismiss)
            is AISongFlow.Page.Create -> if (draft != null && drafts != null) {
                CreatePage(
                    draft = draft, drafts = drafts, outputSeconds = outputSeconds,
                    onRunning = { running = it },
                    cancel = cancel,
                    onStarted = { page = AISongFlow.Page.Job(it) },
                    onConsent = { page = AISongFlow.Page.Consent },
                    onPlus = { plusFromCreate = true; page = AISongFlow.Page.Plus },
                    onPrivacy = { privacy = true },
                    onClose = onDismiss,
                )
            }
            is AISongFlow.Page.Job -> AISongJobContent(jobId = current.jobId, onClose = onDismiss)
        }
    }
    if (privacy) AISongPrivacyScreen(onDismiss = { privacy = false })
}

/** Lets the sheet's Cancel reach the create page's work; true when the page handled it. */
internal class CancelBox {
    var onCancel: (() -> Boolean)? = null
}

@Composable
internal fun ActionLabel(text: String) {
    val palette = LocalStudioPalette.current
    Text(text, color = palette.onAccent, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.fillMaxWidth(),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center)
}

/** The first-use disclosure (2.6). Nothing is sent until the agree button is pressed. */
@Composable
private fun ConsentPage(onNext: (AISongFlow.Page) -> Unit, onDecline: () -> Unit) {
    val holder = AISongServices.current ?: return
    val center = holder.center
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by center.status.collectAsState()
    val consent = status?.consent ?: return
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val palette = LocalStudioPalette.current
    AISongPage(tag = "ai-song-consent") {
        Text(consent.title, color = palette.ink, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        consent.body.forEach { BodyText(it) }
        consent.links.filter { it.isOpenable }.forEach { link -> AISongBrowserLink(link.label) { openHttps(context, link.url) } }
        error?.let { AnnouncedText(it, error = true) }
        StudioActionButton(Modifier.testTag("ai-song-consent-agree"), enabled = !saving, onClick = {
            saving = true
            error = null
            scope.launch {
                try {
                    holder.center.service.acceptTerms(consent.version)
                    val fresh = center.refresh() ?: center.status.value
                    if (fresh == null) {
                        error = AISongText.CONSENT_SAVE_FAILED
                    } else {
                        onNext(AISongFlow.afterConsent(fresh, holder.services.store.hasPlusFeatures, consentAccepted = true))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: AISongException) {
                    if (e.code == "CONSENT_VERSION") center.refresh() else error = AISongText.CONSENT_SAVE_FAILED
                } finally {
                    saving = false
                }
            }
        }) { ActionLabel(consent.agree) }
        TextButton(onClick = onDecline, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("ai-song-consent-decline")) {
            Text(AISongText.NOT_NOW, color = palette.accent, fontSize = 17.sp)
        }
    }
}

/**
 * The HandStrudel+ page (2.7), only when `requires_plus`, no free AI song is left and the device
 * has no HandStrudel+ ([AISongPlusGate.Gate.PlusNeeded]). "You've used your free AI song.
 * HandStrudel+ includes {limit} AI songs a month." only when the server said so
 * ([AISongPlusGate.saysFreeUsed]); otherwise `copy.plus_note` alone. [fromCreate]: `create`
 * answered PLUS_REQUIRED, so entering the page also announces "You've used your free AI song."
 */
@Composable
private fun PlusPage(fromCreate: Boolean, onNext: () -> Unit, onDecline: () -> Unit) {
    val holder = AISongServices.current ?: return
    val status by holder.center.status.collectAsState()
    val store by holder.services.store.state.collectAsState()
    var storeOpen by remember { mutableStateOf(false) }
    val palette = LocalStudioPalette.current
    LaunchedEffect(store) {
        if (holder.services.store.hasPlusFeatures) {
            storeOpen = false
            onNext()
        }
    }
    AISongPage(tag = "ai-song-plus") {
        val pageTitle = stringResource(R.string.ai_song_plus_title)
        val freeUsed = stringResource(R.string.ai_song_free_used)
        AISongPageTitle(pageTitle, announcement = if (fromCreate) "$pageTitle. $freeUsed" else pageTitle)
        val plusNote = (status?.copy ?: com.handstrudel.aisong.AISongCopy()).plusNote(status?.allowance?.limit)
        if (AISongPlusGate.saysFreeUsed(status)) {
            BodyText(
                stringResource(R.string.ai_song_plus_free_used, AISongPlusGate.memberLimit(status)),
                Modifier.testTag("ai-song-plus-free-used"),
            )
            SecondaryText(plusNote, Modifier.testTag("ai-song-plus-note"))
        } else {
            BodyText(plusNote, Modifier.testTag("ai-song-plus-note"))
        }
        StudioActionButton(Modifier.testTag("ai-song-plus-open"), onClick = { storeOpen = true }) {
            ActionLabel(stringResource(R.string.ai_song_plus_open))
        }
        TextButton(onClick = onDecline, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("ai-song-plus-decline")) {
            Text(AISongText.NOT_NOW, color = palette.accent, fontSize = 17.sp)
        }
    }
    if (storeOpen) StoreEntryPoints.PlusStore(onDismiss = { storeOpen = false })
}

/** The create page (2.8) and submitting (2.9). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreatePage(
    draft: RecordingDraft,
    drafts: RecordingDrafts,
    outputSeconds: Double?,
    onRunning: (Boolean) -> Unit,
    cancel: CancelBox,
    onStarted: (UUID) -> Unit,
    onConsent: () -> Unit,
    onPlus: () -> Unit,
    onPrivacy: () -> Unit,
    onClose: () -> Unit,
) {
    val holder = AISongServices.current ?: return
    val center = holder.center
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val palette = LocalStudioPalette.current
    val status by center.status.collectAsState()
    @Suppress("UNUSED_VARIABLE") val storeRead = holder.services.store.state.collectAsState().value // recompose on purchases
    val current: AISongStatus = status ?: return
    val account = center.accountId.collectAsState().value ?: return
    val style = current.style ?: return
    val copy = current.copy

    var preset by remember { mutableStateOf<String?>(null) }
    var ownSelected by remember { mutableStateOf(false) }
    var ownText by remember { mutableStateOf("") }
    var vocals by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf<AISongCreateRunner.Phase?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var plusIssue by remember { mutableStateOf(false) }
    var storeOpen by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    var backgrounded by remember { mutableStateOf(false) }
    var signIn by remember { mutableStateOf(false) }

    val runner = remember(account) {
        AISongCreateRunner(
            service = center.service,
            accountId = account,
            build = com.handstrudel.BuildConfig.VERSION_CODE,
            region = AISongServices.region(),
            sourceId = draft.id,
            export = { format -> AISongSourceAudio.export(context, drafts, draft, format) },
            refreshStatus = { center.refresh() },
        )
    }
    DisposableEffect(runner) { onDispose { runner.close() } }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP && phase != null) backgrounded = true }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val ownValid = ownSelected && AISongStyleRule.validate(ownText, style.textMin, style.textMax) != null
    val canSubmit = phase == null && (preset != null || ownValid)

    fun choice() = AISongChoice(
        preset = if (ownSelected) null else preset,
        text = if (ownSelected) AISongStyleRule.validate(ownText, style.textMin, style.textMax) else null,
        instrumental = !(current.vocals && vocals),
    )

    fun submit() {
        // `phase` is set only once the launched coroutine runs; `job` is set right here, so a
        // second tap before that dispatch cannot start a second attempt.
        if (!canSubmit || job != null) return
        message = null
        plusIssue = false
        backgrounded = false
        onRunning(true)
        job = scope.launch {
            try {
                val outcome = runner.run(current, choice(), onPhase = { phase = it; progress = null }, onProgress = { progress = it })
                when (outcome) {
                    is AISongCreateRunner.Outcome.Started -> {
                        center.refreshInBackground()
                        Push.registrar.askAfterMilestone()
                        onStarted(outcome.job.id)
                    }
                    is AISongCreateRunner.Outcome.JobFailed -> message = outcome.message
                    is AISongCreateRunner.Outcome.Error -> {
                        val code = outcome.code
                        if (code != null && code in AISongText.REFRESH_CODES) center.refreshInBackground()
                        when (code) {
                            "CONSENT_REQUIRED" -> { center.refresh(); onConsent() }
                            "SIGNED_OUT", "PROFILE_REQUIRED" -> signIn = true
                            "PLUS_REQUIRED" -> when (AISongPlusGate.onPlusRequired(holder.services.store.hasPlusFeatures)) {
                                AISongPlusGate.PlusRequired.NOT_LINKED -> { plusIssue = true; message = AISongText.PLUS_NOT_LINKED }
                                // The free AI song was used meanwhile (another device): the fresh
                                // status says so, and the HandStrudel+ page follows (2.7).
                                AISongPlusGate.PlusRequired.SHOW_PLUS_PAGE -> { center.refresh(); onPlus() }
                            }
                            else -> message = if (backgrounded && phase == AISongCreateRunner.Phase.PREPARING && outcome.message == AISongText.EXPORT_FAILED) {
                                AISongText.PREPARING_INTERRUPTED
                            } else {
                                outcome.message ?: AISongText.GENERIC
                            }
                        }
                    }
                }
            } finally {
                phase = null
                progress = null
                job = null
                onRunning(false)
            }
        }
    }

    // Cancel stays available while preparing and uploading (2.9); not while starting.
    SideEffect {
        cancel.onCancel = {
            when (phase) {
                null -> false
                AISongCreateRunner.Phase.PREPARING, AISongCreateRunner.Phase.UPLOADING -> {
                    job?.cancel()
                    // Drop the request id now; close the reservation in the holder's scope, which
                    // outlives this page (a second Cancel dismisses the sheet straight away).
                    runner.cancel()?.let { created -> holder.social.scope.launch { runner.abandon(created) } }
                    true
                }
                AISongCreateRunner.Phase.STARTING -> true
            }
        }
    }
    DisposableEffect(cancel) { onDispose { cancel.onCancel = null } }

    AISongPage(tag = "ai-song-create") {
        val take = draft.displayTitle + (AISongText.duration(outputSeconds)?.let { " · $it" } ?: "")
        SecondaryText(take)

        Text(AISongText.STYLE_SECTION, color = palette.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            style.presets.forEach { p ->
                val selected = !ownSelected && preset == p.id
                PickerCategoryChip(
                    p.label, selected,
                    Modifier.testTag("ai-song-style-${p.id}").semantics { this.selected = selected; role = Role.RadioButton },
                ) { if (phase == null) { preset = p.id; ownSelected = false; runner.choiceChanged() } }
            }
            PickerCategoryChip(
                AISongText.STYLE_OWN, ownSelected,
                Modifier.testTag("ai-song-style-custom").semantics { selected = ownSelected; role = Role.RadioButton },
            ) { if (phase == null) { ownSelected = true; runner.choiceChanged() } }
        }
        if (ownSelected) {
            val count = AISongStyleRule.codePointCount(ownText)
            OutlinedTextField(
                value = ownText,
                onValueChange = { ownText = AISongStyleRule.clampInput(it, style.textMax); runner.choiceChanged() },
                enabled = phase == null,
                singleLine = true,
                placeholder = { Text(AISongText.STYLE_PLACEHOLDER) },
                label = { Text(AISongText.STYLE_FIELD_LABEL) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().testTag("ai-song-style-text"),
            )
            Text(
                AISongText.counter(count, style.textMax), fontSize = 13.sp, color = palette.muted,
                modifier = Modifier.semantics { contentDescription = AISongText.counterDescription(count, style.textMax) },
            )
            val showsInvalid = ownText.isNotBlank() && !ownValid
            SecondaryText(if (showsInvalid) AISongStyleRule.INVALID_HINT else AISongText.STYLE_HINT)
        }

        if (current.vocals) {
            Text(AISongText.VOCALS_SECTION, color = palette.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics(mergeDescendants = true) {
                    stateDescription = if (vocals) "On" else "Off"
                    contentDescription = "${AISongText.VOCALS_TOGGLE}. ${copy.vocalsNote}"
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BodyText(AISongText.VOCALS_TOGGLE, Modifier.weight(1f))
                IosSwitch(
                    checked = vocals,
                    onCheckedChange = { vocals = it; runner.choiceChanged() },
                    enabled = phase == null,
                    modifier = Modifier.testTag("ai-song-vocals-toggle"),
                )
            }
            SecondaryText(copy.vocalsNote)
        }

        SecondaryText(copy.createNote)
        AllowanceOrFreeLine(current, hasPlus = holder.services.store.hasPlusFeatures)
        SecondaryText(copy.sendNote)

        when (phase) {
            AISongCreateRunner.Phase.PREPARING -> SpinnerLine(AISongText.PREPARING)
            AISongCreateRunner.Phase.UPLOADING -> {
                val p = progress
                if (p == null) SpinnerLine(AISongText.UPLOADING) else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    AnnouncedText(AISongText.UPLOADING)
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(), color = palette.accent)
                }
            }
            AISongCreateRunner.Phase.STARTING -> SpinnerLine(AISongText.STARTING)
            null -> StudioActionButton(Modifier.testTag("ai-song-create"), enabled = canSubmit, onClick = ::submit) {
                ActionLabel(AISongText.CREATE_BUTTON)
            }
        }
        message?.let { AnnouncedText(it, Modifier.testTag("ai-song-create-message"), error = true) }
        if (plusIssue) {
            IosBorderedButton(onClick = { storeOpen = true }, modifier = Modifier.heightIn(min = 48.dp)) { ink ->
                Text(stringResource(R.string.ai_song_plus_open), color = ink, fontSize = 17.sp)
            }
        }

        SecondaryText(copy.buttonNote)
        TextButton(onClick = onPrivacy, modifier = Modifier.heightIn(min = 48.dp).testTag("ai-song-privacy")) {
            Text(AISongText.PRIVACY, color = palette.accent, fontSize = 15.sp)
        }
    }
    if (storeOpen) StoreEntryPoints.PlusStore(onDismiss = { storeOpen = false })
    if (signIn) {
        SocialEntryPoints.SignInSheet(onDismiss = {
            signIn = false
            if (holder.auth.isSignedIn && !holder.auth.needsProfileSetup) submit() // retry once
            else onClose()
        })
    }
}
