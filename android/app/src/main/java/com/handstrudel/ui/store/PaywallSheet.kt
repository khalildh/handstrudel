package com.handstrudel.ui.store

import androidx.compose.runtime.Composable
import com.handstrudel.app.LocalAppServices
import com.handstrudel.store.StoreGate

/**
 * What a locked item opens (iOS `Views/PaywallOverlay.swift`, `upgradeSheet(packId:)`): the
 * store, featuring the plan that unlocks [packId], with a headline about it. 1.0.2 has no
 * per-pack paywall any more: every music item is part of Pro, and camera filters and hand themes
 * come with HandStrudel+. The sheet closes itself once [packId] is unlocked.
 */
@Composable
fun PaywallSheet(packId: String, onDismiss: () -> Unit, store: StoreGate = LocalAppServices.current.store) {
    val presentation = StorePresentation.upgrade(packId)
    StoreScreen(
        onDismiss = onDismiss,
        store = store,
        highlight = presentation.highlight,
        headline = presentation.headline,
        detail = presentation.detail,
        unlocks = presentation.unlocks,
    )
}
