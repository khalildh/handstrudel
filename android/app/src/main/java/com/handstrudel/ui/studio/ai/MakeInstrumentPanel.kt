package com.handstrudel.ui.studio.ai

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.ai.GeneratedInstrument
import com.handstrudel.social.instruments.MyInstrument
import com.handstrudel.ui.theme.LocalStudioPalette

// Owner: ai (docs/android-1.0.3-parity.md 1.5 "Panel"). Port of iOS `Views/MakeInstrumentPanel.swift`:
// describe an instrument, play it straight away, refine or regenerate, save it to My
// instruments. Sits over the bottom of the play screen so the wheel stays playable while the
// panel is open. Every decision is in `MakeInstrumentModel`; this file only draws it.

private val PanelShape = RoundedCornerShape(22.dp)
private val FieldShape = RoundedCornerShape(12.dp)
private val Capsule = RoundedCornerShape(50)

/** When the panel's exit animation is over and the stage can remove it. */
internal object PanelExit {
    fun finished(targetVisible: Boolean, currentVisible: Boolean, idle: Boolean): Boolean =
        !targetVisible && !currentVisible && idle
}

/** iOS `MakeInstrumentPanel.body`. [highlightedId] is the id of the wheel instrument on stage. */
@Composable
fun MakeInstrumentPanel(
    model: MakeInstrumentModel,
    myInstruments: List<MyInstrument>,
    highlightedId: String?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by model.state.collectAsState()
    // iOS `.transition(.move(edge: .bottom).combined(with: .opacity))`.
    // The panel's own Close and "Not now" slide it out before [onClose] removes it, so it leaves
    // the way it came. (Closing from the stage's sparkles button removes it at once: the stage
    // owns that toggle.)
    val appear = remember { MutableTransitionState(false).apply { targetState = true } }
    val close: () -> Unit = { appear.targetState = false }
    if (PanelExit.finished(appear.targetState, appear.currentState, appear.isIdle)) {
        LaunchedEffect(Unit) { onClose() }
    }
    AnimatedVisibility(appear, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
        Column(
            modifier.fillMaxWidth().imePadding()
                .clip(PanelShape)
                .background(Color.Black.copy(alpha = 0.82f), PanelShape)
                .border(1.dp, Color.White.copy(alpha = 0.12f), PanelShape)
                .padding(16.dp)
                .testTag("make-instrument-panel"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Header(close)
            when (state.phase) {
                MakeInstrumentPhase.CONSENT -> Consent(onDecline = close, onAccept = model::acceptConsent)
                MakeInstrumentPhase.GENERATING -> Generating()
                MakeInstrumentPhase.RESULT -> state.result?.let { ResultView(model, state, it) }
                MakeInstrumentPhase.PROMPT -> PromptView(model, state, myInstruments, highlightedId)
            }
            state.message?.let { message ->
                Text(
                    message, fontSize = 13.sp, color = Color.White.copy(alpha = 0.85f),
                    modifier = Modifier.testTag("ai-message"),
                )
            }
        }
    }
}

@Composable
private fun Header(onClose: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Filled.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(18.dp))
        Text(
            "Make an instrument", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
            modifier = Modifier.padding(start = 8.dp).weight(1f),
        )
        Box(
            Modifier.size(32.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.12f))
                .clickable(onClick = onClose)
                .testTag("ai-close")
                .clearAndSetSemantics {
                    contentDescription = "Close"; role = Role.Button
                    onClick { onClose(); true }
                },
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Filled.Close, null, tint = Color.White, modifier = Modifier.size(16.dp)) }
    }
}

/** One-time disclosure before any prompt leaves the device. */
@Composable
private fun Consent(onDecline: () -> Unit, onAccept: () -> Unit) {
    val palette = LocalStudioPalette.current
    Column(Modifier.testTag("ai-consent"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Instruments are designed by Claude, an AI model made by Anthropic.",
            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White,
        )
        Text(
            "Only the words you type are sent to Anthropic to design the layout and look. Your camera, microphone and recordings are never sent. Prompts and results are kept with your account to prevent abuse and improve quality. Instruments made this way are labelled “Made with AI”.",
            fontSize = 13.sp, color = Color.White.copy(alpha = 0.8f),
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelButton("Not now", tag = "ai-consent-decline", onClick = onDecline)
            Spacer(Modifier.weight(1f))
            PanelButton("Continue", tag = "ai-consent-accept", prominent = true, tint = palette.mediaAccent, onClick = onAccept)
        }
    }
}

@Composable
private fun Generating() {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag("ai-generating").semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(color = Color.White, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
        Text("Designing your instrument…", fontSize = 15.sp, color = Color.White, modifier = Modifier.padding(start = 10.dp))
    }
}

@Composable
private fun PromptView(model: MakeInstrumentModel, state: MakeInstrumentState, items: List<MyInstrument>, highlightedId: String?) {
    val palette = LocalStudioPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelTextField(
                value = state.prompt, onValueChange = model::setPrompt, placeholder = "Describe your instrument",
                singleLine = false, imeAction = ImeAction.Go, onSubmit = model::make,
                modifier = Modifier.weight(1f).testTag("ai-prompt-field"), padding = 10,
            )
            Spacer(Modifier.size(8.dp))
            IconCircle(
                Icons.Filled.ArrowUpward, label = "Make", tag = "ai-make-button", enabled = state.canMake,
                size = 40, background = palette.mediaAccent, tint = palette.mediaOnAccent, onClick = model::make,
            )
        }
        Chips(model.examples, idPrefix = "ai-example", onTap = model::makeExample)
        if (items.isNotEmpty()) MyInstrumentsRow(items, highlightedId, model::playKept)
    }
}

@Composable
private fun ResultView(model: MakeInstrumentModel, state: MakeInstrumentState, result: GeneratedInstrument) {
    val palette = LocalStudioPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                result.spec.name, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White,
                modifier = Modifier.testTag("ai-result-name"),
            )
            if (result.spec.isAIGenerated) {
                Spacer(Modifier.size(8.dp))
                MadeWithAIBadge()
            }
        }
        result.spec.description?.let { Text(it, fontSize = 13.sp, color = Color.White.copy(alpha = 0.8f)) }
        if (result.isFallback) {
            Text(
                "Couldn't make that one, so here's the closest starting point. Try refining it.",
                fontSize = 13.sp, color = Color.Yellow.copy(alpha = 0.9f), modifier = Modifier.testTag("ai-fallback-note"),
            )
        }
        state.pendingSuggestion?.let { suggestion ->
            PanelButton(
                "Try ${suggestion.summary}", icon = Icons.Filled.MusicNote, tag = "ai-apply-suggestion",
                hint = SUGGESTION_HINT, onClick = model::applySuggestion,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelTextField(
                value = state.refineText, onValueChange = model::setRefineText, placeholder = "Refine: “bigger zones”",
                singleLine = true, imeAction = ImeAction.Send, onSubmit = { model.refine(state.refineText) },
                modifier = Modifier.weight(1f).testTag("ai-refine-field"), padding = 9,
            )
            Spacer(Modifier.size(8.dp))
            IconCircle(
                Icons.Filled.AutoFixHigh, label = "Refine", tag = "ai-refine-button", enabled = state.canRefine,
                size = 36, background = Color.White.copy(alpha = 0.15f), tint = Color.White,
            ) { model.refine(state.refineText) }
        }
        Chips(model.refinements, idPrefix = "ai-refine-chip", onTap = model::refine)
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelButton("Again", icon = Icons.Filled.Refresh, label = "Regenerate", tag = "ai-regenerate", onClick = model::regenerate)
            Spacer(Modifier.size(8.dp))
            PanelButton("New", icon = Icons.Filled.EditNote, tag = "ai-new-prompt", onClick = model::startOver)
            Spacer(Modifier.weight(1f))
            PanelButton(
                if (state.saved) "Saved" else "Save",
                icon = if (state.saved) Icons.Filled.Check else Icons.Filled.Download,
                tag = "ai-save", prominent = true, tint = palette.mediaAccent,
                enabled = state.canSave, onClick = model::save,
            )
        }
    }
}

@Composable
private fun MyInstrumentsRow(items: List<MyInstrument>, highlightedId: String?, onPlay: (MyInstrument) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("My instruments", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White.copy(alpha = 0.7f))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { item ->
                val spec = item.document.spec
                val madeWithAI = item.document.isAIGenerated
                val label = if (madeWithAI) "${spec.name}, made with AI" else spec.name
                Row(
                    Modifier.clip(Capsule)
                        .background(Color.White.copy(alpha = if (highlightedId == spec.id) 0.3f else 0.12f))
                        .clickable { onPlay(item) }
                        .testTag("my-instrument-${spec.id}")
                        .clearAndSetSemantics {
                            contentDescription = label; role = Role.Button
                            onClick { onPlay(item); true }
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (madeWithAI) {
                        Icon(Icons.Filled.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(11.dp))
                        Spacer(Modifier.size(4.dp))
                    }
                    Text(spec.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun Chips(items: List<String>, idPrefix: String, onTap: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items.forEachIndexed { index, item ->
            Text(
                item, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = Color.White,
                modifier = Modifier.clip(Capsule).background(Color.White.copy(alpha = 0.12f))
                    .clickable(role = Role.Button) { onTap(item) }
                    .testTag("$idPrefix-$index")
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            )
        }
    }
}

/** iOS `MadeWithAIBadge`: the "Made with AI" label on generated instruments. */
@Composable
fun MadeWithAIBadge(modifier: Modifier = Modifier) {
    Row(
        modifier.clip(Capsule).background(Color.White.copy(alpha = 0.16f))
            .testTag("ai-made-with-ai").semantics(mergeDescendants = true) {}
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.AutoAwesome, null, tint = Color.White, modifier = Modifier.size(10.dp))
        Spacer(Modifier.size(3.dp))
        Text("Made with AI", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
    }
}

@Composable
private fun PanelTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    singleLine: Boolean,
    imeAction: ImeAction,
    onSubmit: () -> Unit,
    modifier: Modifier,
    padding: Int,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        singleLine = singleLine,
        minLines = 1,
        maxLines = if (singleLine) 1 else 3,
        textStyle = TextStyle(color = Color.White, fontSize = 15.sp),
        cursorBrush = SolidColor(Color.White),
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = KeyboardActions(onGo = { onSubmit() }, onSend = { onSubmit() }),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().clip(FieldShape).background(Color.White.copy(alpha = 0.1f), FieldShape)
                    .padding(padding.dp),
            ) {
                if (value.isEmpty()) Text(placeholder, fontSize = 15.sp, color = Color.White.copy(alpha = 0.45f))
                inner()
            }
        },
    )
}

@Composable
private fun IconCircle(
    icon: ImageVector, label: String, tag: String, enabled: Boolean, size: Int,
    background: Color, tint: Color, onClick: () -> Unit,
) {
    Box(
        Modifier.size(size.dp).alpha(if (enabled) 1f else 0.4f).clip(CircleShape).background(background)
            .clickable(enabled = enabled, onClick = onClick)
            .testTag(tag)
            .clearAndSetSemantics {
                contentDescription = label; role = Role.Button
                if (!enabled) disabled()
                onClick { if (enabled) onClick(); enabled }
            },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp)) }
}

/**
 * iOS `.buttonStyle(.bordered)` / `.borderedProminent` with a `Label`: [label] replaces the
 * spoken text (iOS `accessibilityLabel`), [hint] is read as the action (iOS `accessibilityHint`).
 */
@Composable
private fun PanelButton(
    text: String,
    tag: String,
    icon: ImageVector? = null,
    label: String? = null,
    hint: String? = null,
    prominent: Boolean = false,
    tint: Color = Color.White,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val background = if (prominent) tint else Color.White.copy(alpha = 0.15f)
    val content = if (prominent) LocalStudioPalette.current.mediaOnAccent else Color.White
    Row(
        Modifier.alpha(if (enabled) 1f else 0.4f).clip(RoundedCornerShape(10.dp)).background(background)
            .clickable(enabled = enabled, onClickLabel = hint, role = Role.Button, onClick = onClick)
            .testTag(tag)
            .then(
                if (label != null) Modifier.clearAndSetSemantics {
                    contentDescription = label; role = Role.Button
                    if (!enabled) disabled()
                    onClick(label = hint) { if (enabled) onClick(); enabled }
                } else Modifier
            )
            .padding(PaddingValues(horizontal = 12.dp, vertical = 7.dp)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.let {
            Icon(it, null, tint = content, modifier = Modifier.size(15.dp))
            Spacer(Modifier.size(5.dp))
        }
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = content)
    }
}

/** iOS `accessibilityHint` of "Try <summary>". */
internal const val SUGGESTION_HINT = "Changes your key, scale or tempo. The instrument stays the same."
