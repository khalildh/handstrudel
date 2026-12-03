package com.handstrudel.ui.social.moderation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.moderation.ModerationFilter
import com.handstrudel.social.moderation.ModerationItem
import com.handstrudel.social.moderation.ModerationMedia
import com.handstrudel.social.moderation.ModerationQueueModel
import com.handstrudel.social.moderation.ModerationSort
import com.handstrudel.social.moderation.ModerationText
import com.handstrudel.ui.social.DialogResizesForKeyboard
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.SocialMaterialTheme
import com.handstrudel.ui.social.SocialRefreshBox
import com.handstrudel.ui.social.invite.SegmentedPicker
import com.handstrudel.ui.studio.common.StudioSettingsPanel
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import com.handstrudel.ui.theme.StudioIcons
import kotlinx.coroutines.launch
import java.util.Locale

/** Where the moderation sheet is: iOS pushes the detail and the audit log onto a `NavigationStack`. */
private sealed interface ModerationRoute {
    data object Queue : ModerationRoute
    data class Detail(val item: ModerationItem, val media: ModerationMedia?) : ModerationRoute
    data object Log : ModerationRoute
}

/**
 * iOS `ModerationView` (`Social/ModerationView.swift`): admin-only review of reported posts and
 * comments (Account → Moderation; 1.0.2 #119). Owner: growth. Every action runs through an
 * admin-checked RPC and lands in the audit log; the screen is only reachable from the menu row
 * that `ModerationAccess` shows to moderators, and the database refuses everyone else anyway.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun ModerationScreen(onDismiss: () -> Unit) {
    val growth = GrowthServices.current
    if (growth == null) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }
    val queue = remember { ModerationQueueModel(growth.moderation) }
    val state by queue.state.collectAsState()
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var route by remember { mutableStateOf<ModerationRoute>(ModerationRoute.Queue) }
    // Counts returns to the queue: iOS reloads it each time it comes back on screen.
    var visit by remember { mutableIntStateOf(0) }
    val back: () -> Unit = {
        if (route == ModerationRoute.Queue) {
            onDismiss()
        } else {
            route = ModerationRoute.Queue
            visit++
        }
    }
    // iOS `.task(id: "<filter>-<sort>")`: loads on entry, on return from a pushed screen, and on a
    // new filter or sort. It lives here, not in the queue, so opening an item doesn't cancel it.
    LaunchedEffect(state.filter, state.sort, visit) { queue.reload() }

    Dialog(
        onDismissRequest = back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val p = LocalStudioPalette.current
        val keyboard = DialogResizesForKeyboard()
        SocialMaterialTheme {
            Column(
                Modifier.fillMaxSize().background(p.background)
                    .windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(bottom = keyboard).semantics { testTagsAsResourceId = true },
            ) {
                when (val current = route) {
                    ModerationRoute.Queue -> ModerationQueue(
                        state = state, list = list,
                        onFilter = queue::setFilter, onSort = queue::setSort,
                        onReload = { queue.reload() },
                        onLoadMore = { scope.launch { queue.loadMore() } },
                        onOpen = { item, media -> route = ModerationRoute.Detail(item, media) },
                        onLog = { route = ModerationRoute.Log },
                        onDone = onDismiss,
                    )
                    is ModerationRoute.Detail -> ModerationDetailScreen(
                        service = growth.moderation, item = current.item, media = current.media,
                        // An action keeps running when the moderator leaves the screen (iOS runs it in its own Task).
                        actionScope = growth.social.scope,
                        onChange = { queue.reload() },
                        onBack = back,
                    )
                    ModerationRoute.Log -> ModerationLogScreen(service = growth.moderation, onBack = back)
                }
            }
        }
    }
}

/**
 * The title bar of the three screens: the iOS navigation bar (inline title, 17 pt semibold).
 * The title is centred on the bar when it fits between the buttons, else in the gap between them.
 */
@Composable
internal fun ModerationBar(
    title: String,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit = {},
) {
    val p = LocalStudioPalette.current
    Layout(
        content = {
            Box { leading() }
            Text(
                title, color = p.ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() },
            )
            Box { trailing() }
        },
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 6.dp),
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val lead = measurables[0].measure(loose)
        val trail = measurables[2].measure(loose)
        val width = constraints.maxWidth
        val gap = (width - lead.width - trail.width).coerceAtLeast(0)
        val label = measurables[1].measure(loose.copy(maxWidth = gap))
        val height = maxOf(constraints.minHeight, lead.height, trail.height, label.height)
        layout(width, height) {
            lead.placeRelative(0, (height - lead.height) / 2)
            trail.placeRelative(width - trail.width, (height - trail.height) / 2)
            val centred = width - 2 * maxOf(lead.width, trail.width)
            val x = if (label.width <= centred) (width - label.width) / 2 else lead.width + (gap - label.width) / 2
            label.placeRelative(x, (height - label.height) / 2)
        }
    }
}

/** The back button of a pushed screen: a chevron and the title of the screen it returns to. */
@Composable
internal fun ModerationBackButton(onBack: () -> Unit) {
    val p = LocalStudioPalette.current
    TextButton(onClick = onBack, modifier = Modifier.testTag("moderation-back")) {
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, null, tint = p.accent, modifier = Modifier.size(22.dp))
        Text(ModerationText.TITLE, color = p.accent, fontSize = 17.sp, fontWeight = FontWeight.Normal, maxLines = 1)
    }
}

@Composable
private fun ColumnScope.ModerationQueue(
    state: ModerationQueueModel.State,
    list: LazyListState,
    onFilter: (ModerationFilter) -> Unit,
    onSort: (ModerationSort) -> Unit,
    onReload: suspend () -> Unit,
    onLoadMore: () -> Unit,
    onOpen: (ModerationItem, ModerationMedia?) -> Unit,
    onLog: () -> Unit,
    onDone: () -> Unit,
) {
    val p = LocalStudioPalette.current
    val scope = rememberCoroutineScope()

    ModerationBar(
        title = ModerationText.TITLE,
        leading = {
            TextButton(onClick = onLog, modifier = Modifier.testTag("moderation-log")) {
                Icon(Icons.Outlined.History, null, tint = p.accent, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(ModerationText.AUDIT_LOG, color = p.accent, fontSize = 17.sp, fontWeight = FontWeight.Normal, maxLines = 1)
            }
        },
        trailing = {
            TextButton(onClick = onDone) { Text(ModerationText.DONE, color = p.accent, fontSize = 17.sp, fontWeight = FontWeight.SemiBold) }
        },
    )
    SocialRefreshBox(onRefresh = onReload, modifier = Modifier.weight(1f).fillMaxWidth()) {
        LazyColumn(
            state = list,
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
        ) {
            item(key = "intro") { Box(Modifier.widthIn(max = 650.dp).fillMaxWidth()) { ModerationIntro() } }
            item(key = "controls") {
                Box(Modifier.widthIn(max = 650.dp).fillMaxWidth()) {
                    ModerationControls(state.filter, state.sort, onFilter = onFilter, onSort = onSort)
                }
            }
            val error = state.error
            if (error != null) {
                item(key = "error") {
                    StudioSettingsPanel(Modifier.widthIn(max = 650.dp)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(error, color = p.ink, fontSize = 15.sp)
                            ProfileActionButton(ModerationText.TRY_AGAIN, onClick = { scope.launch { onReload() } }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
            } else if (state.showsEmpty) {
                item(key = "empty") {
                    StudioSettingsPanel(Modifier.widthIn(max = 650.dp)) {
                        Column(
                            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.testTag("moderation-empty").padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(ModerationText.emptyTitle(state.filter), color = p.ink, fontSize = 20.sp, fontFamily = StudioFonts.Serif)
                            Text(ModerationText.emptyBody(state.filter), color = p.muted, fontSize = 15.sp)
                        }
                    }
                }
            }
            items(state.items, key = { it.id }) { item ->
                val more = state.loadsMoreAt(item)
                // The next page loads when the last row comes on screen (iOS `.task` on the row).
                LaunchedEffect(item.id, more) { if (more) onLoadMore() }
                ModerationRow(
                    item = item, thumbUrl = state.thumbUrl(item),
                    modifier = Modifier.widthIn(max = 650.dp),
                    onClick = { onOpen(item, state.media[item.videoId]) },
                )
            }
            if (state.loading) {
                item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = p.accent, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ModerationIntro() {
    val p = LocalStudioPalette.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            Icon(Icons.Outlined.Shield, null, tint = p.accent, modifier = Modifier.size(12.dp))
            Text(
                ModerationText.EYEBROW, color = p.accent, fontFamily = StudioFonts.Mono, fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp, letterSpacing = 1.35.sp,
            )
        }
        Text(
            ModerationText.HEADING, color = p.ink, fontSize = 34.sp, lineHeight = 40.sp, fontFamily = StudioFonts.Serif,
            modifier = Modifier.semantics { heading() },
        )
        Text(ModerationText.INTRO, color = p.muted, fontSize = 15.sp)
    }
}

@Composable
private fun ModerationControls(
    filter: ModerationFilter,
    sort: ModerationSort,
    onFilter: (ModerationFilter) -> Unit,
    onSort: (ModerationSort) -> Unit,
) {
    val p = LocalStudioPalette.current
    var menu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        SegmentedPicker(
            options = ModerationFilter.entries, selected = filter, title = { it.title }, onSelect = onFilter,
            modifier = Modifier.weight(1f).testTag("moderation-filter"),
        )
        Box {
            Box(
                Modifier.size(width = 44.dp, height = 32.dp).clip(CircleShape).background(p.surface).border(1.dp, p.border, CircleShape)
                    .clickable(role = Role.Button) { menu = true }
                    .semantics { contentDescription = sort.label }
                    .testTag("moderation-sort"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(StudioIcons.ArrowUpArrowDown, null, tint = p.accent, modifier = Modifier.size(18.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                for (option in ModerationSort.entries) {
                    DropdownMenuItem(
                        text = { Text(option.title) },
                        // The menu's picker ticks the current choice, like iOS.
                        trailingIcon = { if (option == sort) Icon(StudioIcons.Checkmark, null, modifier = Modifier.size(18.dp)) },
                        onClick = { menu = false; onSort(option) },
                        modifier = Modifier.testTag("moderation-sort-${option.raw}"),
                    )
                }
            }
        }
    }
}

@Composable
private fun ModerationRow(item: ModerationItem, thumbUrl: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = LocalStudioPalette.current
    StudioSettingsPanel(modifier) {
        Row(
            // One element that opens the detail, like the iOS row (`children: .combine` inside a NavigationLink).
            Modifier.fillMaxWidth().testTag("moderation-item-${item.targetId.toString().lowercase(Locale.ROOT)}")
                .clickable(role = Role.Button, onClick = onClick).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ModerationThumb(thumbUrl, Modifier.size(width = 64.dp, height = 86.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.kindLabel, color = p.accent, fontFamily = StudioFonts.Mono, fontWeight = FontWeight.SemiBold, fontSize = 11.sp)
                    ModerationStateChip(item.state)
                }
                Text(
                    item.bodyText, color = if (item.body.isEmpty()) p.muted else p.ink, fontSize = 15.sp,
                    maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Text(item.authorLine, color = p.ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(item.reportSummary, color = p.muted, fontSize = 12.sp)
            }
            Icon(StudioIcons.ChevronRight, null, tint = p.muted, modifier = Modifier.padding(top = 2.dp).size(12.dp))
        }
    }
}

/** The post's thumbnail, or a crossed eye when it can't be shown (hidden and no signed URL, or it failed). */
@Composable
internal fun ModerationThumb(url: String?, modifier: Modifier = Modifier) {
    val p = LocalStudioPalette.current
    val shape = RoundedCornerShape(10.dp)
    var loading by remember(url) { mutableStateOf(url != null) }
    var failed by remember(url) { mutableStateOf(false) }
    Box(modifier.clip(shape).background(p.background).border(1.dp, p.border, shape), contentAlignment = Alignment.Center) {
        if (url != null && !failed) {
            AsyncImage(
                model = url, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                onLoading = { loading = true }, onSuccess = { loading = false }, onError = { loading = false; failed = true },
            )
            if (loading) CircularProgressIndicator(color = p.muted, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        } else {
            Icon(Icons.Outlined.VisibilityOff, null, tint = p.muted, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
internal fun ModerationStateChip(state: ModerationItem.State) {
    val p = LocalStudioPalette.current
    Text(
        state.title, color = if (state.isHidden) p.onAccent else p.ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
        modifier = Modifier.clip(CircleShape).background(if (state.isHidden) p.accent else p.background)
            .border(1.dp, p.border, CircleShape).padding(horizontal = 7.dp, vertical = 2.dp),
    )
}
