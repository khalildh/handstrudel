package com.handstrudel.ui.social.invite

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.WavingHand
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.Funnel
import com.handstrudel.app.shareText
import com.handstrudel.social.SocialConfig
import com.handstrudel.social.data.ProfileImageStore
import com.handstrudel.social.invite.GrowthServices
import com.handstrudel.social.invite.IntroPerson
import com.handstrudel.social.invite.IntroStats
import com.handstrudel.social.invite.InviteSummary
import com.handstrudel.social.invite.InviteText
import com.handstrudel.ui.social.ProfileActionButton
import com.handstrudel.ui.social.ProfileImage
import com.handstrudel.ui.social.feed.PerformanceStart
import com.handstrudel.ui.social.feed.PublicCreatorScreen
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import com.handstrudel.ui.theme.StudioIcons
import java.util.UUID

/**
 * iOS `InviteFriendsCard` (`Social/InviteRewards.swift`): the profile card with your invite
 * link, your intro tally and badge, and who joined through you (1.0.2 #113). Owner: growth.
 *
 * Shows nothing until the summary has loaded. [onStart] starts a sound or Play Along picked
 * from a profile opened here (the caller closes its own sheets and navigates).
 */
@Composable
fun InviteFriendsCard(onStart: (PerformanceStart) -> Unit, modifier: Modifier = Modifier) {
    val invites = GrowthServices.current?.invites ?: return
    val p = LocalStudioPalette.current
    val context = LocalContext.current
    val summary by invites.summary.collectAsState()
    val introducer by invites.introducer.collectAsState()
    val stats by invites.stats.collectAsState()
    val intros by invites.intros.collectAsState()
    var opened by remember { mutableStateOf<UUID?>(null) }
    var showAll by rememberSaveable { mutableStateOf(false) }

    // Fresh tally each time Profile shows (iOS `.task` on the card; here it also runs before the
    // first summary arrives, which iOS gets from the root's account change).
    LaunchedEffect(Unit) { invites.loadSummary() }

    val current = summary ?: return
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.fillMaxWidth().clip(shape).background(p.surface).border(1.dp, p.border, shape).padding(14.dp).testTag("invite-card"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val by = introducer
        val name = by?.username
        if (by != null && name != null) {
            Row(
                // iOS `accessibilityHint`: read after the label.
                Modifier.clickable { opened = by.userId }
                    .semantics { stateDescription = InviteText.introducedByHint(name) }.testTag("invite-introduced-by"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.WavingHand, null, tint = p.muted, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(6.dp))
                Text(InviteText.introducedBy(name), color = p.muted, fontSize = 13.sp)
            }
        }
        InviteSection(current, onShare = {
            Funnel.inviteLinkShared()
            // One string with the link inside, so Copy and every share target keep the URL.
            shareText(context, current.shareText)
        })
        val tally = stats
        if (tally != null && tally.intros > 0) {
            Tracker(tally, intros, showAll, onShowAll = { showAll = true }, onOpen = { opened = it })
        }
    }

    opened?.let { id ->
        PublicCreatorScreen(
            creatorId = id,
            onDismiss = { opened = null },
            onFollowChange = {},
            onStart = { start -> opened = null; onStart(start) },
        )
    }
}

@Composable
private fun InviteSection(summary: InviteSummary, onShare: () -> Unit) {
    val p = LocalStudioPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.Top) {
            Icon(Icons.Outlined.CardGiftcard, null, tint = p.accent, modifier = Modifier.padding(top = 2.dp).size(20.dp))
            Spacer(Modifier.width(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(summary.headline, color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, lineHeight = 22.sp)
                Text(summary.body, color = p.muted, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ProfileActionButton(
                InviteText.INVITE_BUTTON, onClick = onShare, icon = StudioIcons.SquareAndArrowUp,
                modifier = Modifier.testTag("invite-share"),
            )
            Spacer(Modifier.width(10.dp))
            SelectionContainer(Modifier.semantics { contentDescription = summary.spokenCode }.testTag("invite-code")) {
                Text(summary.code, color = p.muted, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
            }
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun Tracker(stats: IntroStats, intros: List<IntroPerson>, showAll: Boolean, onShowAll: () -> Unit, onOpen: (UUID) -> Unit) {
    val p = LocalStudioPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        HorizontalDivider(color = p.border)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stats.headline, color = p.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).testTag("intro-count"),
            )
            stats.badgeText?.let { IntroBadgeChip(it) }
        }
        stats.nextMilestoneText?.let { Text(it, color = p.muted, fontSize = 13.sp) }
        val people = if (showAll) intros else intros.take(VISIBLE_INTROS)
        for (person in people) {
            PersonRow(person, onOpen = { onOpen(person.id) })
        }
        if (intros.size > VISIBLE_INTROS && !showAll) {
            Text(
                InviteText.showAll(intros.size), color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onShowAll).padding(vertical = 6.dp).testTag("intro-show-all"),
            )
        }
        Text(InviteText.INTROS_FOOTNOTE, color = p.muted, fontSize = 12.sp, lineHeight = 16.sp)
    }
}

private const val VISIBLE_INTROS = 5

@Composable
private fun PersonRow(person: IntroPerson, onOpen: () -> Unit) {
    val p = LocalStudioPalette.current
    val canOpen = person.username != null
    Row(
        // The tag goes first: semantics set after `clearAndSetSemantics` on the same node are dropped.
        Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("intro-person")
            .then(if (canOpen) Modifier.clickable(role = Role.Button, onClick = onOpen) else Modifier)
            // One element, like iOS `.accessibilityElement(children: .combine)`.
            .clearAndSetSemantics { contentDescription = "${person.handle}, ${person.status}" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(34.dp).clip(CircleShape).background(p.background), contentAlignment = Alignment.Center) {
            Text(person.initial, color = p.accent, fontSize = 13.sp, fontFamily = StudioFonts.Serif)
            val key = person.avatarKey
            if (!key.isNullOrEmpty()) {
                ProfileImage(ProfileImageStore.Resource(SocialConfig.mediaUrl(key), ProfileImageStore.Kind.AVATAR), Modifier.size(34.dp))
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(person.handle, color = p.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(person.status, color = if (person.postedFirstTake) p.accent else p.muted, fontSize = 12.sp)
        }
        if (canOpen) Icon(StudioIcons.ChevronRight, null, tint = p.muted, modifier = Modifier.size(12.dp))
    }
}
