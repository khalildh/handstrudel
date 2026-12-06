package com.handstrudel.ui.social.moderation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.social.moderation.ModerationLogEntry
import com.handstrudel.social.moderation.ModerationLogModel
import com.handstrudel.social.moderation.ModerationService
import com.handstrudel.social.moderation.ModerationText
import com.handstrudel.ui.social.SocialRefreshBox
import com.handstrudel.ui.theme.LocalStudioPalette
import kotlinx.coroutines.launch

/**
 * iOS `ModerationLogView` (`Social/ModerationView.swift`): every moderation action, newest
 * first, in pages of 50 (1.0.2 #119). Owner: growth. Drawn inside `ModerationScreen`'s dialog;
 * the rules are in `ModerationLogModel`.
 */
@Composable
internal fun ColumnScope.ModerationLogScreen(service: ModerationService, onBack: () -> Unit) {
    val p = LocalStudioPalette.current
    val model = remember { ModerationLogModel(service) }
    val state by model.state.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(model) { model.load() }

    ModerationBar(title = ModerationText.AUDIT_LOG, leading = { ModerationBackButton(onBack) })
    SocialRefreshBox(onRefresh = { model.load() }, modifier = Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(20.dp),
        ) {
            item(key = "intro") {
                Column(Modifier.widthIn(max = 650.dp).fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(ModerationText.LOG_INTRO, color = p.muted, fontSize = 15.sp)
                    state.message?.let { Text(it, color = p.muted, fontSize = 17.sp, modifier = Modifier.testTag("moderation-log-message")) }
                }
            }
            // One card around all the rows, like the iOS panel: the first and last rows carry its corners.
            itemsIndexed(state.entries, key = { _, entry -> entry.id }) { index, entry ->
                val more = state.loadsMoreAt(entry)
                // The next page loads when the last row comes on screen (iOS `.task` on the row).
                LaunchedEffect(entry.id, more) { if (more) scope.launch { model.more() } }
                Box(
                    Modifier.widthIn(max = 650.dp).fillMaxWidth()
                        .cardSegment(first = index == 0, last = index == state.entries.lastIndex, surface = p.surface, border = p.border)
                        .padding(horizontal = 16.dp),
                ) { ModerationLogRow(entry) }
            }
        }
    }
}

/**
 * One row of a card that spans lazy rows (the iOS panel around the whole list): the first row
 * carries the top corners, the last the bottom ones, and rows are parted by a hairline inset
 * like the panel's padding. Each row draws the full border, then paints over the edges it
 * shares with its neighbours.
 */
private fun Modifier.cardSegment(first: Boolean, last: Boolean, surface: Color, border: Color): Modifier {
    val shape = RoundedCornerShape(
        topStart = if (first) 21.dp else 0.dp, topEnd = if (first) 21.dp else 0.dp,
        bottomStart = if (last) 21.dp else 0.dp, bottomEnd = if (last) 21.dp else 0.dp,
    )
    return clip(shape)
        .drawWithContent {
            drawContent()
            val line = 1.dp.toPx()
            val inset = 16.dp.toPx()
            if (!first) {
                drawRect(surface, Offset(line, 0f), Size(size.width - 2 * line, line))
                drawRect(border, Offset(inset, 0f), Size(size.width - 2 * inset, line))
            }
            if (!last) drawRect(surface, Offset(line, size.height - line), Size(size.width - 2 * line, line))
        }
        .background(surface)
        .border(1.dp, border, shape)
}

@Composable
private fun ModerationLogRow(entry: ModerationLogEntry) {
    val p = LocalStudioPalette.current
    Column(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("moderation-log-entry").padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(entry.line, color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        entry.note?.let { Text(it, color = p.ink, fontSize = 15.sp) }
        Text(ModerationText.abbreviatedDateTime(entry.createdAtInstant), color = p.muted, fontSize = 12.sp)
    }
}
