package com.handstrudel.social.instruments

import android.content.Context
import android.net.Uri
import com.handstrudel.app.AppServices
import com.handstrudel.app.HandStrudelApplication
import com.handstrudel.app.LinkHooks
import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.social.SocialServices
import com.handstrudel.ui.nav.DefaultAppNavigator
import com.handstrudel.ui.nav.Destination
import com.handstrudel.ui.social.instruments.MyInstrumentsUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import java.io.File
import java.io.FileNotFoundException

// Owner: sharing (docs/android-1.0.3-parity.md 2.4, 3.9).

/**
 * Sharing's process-wide holder (iOS `MyInstrumentsStore.shared` and the static
 * `FeedService.instrument(for:)` calls). `AppServices` gets no new fields, so sharing keeps its
 * objects here and its slots and screens read [current].
 *
 * The store always exists (signed out, or with social not configured, it keeps everything on the
 * device); [posts] is null when social is not configured (no feed, so no post sheet either).
 */
class SharingServices private constructor(
    val store: MyInstrumentsStore,
    val posts: PostInstrumentService?,
) {
    companion object {
        @Volatile private var instance: SharingServices? = null

        val current: SharingServices? get() = instance

        /**
         * Called once from `SharingLaunch.start`, on the main thread. Cheap: the cache is read
         * on a background thread; no network.
         */
        fun start(app: Context, services: AppServices): SharingServices {
            instance?.let { return it }
            val social = SocialServices.getOrNull(app)
            val scope: CoroutineScope = social?.scope ?: MainScope()
            val store = MyInstrumentsStore(
                directory = File(app.filesDir, MyInstrumentsStore.DIRECTORY),
                remote = social?.let { SupabaseMyInstrumentsRemote(it.rest) },
                scope = scope,
                publish = InstalledInstruments::setMine,
            )
            val sharing = SharingServices(store, social?.let { PostInstrumentService(it.rest) })
            instance = sharing
            MyInstrumentsApi.current = store
            store.loadInBackground()

            val opener = InstrumentFileOpener(
                read = { url -> readFile(app, url) },
                importFile = store::importFile,
                sync = { store.syncInBackground() },
                scope = scope,
                present = { notice -> presentFileNotice(app, services, notice) },
            )
            LinkHooks.instrumentFile = opener::open
            return sharing
        }

        /** Reads an opened file through the content resolver (the URI grant lasts while the launching activity lives). */
        private fun readFile(app: Context, url: String): ByteArray {
            val stream = app.contentResolver.openInputStream(Uri.parse(url))
                ?: throw FileNotFoundException("No stream for the opened file.")
            return InstrumentFileOpener.readLimited(stream)
        }

        /**
         * iOS `openInstrumentFile`'s last two lines: over a running session the text is the
         * global alert; otherwise the Music tab opens with My instruments and the notice row.
         * The navigator is resolved now, never during launch.
         */
        private fun presentFileNotice(app: Context, services: AppServices, notice: String) {
            val navigator = (app.applicationContext as? HandStrudelApplication)?.navigator ?: return
            if (services.engine.isRunning.value) {
                navigator.showError(DefaultAppNavigator.ALERT_TITLE, notice)
                return
            }
            navigator.select(Destination.Music)
            MyInstrumentsUi.open(notice)
        }
    }
}
