package com.handstrudel.ai

import com.handstrudel.BuildConfig
import com.handstrudel.instruments.InstrumentSpec
import com.handstrudel.social.SocialServices
import com.handstrudel.social.data.HttpTransport
import com.handstrudel.social.data.OkHttpTransport
import com.handstrudel.social.data.SupabaseRest
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.io.IOException

// Owner: ai (docs/android-1.0.3-parity.md 1.5 "Client"). Port of iOS `AIInstrumentClient` and
// `SupabaseEndpoint` (`Models/AIInstrument.swift`). Tests drive it with a fake backend; nothing
// here may call the real function from this repository's tests.

/**
 * The transport for one `generate-instrument` call: POST [body] as JSON with the signed-in
 * user's [token]. Returns the HTTP status and the raw body for every status; throws only on a
 * transport failure (offline, timeout).
 */
fun interface AIInstrumentBackend {
    suspend fun post(body: ByteArray, token: String): Pair<Int, String>
}

/** iOS `AIInstrumentGenerating`: the panel's view of the generator (a fake in tests). */
fun interface AIInstrumentGenerating {
    /** The instrument, or a failure whose exception is an [AIInstrumentError]. */
    suspend fun generate(request: AIInstrumentRequest): Result<GeneratedInstrument>
}

/** iOS `AIInstrumentClient`: calls `generate-instrument`. */
class AIInstrumentClient(
    /** The signed-in user's access token, or null when signed out (iOS `SupabaseEndpoint.accessToken`). */
    private val token: suspend () -> String?,
    private val backend: AIInstrumentBackend,
) : AIInstrumentGenerating {

    override suspend fun generate(request: AIInstrumentRequest): Result<GeneratedInstrument> {
        // iOS `SupabaseEndpoint.request`: no token, no request.
        val accessToken = try {
            token()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null // iOS `try? await supabase.auth.session.accessToken`
        } ?: return Result.failure(AIInstrumentError.SignInRequired)
        val (status, body) = try {
            backend.post(request.encoded(), accessToken)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(AIInstrumentError.Unreachable)
        }
        return try {
            Result.success(decode(body, status))
        } catch (e: AIInstrumentError) {
            Result.failure(e)
        }
    }

    companion object {
        const val FUNCTION_NAME = "generate-instrument"

        private val lenientJson = Json

        /**
         * The app's client: the signed-in session's token and the app's Supabase project. With
         * social not configured (no [SocialServices]) or signed out there is no token, so every
         * call ends in [AIInstrumentError.SignInRequired] before anything is sent (the REST
         * helper would otherwise fall back to the anon key).
         *
         * Debug builds with a loopback endpoint stored ([AIInstrumentSettings.debugEndpoint])
         * call that instead, with its fixed token and the anon key `ai-instrument-fixture`
         * (iOS `SupabaseEndpoint.live` under `#if DEBUG`).
         */
        fun live(
            settings: AIInstrumentSettings = AIInstruments.settings,
            debug: Boolean = BuildConfig.DEBUG,
            transport: () -> HttpTransport = { OkHttpTransport() },
        ): AIInstrumentClient {
            settings.debugEndpoint(debug)?.let { endpoint ->
                return AIInstrumentClient(
                    token = { endpoint.token },
                    backend = SupabaseAIInstrumentBackend(
                        rest = { SupabaseRest(endpoint.baseUrl, DEBUG_ANON_KEY, transport()) { endpoint.token } },
                    ),
                )
            }
            return AIInstrumentClient(
                token = { SocialServices.current?.auth?.accessToken()?.takeIf { it.isNotEmpty() } },
                backend = SupabaseAIInstrumentBackend(),
            )
        }

        /** iOS's anon key for the loopback mock. */
        const val DEBUG_ANON_KEY = "ai-instrument-fixture"

        /**
         * iOS `decode(_:status:)`: turn a response into an instrument, through the same loader as
         * bundled files. Throws [AIInstrumentError].
         */
        fun decode(body: String, status: Int): GeneratedInstrument {
            val obj = try {
                lenientJson.parseToJsonElement(body) as? JsonObject
            } catch (e: Exception) {
                null
            }
            val message = obj?.get("error")?.stringOrNull() ?: "Something went wrong. Try again."
            when (status) {
                200 -> Unit
                401 -> throw AIInstrumentError.SignInRequired
                429 -> throw AIInstrumentError.QuotaExceeded(message)
                422 -> throw AIInstrumentError.PromptBlocked(message)
                400 -> throw AIInstrumentError.InvalidPrompt(message)
                else -> throw AIInstrumentError.Server(message)
            }
            val instrument = obj?.get("instrument") as? JsonObject
                ?: throw AIInstrumentError.Server("The instrument didn't arrive. Try again.")
            val file = sortedKeys(instrument) as JsonObject
            val spec = InstrumentSpec.load(file.toString().toByteArray(Charsets.UTF_8)).spec
                ?: throw AIInstrumentError.Server("That instrument needs a newer version of HandStrudel.")
            val suggestion = (obj["suggested_music"] as? JsonObject)?.let(::suggestion)?.takeUnless { it.isEmpty }
            val quota = ((obj["quota"] as? JsonObject)?.get("remaining"))?.wholeIntOrNull()
            return GeneratedInstrument(
                spec = spec,
                body = file,
                status = obj["status"]?.stringOrNull() ?: "ok",
                suggestion = suggestion,
                quotaRemaining = quota,
            )
        }

        /**
         * `JSONDecoder().decode(MusicSuggestion.self, …)`: missing and null fields are absent; a
         * field of the wrong type fails the whole suggestion (null); unknown fields are ignored.
         */
        private fun suggestion(raw: JsonObject): MusicSuggestion? {
            fun string(name: String): Result<String?> = when (val value = raw[name]) {
                null, JsonNull -> Result.success(null)
                else -> value.stringOrNull()?.let { Result.success(it) } ?: Result.failure(IllegalArgumentException(name))
            }
            val key = string("key").getOrElse { return null }
            val scale = string("scale").getOrElse { return null }
            val bpm = when (val value = raw["bpm"]) {
                null, JsonNull -> null
                else -> value.wholeIntOrNull() ?: return null
            }
            return MusicSuggestion(key = key, scale = scale, bpm = bpm)
        }

        private fun JsonElement.stringOrNull(): String? =
            (this as? JsonPrimitive)?.takeIf { it.isString }?.content

        /** A JSON number with a whole value that fits an `Int` (Swift's `as? Int` / `Int` decoding); never a string or a bool. */
        private fun JsonElement.wholeIntOrNull(): Int? {
            val primitive = this as? JsonPrimitive ?: return null
            if (primitive.isString || primitive is JsonNull || primitive.booleanOrNull != null) return null
            val number = primitive.content.toDoubleOrNull() ?: return null
            if (number != Math.floor(number) || number.isInfinite()) return null
            if (number < Int.MIN_VALUE || number > Int.MAX_VALUE) return null
            return number.toInt()
        }
    }
}

/**
 * The real backend: `POST <SUPABASE_URL>/functions/v1/generate-instrument` through the app's
 * REST helper, with `apikey: <anon key>`, `Authorization: Bearer <token>` and
 * `Content-Type: application/json` (iOS `SupabaseEndpoint.request`). The helper's OkHttp client
 * has a 15 s connect and 30 s read timeout (iOS `timeoutInterval = 30`, an idle timeout).
 */
class SupabaseAIInstrumentBackend(
    private val rest: () -> SupabaseRest? = { SocialServices.current?.rest },
) : AIInstrumentBackend {
    override suspend fun post(body: ByteArray, token: String): Pair<Int, String> {
        val rest = rest() ?: throw IOException("Social is not configured")
        val response = rest.function(AIInstrumentClient.FUNCTION_NAME, body, "application/json", "POST", token)
        return response.status to response.body
    }
}
