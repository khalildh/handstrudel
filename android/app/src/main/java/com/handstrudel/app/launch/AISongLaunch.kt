package com.handstrudel.app.launch

import android.content.Context
import com.handstrudel.aisong.AISongServices
import com.handstrudel.app.AppServices

/**
 * The AI songs launch hook (1.0.2, docs/ai-songs.md 12.3). Called once per process at the end of
 * `AppServices.create`, after the five 1.0.2 workstream hooks and the four 1.0.3 hooks. Builds the AI songs holder
 * ([AISongServices]) when social is configured: no network and no disk on this call. Nothing is
 * started without a backend, so the feature leaves no trace.
 */
object AISongLaunch {
    fun start(app: Context, services: AppServices) {
        AISongServices.start(app, services)
    }
}
