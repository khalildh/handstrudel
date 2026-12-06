package com.handstrudel.social.instruments

import android.content.Context
import android.net.Uri
import com.handstrudel.app.AppServices
import com.handstrudel.app.HandStrudelApplication
import com.handstrudel.app.LinkHooks
import com.handstrudel.instruments.InstalledInstruments
import com.handstrudel.social.SocialServices
import com.handstrudel.instruments.PlayInstrumentRequest
import com.handstrudel.ui.nav.AppNavigator
import com.handstrudel.ui.nav.DefaultAppNavigator
import com.handstrudel.ui.nav.Destination
import com.handstrudel.ui.social.instruments.MyInstrumentsUi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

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
    /**
     * Process-wide main-thread scope (the social scope when configured): work that must finish
     * after a sheet closes, like iOS's unstructured `Task {}` (keeping or remixing a post's instrument).
     */
    val scope: CoroutineScope,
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
            val sharing = SharingServices(store, social?.let { PostInstrumentService(it.rest) }, scope)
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
            presentFileNotice(navigator, services.engine.isRunning.value, notice)
        }

        /** [presentFileNotice]'s decision, apart from the application lookup (tested). */
        internal fun presentFileNotice(
            navigator: AppNavigator,
            running: Boolean,
            notice: String,
            open: (String?) -> Unit = MyInstrumentsUi::open,
        ) {
            if (running) {
                navigator.showError(DefaultAppNavigator.ALERT_TITLE, notice)
                return
            }
            navigator.select(Destination.Music)
            open(notice)
        }

        /**
         * iOS `.task(id: auth.userId)`: switch the store to the account, then sync. The sync runs
         * on the store's process-wide scope, so leaving the activity does not cancel it.
         */
        fun followAccount(store: MyInstrumentsStore, userId: UUID?): Job {
            store.setAccount(userId)
            return store.syncInBackground()
        }

        /** iOS `openInstrument` from My instruments: `showInstruments = false`, then play. */
        fun playFromMyInstruments(
            navigator: AppNavigator,
            request: PlayInstrumentRequest,
            close: () -> Unit = MyInstrumentsUi::close,
        ) {
            close()
            navigator.playInstrument(request)
        }
    }
}
