package com.handstrudel.diagnostics

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * DEBUG builds only (registered at runtime by `CrashDiagnostics.start`, no manifest entry): make
 * the two failures the diagnostics report, for the device checklist.
 *
 *     adb shell am broadcast -a com.handstrudel.debug.DIAGNOSTICS -p com.handstrudel.app --es cmd crash
 *     adb shell am broadcast -a com.handstrudel.debug.DIAGNOSTICS -p com.handstrudel.app --es cmd anr
 *     adb shell am broadcast -a com.handstrudel.debug.DIAGNOSTICS -p com.handstrudel.app --es cmd flush
 *     adb logcat -s DiagnosticsDebug
 *
 * `crash` throws on the main thread. `anr` blocks the main thread for 15 s: touch the screen
 * while it is blocked so the system notices and offers to close the app. `flush` uploads what is
 * pending now and logs how many rows are left. Turn on Account > Usage Analytics first, or
 * nothing is recorded; rows are uploaded at the next launch.
 */
internal object DiagnosticsDebugReceiver {
    private const val ACTION = "com.handstrudel.debug.DIAGNOSTICS"
    private const val TAG = "DiagnosticsDebug"
    private const val ANR_BLOCK_MS = 15_000L

    fun register(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (val cmd = intent.getStringExtra("cmd")?.trim()) {
                    // Posted, so the stack is ours and not the broadcast dispatcher's wrapper.
                    "crash" -> Handler(Looper.getMainLooper()).post { throw IllegalStateException("Debug crash") }
                    "anr" -> Handler(Looper.getMainLooper()).post { blockMainThread() }
                    "flush" -> CrashDiagnostics.flushNow { pending -> Log.i(TAG, "flushed; pending rows: $pending") }
                    else -> Log.w(TAG, "unknown cmd '$cmd' (crash, anr, flush)")
                }
            }
        }
        val filter = IntentFilter(ACTION)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter)
    }

    private fun blockMainThread() {
        Log.i(TAG, "blocking the main thread for ${ANR_BLOCK_MS / 1000} s")
        try {
            Thread.sleep(ANR_BLOCK_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }
}
