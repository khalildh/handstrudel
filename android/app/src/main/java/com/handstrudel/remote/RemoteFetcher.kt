package com.handstrudel.remote

import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.social.SocialConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// Owner: remote (docs/android-1.0.3-parity.md 1.3 "Backend contract"). Port of iOS
// `RemoteFetcher.rpc` in `Models/RemoteConfig.swift`. The DEBUG fixture files are read by the
// stores (`RemoteContentFiles`), not here.

/** Where remote rows come from: a Supabase RPC in the app, a fake in tests. Returns the response body. */
fun interface RemoteFetcher {
    suspend fun rpc(name: String, params: JsonObject): String
}

/** The two RPCs and their parameters (iOS `RemoteFetcher.configRows` / `.instrumentRows`). */
object RemoteRpc {
    /** iOS `RemoteConfig.platform` is "ios"; both RPCs accept "android". */
    const val PLATFORM = "android"
    const val APP_CONFIG = "app_config_for"
    const val INSTRUMENT_CATALOG = "instrument_catalog_for"

    fun configParams(appVersion: String) = JsonObject(
        mapOf("p_platform" to JsonPrimitive(PLATFORM), "p_app_version" to JsonPrimitive(appVersion)),
    )

    fun catalogParams(appVersion: String, maxFormatVersion: Int = InstrumentSpec.FORMAT_VERSION) = JsonObject(
        mapOf(
            "p_platform" to JsonPrimitive(PLATFORM),
            "p_app_version" to JsonPrimitive(appVersion),
            "p_max_format_version" to JsonPrimitive(maxFormatVersion),
        ),
    )
}

/** Thrown when the backend is not configured or the response is not 2xx. The stores treat it as a failed fetch. */
class RemoteFetchException(message: String) : IOException(message)

/**
 * `POST <supabase>/rest/v1/rpc/<name>` with the anon key in `apikey` and `Authorization`
 * (always the anon key, never the signed-in token), a 10 s timeout and no HTTP cache. Throws
 * when social is not configured or the status is not 2xx.
 */
class SupabaseRemoteFetcher(
    private val baseUrl: () -> String = { SocialConfig.supabaseUrl },
    private val anonKey: () -> String = { SocialConfig.supabaseAnonKey },
    private val isConfigured: () -> Boolean = { SocialConfig.isConfigured },
    private val client: OkHttpClient = defaultClient,
) : RemoteFetcher {
    override suspend fun rpc(name: String, params: JsonObject): String {
        if (!isConfigured()) throw RemoteFetchException("Remote config is not available in this build.")
        val request = request(name, params)
        return withContext(Dispatchers.IO) {
            client.newCall(request).await().use { response ->
                if (response.code !in 200..299) throw RemoteFetchException("$name failed (${response.code}).")
                response.body?.string().orEmpty()
            }
        }
    }

    internal fun request(name: String, params: JsonObject): Request {
        val key = anonKey()
        return Request.Builder()
            .url(baseUrl().trimEnd('/') + "/rest/v1/rpc/" + name)
            .header("Content-Type", "application/json")
            .header("apikey", key)
            .header("Authorization", "Bearer $key")
            .header("Cache-Control", "no-cache")
            .post(params.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response)
            }
        })
    }

    companion object {
        /** iOS `timeoutInterval: 10`. */
        const val TIMEOUT_SECONDS = 10L

        private val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder().callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
        }
    }
}
