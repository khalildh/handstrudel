package com.handstrudel.ui.store

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.handstrudel.app.Funnel
import com.handstrudel.app.LocalAppServices
import com.handstrudel.remote.RemoteKeys
import com.handstrudel.store.ProductIds
import com.handstrudel.store.PurchaseResult
import com.handstrudel.store.StoreCopy
import com.handstrudel.store.StoreGate
import com.handstrudel.store.StoreOffer
import com.handstrudel.store.StoreProduct
import com.handstrudel.ui.theme.LocalStudioPalette
import com.handstrudel.ui.theme.StudioFonts
import com.handstrudel.ui.theme.StudioIcons
import com.handstrudel.ui.theme.StudioPalette
import kotlinx.coroutines.launch

/**
 * The one place HandStrudel sells anything (iOS `Views/StoreView.swift`): Pro (one-time, all the
 * music) and HandStrudel+ (monthly or yearly: everything in Pro plus camera filters and hand
 * themes). Opened from the bag icon, and from any locked item with that item's [highlight]
 * offer, a [headline] about it, and [unlocks] — the item's pack id — so the sheet closes itself
 * once the item is unlocked.
 *
 * With no RevenueCat key (debug and CI builds) the screen says why nothing can be bought and
 * every buy button is disabled, like an iOS test build.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StoreScreen(
    onDismiss: () -> Unit,
    store: StoreGate = LocalAppServices.current.store,
    highlight: StoreOffer? = null,
    headline: String = StorePresentation.DEFAULT_HEADLINE,
    detail: String = StorePresentation.DEFAULT_DETAIL,
    unlocks: String? = null,
) {
    val palette = LocalStudioPalette.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    ModalBottomSheet(
        modifier = Modifier.statusBarsPadding(),
        onDismissRequest = { dismiss() },
        sheetState = sheetState,
        containerColor = palette.background,
        contentColor = palette.ink,
        // The content draws the grabber itself, over its glow.
        dragHandle = null,
    ) {
        StoreContent(
            store = store,
            presentation = StorePresentation(highlight, headline, detail, unlocks),
            // Slide the sheet away, then tell the caller (also when the slide is cut short).
            onDismiss = { scope.launch { sheetState.hide() }.invokeOnCompletion { dismiss() } },
            modifier = Modifier.fillMaxHeight(),
            grabber = true,
        )
    }
}

/** The store's content without its sheet (the debug harness and screenshots host it directly). */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun StoreContent(
    store: StoreGate,
    modifier: Modifier = Modifier,
    presentation: StorePresentation = StorePresentation(),
    onDismiss: () -> Unit = {},
    grabber: Boolean = false,
) {
    val palette = LocalStudioPalette.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Every answer the gate gives below is re-read whenever its state changes (a purchase, a
    // restore, an account switch), because this composable reads the state here.
    val state by store.state.collectAsState()
    val isConfigured = store.isConfigured
    val ownsPro = store.ownsPro
    val hasProAccess = store.hasProAccess
    val hasSubscription = store.hasSubscription
    val isTargetUnlocked = presentation.isTargetUnlocked(store)

    var plan by rememberSaveable { mutableStateOf(StorePlan.YEARLY) }
    // What was tapped here, until the manager reports the purchase itself.
    var tapped by remember { mutableStateOf<String?>(null) }
    // A purchase outlives this screen (`StoreManager.purchase`), so the one in flight may have
    // been started by a screen that is gone: the busy state comes from the manager.
    val purchasing = purchaseInFlight(state.purchasingProductId, tapped)
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var pendingNotice by remember { mutableStateOf(false) }

    fun show(result: PurchaseResult) {
        when (result) {
            // Backing out of Google Play's sheet isn't an error worth showing.
            PurchaseResult.Success, PurchaseResult.Cancelled -> Unit
            // Play can leave a purchase pending; say so instead of looking like nothing happened.
            PurchaseResult.Pending -> pendingNotice = true
            is PurchaseResult.Failed -> errorMessage = result.message
        }
    }

    // iOS `.task { await storeManager.loadProducts() }`: always reload, a failed load leaves products missing.
    LaunchedEffect(store) { store.refresh() }
    // A purchase that ends while this screen is up is shown here, whichever screen started it.
    LaunchedEffect(store) { store.state.purchaseEndings().collect { show(it) } }
    // iOS `.onAppear { Funnel.storeViewed() }`.
    LaunchedEffect(Unit) { Funnel.storeViewed() }
    // iOS `.onChange(of: isTargetUnlocked)`: the locked item that opened the store is now playable.
    val unlockWatch = remember { UnlockWatch(isTargetUnlocked) }
    val dismiss by rememberUpdatedState(onDismiss)
    LaunchedEffect(isTargetUnlocked) {
        if (unlockWatch.turnedUnlocked(isTargetUnlocked)) dismiss()
    }

    fun product(id: String): StoreProduct? = state.products.firstOrNull { it.id == id }

    fun buy(productId: String) {
        // One purchase at a time. The buttons are disabled while one runs; this also covers a
        // second tap that lands before they are redrawn.
        if (purchaseInFlight(store.state.value.purchasingProductId, tapped) != null) return
        val activity = context.findActivity() ?: return
        tapped = productId
        pendingNotice = false
        scope.launch {
            try {
                show(store.purchase(activity, productId))
            } finally {
                tapped = null
            }
        }
    }

    val buttons = BuyButtons(purchasing = purchasing, isRestoring = state.isRestoring, onBuy = ::buy)

    Column(
        modifier
            .semantics { testTagsAsResourceId = true }
            .testTag("store-screen")
            .fillMaxWidth()
            .background(palette.background)
            // iOS: a glow from the top centre, 420pt in radius, over the top 460pt.
            .drawBehind {
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(palette.glow.copy(alpha = 0.9f), palette.background.copy(alpha = 0f)),
                        center = Offset(size.width / 2, 0f),
                        radius = 420.dp.toPx(),
                    ),
                    size = Size(size.width, minOf(size.height, 460.dp.toPx())),
                )
            }
            .navigationBarsPadding(),
    ) {
        if (grabber) StoreGrabber(palette)
        Box(Modifier.fillMaxWidth().height(44.dp).padding(horizontal = 8.dp)) {
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterEnd).testTag("store-done")) {
                Text("Done", fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
            }
        }
        Column(
            Modifier
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .align(Alignment.CenterHorizontally)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Hero(presentation.headline, presentation.detail, palette)
            if (!isConfigured) PurchasesUnavailable(palette)
            storeCardOrder(presentation.highlight, hasSubscription).forEach { card ->
                when (card) {
                    StoreOffer.PRO -> ProCard(
                        product = product(ProductIds.PRO),
                        state = proCardState(ownsPro, hasProAccess),
                        highlight = presentation.highlight,
                        buttons = buttons,
                    )
                    StoreOffer.PLUS -> PlusCard(
                        monthly = product(ProductIds.PLUS_MONTHLY),
                        yearly = product(ProductIds.PLUS_YEARLY),
                        plan = plan,
                        onPlan = { plan = it },
                        isMember = hasSubscription,
                        ownsPro = ownsPro,
                        hasProAccess = hasProAccess,
                        highlight = presentation.highlight,
                        buttons = buttons,
                        onManage = { context.openUrl(manageSubscriptionUrl(state.managementUrl)) },
                    )
                }
            }
            if (pendingNotice) {
                Text(
                    StoreCopy.PENDING, fontSize = 13.sp, color = palette.muted, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().testTag("store-pending"),
                )
            }
            Footer(store, presentation.unlocks, onDismiss, palette)
        }
    }

    errorMessage?.let { message ->
        AlertDialog(
            onDismissRequest = { errorMessage = null },
            confirmButton = { TextButton(onClick = { errorMessage = null }) { Text("OK") } },
            title = { Text("Purchase didn't go through") },
            text = { Text(message) },
            modifier = Modifier.testTag("store-purchase-error"),
        )
    }
}

/** What every buy button needs to know (iOS `purchasing`, `storeManager.isRestoring`, `buy`). */
private class BuyButtons(val purchasing: String?, val isRestoring: Boolean, val onBuy: (String) -> Unit)

// MARK: - Hero

@Composable
private fun Hero(headline: String, detail: String, palette: StudioPalette) {
    Column(Modifier.padding(bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(
            Modifier
                .padding(top = 6.dp)
                .size(60.dp)
                .clip(CircleShape)
                .background(palette.accent.copy(alpha = 0.14f))
                .border(1.dp, palette.accent.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(StudioIcons.Waveform, contentDescription = null, tint = palette.accent, modifier = Modifier.size(30.dp))
        }
        Text(
            headline,
            fontSize = 34.sp, lineHeight = 39.sp, fontWeight = FontWeight.SemiBold, fontFamily = StudioFonts.Serif,
            color = palette.ink,
            modifier = Modifier.semantics { heading() }.testTag("store-headline"),
        )
        Text(detail, fontSize = 17.sp, lineHeight = 22.sp, color = palette.muted)
    }
}

/**
 * Debug and CI builds have no RevenueCat key and never connect to the live store, so say why
 * nothing here can be bought.
 */
@Composable
private fun PurchasesUnavailable(palette: StudioPalette) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(palette.surface)
            .border(1.dp, palette.border, shape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "Purchases unavailable", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = palette.ink,
            modifier = Modifier.testTag("store-purchases-unavailable"),
        )
        Text("This test build does not connect to the live store.", fontSize = 13.sp, color = palette.muted)
    }
}

// MARK: - Pro

@Composable
private fun ProCard(product: StoreProduct?, state: ProCardState, highlight: StoreOffer?, buttons: BuyButtons) {
    val price = product?.displayPrice
    // Title, bullets and the optional note are remote-config copy (`store.pro_*`); the defaults
    // are the copy this build ships with. Prices always come from the store.
    val remote by RemoteKeys.values.collectAsState()
    val copy = proCardCopy(remote)
    val palette = LocalStudioPalette.current
    OfferCard(featured = isCardFeatured(StoreOffer.PRO, highlight), tag = "store-pro") {
        CardHeader(title = copy.title, tag = "One-time", price = price)
        Features(*copy.features.map { (icon, text) -> icon.vector to text }.toTypedArray())
        copy.note?.let { note ->
            Text(
                note, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = palette.accent,
                modifier = Modifier.testTag("store-pro-note"),
            )
        }
        when (state) {
            ProCardState.OWNED -> Status("You own Pro", "store-pro-owned")
            ProCardState.INCLUDED -> {
                Status("Included with HandStrudel+", "store-pro-included")
                SecondaryButton("Own it forever", price, ProductIds.PRO, "store-buy-pro", enabled = product != null, buttons = buttons)
            }
            ProCardState.AVAILABLE -> PrimaryButton(
                "Unlock Pro", price, ProductIds.PRO, "store-buy-pro",
                prominent = isProButtonProminent(highlight), enabled = product != null, buttons = buttons,
            )
        }
    }
}

// MARK: - HandStrudel+

@Composable
private fun PlusCard(
    monthly: StoreProduct?,
    yearly: StoreProduct?,
    plan: StorePlan,
    onPlan: (StorePlan) -> Unit,
    isMember: Boolean,
    ownsPro: Boolean,
    hasProAccess: Boolean,
    highlight: StoreOffer?,
    buttons: BuyButtons,
    onManage: () -> Unit,
) {
    val palette = LocalStudioPalette.current
    val selected = if (plan == StorePlan.YEARLY) yearly else monthly
    OfferCard(featured = isCardFeatured(StoreOffer.PLUS, highlight), tag = "store-plus") {
        CardHeader(title = "HandStrudel+", tag = "Everything in Pro, and more", price = null)
        Features(
            Icons.Outlined.Verified to "Everything in Pro",
            StudioIcons.CameraFilters to "Premium camera filters",
            StudioIcons.HandRaised to "Premium hand themes",
            Icons.Outlined.AutoAwesome to "New sounds first",
        )
        if (isMember) {
            Status("You're a member", "store-plus-member")
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onManage)
                    .testTag("store-manage-subscription"),
                contentAlignment = Alignment.Center,
            ) {
                Text("Manage subscription", fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
            }
        } else {
            if (ownsPro) {
                Row(Modifier.testTag("store-plus-pro-note"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Outlined.Info, contentDescription = null, tint = palette.muted, modifier = Modifier.size(16.dp))
                    Text(
                        "You already own Pro. HandStrudel+ adds the looks and gets new sounds to you first.",
                        fontSize = 13.sp, color = palette.muted,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PlanTile(StorePlan.YEARLY, yearly, badge = savingsBadge(monthly, yearly), selected = plan == StorePlan.YEARLY, onPlan = onPlan)
                PlanTile(StorePlan.MONTHLY, monthly, badge = null, selected = plan == StorePlan.MONTHLY, onPlan = onPlan)
            }
            PrimaryButton(
                subscribeTitle(selected), priceWithPeriod(selected), plan.productId, "store-subscribe",
                prominent = isSubscribeProminent(highlight, hasProAccess), enabled = selected != null, buttons = buttons,
            )
            Text(
                "Renews automatically until you cancel. Cancel anytime in Google Play at least a day before it renews.",
                fontSize = 11.sp, color = palette.muted,
            )
        }
    }
}

@Composable
private fun RowScope.PlanTile(plan: StorePlan, product: StoreProduct?, badge: String?, selected: Boolean, onPlan: (StorePlan) -> Unit) {
    val palette = LocalStudioPalette.current
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .weight(1f)
            .heightIn(min = 112.dp)
            .clip(shape)
            .background(if (selected) palette.accent.copy(alpha = 0.1f) else palette.background.copy(alpha = 0.35f))
            .border(if (selected) 1.5.dp else 1.dp, if (selected) palette.accent else palette.border, shape)
            .selectable(selected = selected, role = Role.RadioButton) { onPlan(plan) }
            .testTag(plan.tag)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(plan.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = palette.ink, modifier = Modifier.weight(1f))
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.Circle,
                contentDescription = null,
                tint = if (selected) palette.accent else palette.muted,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(planPriceText(product), fontSize = 20.sp, fontWeight = FontWeight.Bold, fontFamily = StudioFonts.Rounded, color = palette.ink)
        Text(planCaption(plan, product), fontSize = 12.sp, color = palette.muted)
        if (badge != null) {
            Text(
                badge, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = palette.onAccent,
                modifier = Modifier.padding(top = 2.dp).clip(CircleShape).background(palette.accent).padding(horizontal = 7.dp, vertical = 3.dp),
            )
        }
    }
}

// MARK: - Footer

@Composable
private fun Footer(store: StoreGate, unlocks: String?, onDismiss: () -> Unit, palette: StudioPalette) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        RestorePurchasesButton(store, packId = unlocks, onRestored = if (unlocks == null) null else onDismiss)
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            FooterLink("Terms of Use", "store-terms", palette) { context.openUrl(TERMS_URL) }
            FooterLink("Privacy Policy", "store-privacy", palette) { context.openUrl(PRIVACY_URL) }
        }
        Text(
            "Payment is charged to your Google Play account. Packs you bought before stay unlocked.",
            fontSize = 11.sp, color = palette.muted, textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun FooterLink(text: String, tag: String, palette: StudioPalette, onClick: () -> Unit) {
    Text(
        text, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = palette.muted,
        modifier = Modifier.testTag(tag).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp),
    )
}

// MARK: - Pieces

/** A store card: surface panel; the featured one gets an accent edge and glow. */
@Composable
private fun OfferCard(featured: Boolean, tag: String, content: @Composable ColumnScope.() -> Unit) {
    val palette = LocalStudioPalette.current
    val shape = RoundedCornerShape(24.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clip(shape)
            .background(palette.surface)
            .then(
                if (featured) {
                    // iOS: a linear gradient from the top-leading corner to the centre.
                    Modifier.background(Brush.linearGradient(0f to palette.glow.copy(alpha = 0.55f), 0.5f to Color.Transparent))
                } else {
                    Modifier
                },
            )
            .border(if (featured) 1.5.dp else 1.dp, if (featured) palette.accent.copy(alpha = 0.7f) else palette.border, shape)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

@Composable
private fun CardHeader(title: String, tag: String, price: String?) {
    val palette = LocalStudioPalette.current
    Row(verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, fontFamily = StudioFonts.Serif, color = palette.ink)
            Text(tag.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp, color = palette.accent)
        }
        if (price != null) {
            Text(
                price, fontSize = 22.sp, fontWeight = FontWeight.Bold, fontFamily = StudioFonts.Rounded, color = palette.ink,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

private val ProFeatureIcon.vector: ImageVector
    get() = when (this) {
        ProFeatureIcon.PIANO_KEYS -> StudioIcons.PianoKeys
        ProFeatureIcon.QUARTER_NOTE_TRIPLET -> StudioIcons.MusicQuarterNote3
        ProFeatureIcon.CIRCULAR_ARROWS -> StudioIcons.ArrowTriangle2Circlepath
        ProFeatureIcon.SQUARE_STACK -> StudioIcons.SquareStack
        ProFeatureIcon.CHECKMARK -> StudioIcons.Checkmark
    }

@Composable
private fun Features(vararg items: Pair<ImageVector, String>) {
    val palette = LocalStudioPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEach { (icon, text) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(11.dp)) {
                Box(
                    Modifier.size(26.dp).clip(RoundedCornerShape(7.dp)).background(palette.accent.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = palette.accent, modifier = Modifier.size(16.dp))
                }
                Text(text, fontSize = 15.sp, color = palette.ink)
            }
        }
    }
}

@Composable
private fun Status(text: String, tag: String) {
    val palette = LocalStudioPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = palette.accent, modifier = Modifier.size(18.dp))
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = palette.accent)
    }
}

/** The capsule button of a card. Disabled while anything is being bought or restored, or without its product. */
@Composable
private fun PrimaryButton(
    title: String,
    price: String?,
    productId: String,
    tag: String,
    prominent: Boolean,
    enabled: Boolean,
    buttons: BuyButtons,
) {
    val palette = LocalStudioPalette.current
    val isEnabled = enabled && buttons.purchasing == null && !buttons.isRestoring
    val ink = if (prominent) palette.onAccent else palette.accent
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .alpha(if (isEnabled || buttons.purchasing == productId) 1f else 0.5f)
            .clip(CircleShape)
            .background(if (prominent) palette.accent else palette.accent.copy(alpha = 0.12f))
            .clickable(enabled = isEnabled, role = Role.Button) { buttons.onBuy(productId) }
            .testTag(tag)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (buttons.purchasing == productId) {
            CircularProgressIndicator(Modifier.size(22.dp), color = ink, strokeWidth = 2.dp)
        } else {
            // One spoken label ("Unlock Pro · $9.99") for the two visual pieces.
            val label = buttonText(title, price)
            Row(
                Modifier.clearAndSetSemantics { contentDescription = label },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, color = ink)
                if (price != null) Text("· $price", fontSize = 17.sp, color = ink.copy(alpha = 0.75f))
            }
        }
    }
}

/** The text button under a status line (`Own it forever · $9.99`). */
@Composable
private fun SecondaryButton(title: String, price: String?, productId: String, tag: String, enabled: Boolean, buttons: BuyButtons) {
    val palette = LocalStudioPalette.current
    val isEnabled = enabled && buttons.purchasing == null
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = isEnabled, role = Role.Button) { buttons.onBuy(productId) }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            buttonText(title, price), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
            color = if (isEnabled) palette.accent else palette.muted.copy(alpha = 0.5f),
        )
    }
}

/** iOS sheet drag indicator: a 36x5 capsule at 30 % ink. */
@Composable
private fun StoreGrabber(palette: StudioPalette) {
    Box(Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 3.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(width = 36.dp, height = 5.dp).clip(CircleShape).background(palette.ink.copy(alpha = 0.3f)))
    }
}

internal fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

internal fun Context.openUrl(url: String) {
    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
