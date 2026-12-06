package com.handstrudel.aisong

import com.handstrudel.social.AccountChangedException
import com.handstrudel.social.SupabaseFunctionsInvoker
import com.handstrudel.social.data.SupabaseRest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * A failed AI songs call. [code] is the server's machine code (4.9) or null for a network
 * failure, a timeout, or an answer without a code (an HTTP 5xx from a proxy, a body that does
 * not decode). [httpStatus] is null when no answer arrived.
 */
class AISongException(
    val code: String?,
    val serverMessage: String? = null,
    val httpStatus: Int? = null,
    cause: Throwable? = null,
) : Exception(code ?: serverMessage ?: "AI songs request failed.", cause) {
    /** No usable answer: retried by the create flow with the same request id (4.11 step 2). */
    val isTransient: Boolean get() = code == null && (httpStatus == null || httpStatus >= 500)
}

/** What the create page sends (4.6 `create`). */
data class AISongCreateRequest(
    val requestId: UUID,
    val build: Int,
    val region: String?,
    /** Exactly one of [preset] and [text]. */
    val preset: String?,
    val text: String?,
    val instrumental: Boolean,
    val sourceId: UUID?,
    val format: AISongFormat,
    val bytes: Long,
    val seconds: Double,
    val platform: String = AISongContract.PLATFORM,
)

/**
 * Everything the app asks the backend about AI songs (docs/ai-songs.md section 4). The live
 * implementation talks to Supabase; unit tests use a fake. Every method throws
 * [AISongException] on failure and never returns a partial answer. Calls that act on the
 * player's jobs are pinned to [accountId] (`AuthSession.functionsFor`), so a job is never
 * created or read as another account.
 */
interface AISongService {
    /** `ai_song_status`. Throws when there is no answer (2.2). */
    suspend fun status(): AISongStatus
    suspend fun acceptTerms(version: Int)
    suspend fun withdrawConsent()
    suspend fun create(accountId: UUID, request: AISongCreateRequest): AISongCreateResult
    suspend fun submit(accountId: UUID, jobId: UUID): AISongJob
    suspend fun get(accountId: UUID, jobId: UUID): AISongJob
    suspend fun list(accountId: UUID, before: String?, limit: Int = 20): AISongPage
    suspend fun delete(accountId: UUID, jobId: UUID)
    suspend fun report(accountId: UUID, jobId: UUID, version: Int, reason: String, note: String?)

    /**
     * PUTs [file] to [upload] (4.7). Returns the storage's HTTP status; throws [IOException] when
     * no answer arrived. [onProgress] gets 0…1.
     */
    suspend fun upload(upload: AISongUpload, file: File, onProgress: (Float) -> Unit = {}): Int

    /** Downloads a version's playable URL to [to]. Throws on any failure. */
    suspend fun download(url: String, to: File)
}

/** The exact request bodies of section 4 (checked against the contract fixtures). */
object AISongRequests {
    fun status(build: Int, region: String?, platform: String = AISongContract.PLATFORM): JsonObject = buildJsonObject {
        put("p_platform", platform)
        put("p_build", build)
        put("p_contract", AISongContract.VERSION)
        put("p_region", region?.let { JsonPrimitive(it) } ?: JsonNull)
    }

    fun acceptTerms(version: Int, platform: String = AISongContract.PLATFORM): JsonObject = buildJsonObject {
        put("p_version", version)
        put("p_platform", platform)
    }

    val withdraw: JsonObject = JsonObject(emptyMap())

    fun create(r: AISongCreateRequest): JsonObject = buildJsonObject {
        put("v", AISongContract.VERSION)
        put("action", "create")
        put("request_id", r.requestId.wire())
        put("platform", r.platform)
        put("build", r.build)
        put("region", r.region?.let { JsonPrimitive(it) } ?: JsonNull)
        put("style", buildJsonObject { if (r.preset != null) put("preset", r.preset) else put("text", r.text ?: "") })
        put("instrumental", r.instrumental)
        put("source", buildJsonObject {
            put("kind", "draft")
            put("id", r.sourceId?.wire()?.let { JsonPrimitive(it) } ?: JsonNull)
            put("format", r.format.wire)
            put("bytes", r.bytes)
            put("seconds", r.seconds)
        })
    }

    fun job(action: String, jobId: UUID): JsonObject = buildJsonObject {
        put("v", AISongContract.VERSION)
        put("action", action)
        put("id", jobId.wire())
    }

    fun list(before: String?, limit: Int): JsonObject = buildJsonObject {
        put("v", AISongContract.VERSION)
        put("action", "list")
        put("limit", limit)
        put("before", before?.let { JsonPrimitive(it) } ?: JsonNull)
    }

    fun report(jobId: UUID, version: Int, reason: String, note: String?): JsonObject = buildJsonObject {
        put("v", AISongContract.VERSION)
        put("action", "report")
        put("id", jobId.wire())
        put("version", version)
        put("reason", reason)
        // 4.6 `report`: a note may not contain U+0000 (the server answers BAD_REQUEST); drop it.
        put("note", note?.replace("\u0000", "")?.takeIf { it.isNotBlank() }?.let { JsonPrimitive(it) } ?: JsonNull)
    }

    /**
     * The headers of an upload (4.7): exactly what the server signed. Fails when the declared
     * length is not the file's, since the link is bound to the length declared first.
     */
    fun uploadHeaders(upload: AISongUpload, fileBytes: Long): Map<String, String> {
        val declared = upload.headers.entries.firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }?.value
        if (declared != null && declared.toLongOrNull() != fileBytes) throw IOException("The file changed since the upload was reserved.")
        return upload.headers
    }
}

/** Decodes the `{error, code}` envelope of a failed function call (4.4). */
internal fun aiSongError(status: Int, body: String): AISongException {
    val obj = runCatching { AISongContract.json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    val code = obj?.string("code")?.takeIf { it.isNotBlank() }
    return AISongException(code, obj?.string("error"), status)
}

/** Moves files: the presigned PUT and the GET of a result. Real one in `AISongTransfer.kt`. */
interface AISongFileTransfer {
    suspend fun put(url: String, headers: Map<String, String>, file: File, onProgress: (Float) -> Unit): Int
    suspend fun get(url: String, to: File)
}

/**
 * The live service: PostgREST RPCs through [rest] (the current session, or anon when signed
 * out) and the `ai-songs` function through [functions] (pinned to an account).
 */
class LiveAISongService(
    private val rest: SupabaseRest,
    private val functions: suspend (UUID) -> SupabaseFunctionsInvoker,
    private val transfer: AISongFileTransfer,
    private val build: Int,
    private val region: () -> String?,
    private val timeoutMillis: Long = 30_000,
) : AISongService {

    override suspend fun status(): AISongStatus {
        val body = call { rest.rpc(AISongContract.STATUS_RPC, AISongRequests.status(build, region())) }
        return AISongStatus.decode(body) ?: throw AISongException(null, "The answer did not decode.")
    }

    override suspend fun acceptTerms(version: Int) {
        call { rest.rpc(AISongContract.ACCEPT_RPC, AISongRequests.acceptTerms(version)) }
    }

    override suspend fun withdrawConsent() {
        call { rest.rpc(AISongContract.WITHDRAW_RPC, AISongRequests.withdraw) }
    }

    override suspend fun create(accountId: UUID, request: AISongCreateRequest): AISongCreateResult =
        AISongCreateResult.decode(function(accountId, AISongRequests.create(request))) ?: throw undecodable()

    override suspend fun submit(accountId: UUID, jobId: UUID): AISongJob = jobOf(function(accountId, AISongRequests.job("submit", jobId)))

    override suspend fun get(accountId: UUID, jobId: UUID): AISongJob = jobOf(function(accountId, AISongRequests.job("get", jobId)))

    override suspend fun list(accountId: UUID, before: String?, limit: Int): AISongPage =
        AISongPage.decode(function(accountId, AISongRequests.list(before, limit))) ?: throw undecodable()

    override suspend fun delete(accountId: UUID, jobId: UUID) {
        function(accountId, AISongRequests.job("delete", jobId))
    }

    override suspend fun report(accountId: UUID, jobId: UUID, version: Int, reason: String, note: String?) {
        function(accountId, AISongRequests.report(jobId, version, reason, note))
    }

    override suspend fun upload(upload: AISongUpload, file: File, onProgress: (Float) -> Unit): Int =
        transfer.put(upload.url, AISongRequests.uploadHeaders(upload, file.length()), file, onProgress)

    override suspend fun download(url: String, to: File) = transfer.get(url, to)

    private fun jobOf(o: JsonObject): AISongJob = o.obj("job")?.let(AISongJob::decode) ?: throw undecodable()

    private fun undecodable() = AISongException(null, "The answer did not decode.", 200)

    private suspend fun function(accountId: UUID, body: JsonObject): JsonObject {
        val response = call { functions(accountId).invoke(AISongContract.FUNCTION, body) }
        if (!response.isSuccess) throw aiSongError(response.status, response.body)
        return runCatching { AISongContract.json.parseToJsonElement(response.body) as? JsonObject }.getOrNull() ?: throw undecodable()
    }

    /** Maps every failure to [AISongException]; cancellation still propagates. */
    private suspend fun <T> call(block: suspend () -> T): T = try {
        withTimeout(timeoutMillis) { withContext(Dispatchers.IO) { block() } }
    } catch (e: AISongException) {
        throw e
    } catch (e: AccountChangedException) {
        throw AISongException("SIGNED_OUT", e.message, 401, e)
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AISongException(null, "Timed out.", null, e)
    } catch (e: CancellationException) {
        throw e
    } catch (e: com.handstrudel.social.data.PostgrestException) {
        throw AISongException(rpcCode(e), e.message, e.status, e)
    } catch (e: Exception) {
        throw AISongException(null, e.message, null, e)
    }

    /** `ai_song_accept_terms` raises `CONSENT_VERSION` / `SIGN_IN_REQUIRED` as the message (4.3). */
    private fun rpcCode(e: com.handstrudel.social.data.PostgrestException): String? = when {
        e.message.contains("CONSENT_VERSION") -> "CONSENT_VERSION"
        e.message.contains("SIGN_IN_REQUIRED") -> "SIGNED_OUT"
        else -> null
    }
}
