package com.handstrudel.aisong

import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.IOException
import java.util.UUID

/** One exported source file, kept until the attempt ends (4.11). */
interface AISongSourceFile {
    val file: File
    val format: AISongFormat
    val bytes: Long
    val seconds: Double
    fun remove()
}

/** What the create page chose. */
data class AISongChoice(val preset: String?, val text: String?, val instrumental: Boolean)

/**
 * The client algorithm of docs/ai-songs.md 4.11 with every effect injected, so it runs on the
 * JVM with fakes. One instance per presentation of the flow sheet: the request id lives here and
 * follows 4.11's rules for when it is kept and when a new one is made.
 */
class AISongCreateRunner(
    private val service: AISongService,
    private val accountId: UUID,
    private val build: Int,
    private val region: String?,
    private val sourceId: UUID?,
    /** Exports the take in a format; throws on failure. */
    private val export: suspend (AISongFormat) -> AISongSourceFile,
    /** A fresh `status`; null when the refresh failed. */
    private val refreshStatus: suspend () -> AISongStatus?,
    private val sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val newId: () -> UUID = UUID::randomUUID,
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class Phase { PREPARING, UPLOADING, STARTING }

    sealed interface Outcome {
        /** Queued, generating or ready: show the job screen. */
        data class Started(val job: AISongJob) : Outcome
        /** The job failed: show [message] inline; the attempt is over. */
        data class JobFailed(val job: AISongJob, val message: String) : Outcome
        /** An error to show inline ([message] null: nothing to say, e.g. consent required). */
        data class Error(val code: String?, val message: String?) : Outcome
    }

    /** The current request id (exposed for tests). */
    var requestId: UUID = newId()
        private set
    private var file: AISongSourceFile? = null
    private var choice: AISongChoice? = null
    /** The job `create` answered with, for cancel. */
    var createdJobId: UUID? = null
        private set

    /** The style, the vocals switch or the take changed: a new request id (4.11). */
    fun choiceChanged() {
        newRequest()
    }

    private fun newRequest() {
        requestId = newId()
        createdJobId = null
    }

    /** A new request id and no exported file. */
    private fun renew() {
        newRequest()
        file?.remove()
        file = null
    }

    /** Runs one attempt. [status] is the fresh answer the tap order already checked. */
    suspend fun run(status: AISongStatus, choice: AISongChoice, onPhase: (Phase) -> Unit, onProgress: (Float) -> Unit = {}): Outcome {
        if (this.choice != null && this.choice != choice) newRequest()
        this.choice = choice
        var current = status
        var formatRetried = false
        while (true) {
            // 1. Export.
            onPhase(Phase.PREPARING)
            val source = current.source ?: return Outcome.Error("AI_SONG_UNAVAILABLE", AISongText.messageFor("AI_SONG_UNAVAILABLE"))
            val exported = file?.takeIf { it.format == source.format && it.file.isFile } ?: run {
                if (file != null) renew() // the exported file is gone: a new attempt
                try {
                    export(source.format).also { file = it }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    return Outcome.Error(null, AISongText.EXPORT_FAILED)
                }
            }
            if (exported.bytes > source.maxBytes) return finish(Outcome.Error("SOURCE_TOO_LARGE", AISongText.EXPORT_FAILED))
            if (exported.seconds < source.minSeconds - 0.25) return finish(Outcome.Error("SOURCE_TOO_SHORT", AISongText.tooShort(source.minSeconds)))
            if (exported.seconds > source.maxSeconds + 1) return finish(Outcome.Error("SOURCE_TOO_LONG", AISongText.tooLong(source.maxSeconds)))

            // 2. Create (and 3. upload + submit).
            onPhase(Phase.UPLOADING)
            val result = attemptCreateAndSubmit(current, exported, onPhase, onProgress)
            if (result is Step.FormatChanged) {
                if (formatRetried) return finish(Outcome.Error("SOURCE_FORMAT", AISongText.EXPORT_FAILED))
                formatRetried = true
                val fresh = refreshStatus() ?: return finish(Outcome.Error(null, AISongText.GENERIC))
                current = fresh
                renew()
                continue
            }
            return (result as Step.Done).outcome
        }
    }

    private sealed interface Step {
        data object FormatChanged : Step
        data class Done(val outcome: Outcome) : Step
    }

    private suspend fun attemptCreateAndSubmit(
        status: AISongStatus,
        source: AISongSourceFile,
        onPhase: (Phase) -> Unit,
        onProgress: (Float) -> Unit,
    ): Step {
        var uploadMissingRetried = false
        var expiredRetried = false
        while (true) {
            val created = try {
                createWithRetry(source)
            } catch (e: AISongException) {
                if (e.code == "SOURCE_FORMAT") return Step.FormatChanged
                return Step.Done(refusal(e, status))
            }
            createdJobId = created.job.id
            val job = if (created.job.status == AISongJobStatus.AWAITING_UPLOAD) {
                val upload = created.upload ?: return Step.Done(error(AISongException("TRY_AGAIN"), status))
                when (put(upload, source, onProgress)) {
                    PutResult.STORED -> Unit
                    PutResult.EXPIRED -> {
                        if (expiredRetried) return Step.Done(Outcome.Error(null, AISongText.UPLOAD_FAILED))
                        expiredRetried = true
                        continue // a fresh URL from create with the same request id, then PUT again
                    }
                    PutResult.FAILED -> return Step.Done(Outcome.Error(null, AISongText.UPLOAD_FAILED))
                }
                onPhase(Phase.STARTING)
                try {
                    submitWithRetry(created.job.id)
                } catch (e: AISongException) {
                    if (e.code == "UPLOAD_MISSING" && !uploadMissingRetried) {
                        uploadMissingRetried = true
                        onPhase(Phase.UPLOADING)
                        continue
                    }
                    if (e.code == null || e.code == "TRY_AGAIN") return Step.Done(Outcome.Error(e.code, AISongText.GENERIC))
                    // Any other refusal ends the attempt: a new request id next time.
                    renew()
                    return Step.Done(refusal(e, status))
                }
            } else {
                created.job // a replay of an attempt that already got further
            }
            return Step.Done(conclude(job))
        }
    }

    private fun conclude(job: AISongJob): Outcome = when (job.status) {
        AISongJobStatus.QUEUED, AISongJobStatus.GENERATING, AISongJobStatus.READY -> finish(Outcome.Started(job))
        AISongJobStatus.AWAITING_UPLOAD -> Outcome.Error(null, AISongText.GENERIC)
        AISongJobStatus.FAILED -> finish(Outcome.JobFailed(job, AISongText.failureText(job.failure, job.isFake)))
    }

    /** The attempt is over: drop the file and the request id. */
    private fun finish(outcome: Outcome): Outcome {
        renew()
        return outcome
    }

    private fun error(e: AISongException, status: AISongStatus): Outcome.Error =
        Outcome.Error(e.code, AISongText.messageFor(e.code, e.serverMessage, status))

    /**
     * A refusal from `create` or `submit`. Where the copy is built from `status` (2.15: the
     * allowance line "after a refresh", the day's reset time, the source limits) it uses a fresh
     * answer, like iOS; the answer the tap checked can be stale (another device, the failure
     * slack). Falls back to [status] when the refresh fails.
     */
    private suspend fun refusal(e: AISongException, status: AISongStatus): Outcome.Error {
        val basis = if (e.code in STATUS_COPY_CODES) refreshStatus() ?: status else status
        return error(e, basis)
    }

    /** Network failure, timeout or 5xx without a code → same request id after 1 s and 3 s. */
    private suspend fun createWithRetry(source: AISongSourceFile): AISongCreateResult {
        val waits = listOf(1_000L, 3_000L)
        var attempt = 0
        while (true) {
            try {
                return service.create(accountId, request(source))
            } catch (e: AISongException) {
                if (!e.isTransient || attempt >= waits.size) throw e
                sleep(waits[attempt++])
            }
        }
    }

    /** TRY_AGAIN / network → after 1, 2 and 4 s. */
    private suspend fun submitWithRetry(jobId: UUID): AISongJob {
        val waits = listOf(1_000L, 2_000L, 4_000L)
        var attempt = 0
        while (true) {
            try {
                return service.submit(accountId, jobId)
            } catch (e: AISongException) {
                val retryable = e.code == "TRY_AGAIN" || e.isTransient
                if (!retryable || attempt >= waits.size) throw e
                sleep(waits[attempt++])
            }
        }
    }

    private enum class PutResult { STORED, EXPIRED, FAILED }

    /** 4.7: 200/201/412 stored; 403 or past `expires_at` expired; anything else once more. */
    private suspend fun put(upload: AISongUpload, source: AISongSourceFile, onProgress: (Float) -> Unit): PutResult {
        repeat(2) {
            if (upload.expiresAt != null && now() > upload.expiresAt.toEpochMilli()) return PutResult.EXPIRED
            val status = try {
                service.upload(upload, source.file, onProgress)
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                -1
            } catch (_: Exception) {
                -1
            }
            when {
                status == 200 || status == 201 || status == 412 -> return PutResult.STORED
                status == 403 -> return PutResult.EXPIRED
                upload.expiresAt != null && now() > upload.expiresAt.toEpochMilli() -> return PutResult.EXPIRED
            }
        }
        return PutResult.FAILED
    }

    private fun request(source: AISongSourceFile) = AISongCreateRequest(
        requestId = requestId,
        build = build,
        region = region,
        preset = choice?.preset,
        text = if (choice?.preset == null) choice?.text else null,
        instrumental = choice?.instrumental ?: true,
        sourceId = sourceId,
        format = source.format,
        bytes = source.bytes,
        seconds = source.seconds,
    )

    /**
     * Cancel during preparing or uploading (2.9), the synchronous half: call it right after
     * cancelling the attempt's coroutine. Drops the request id and the file and returns the job
     * `create` answered with, if any, for [abandon]. Synchronous so that a new attempt started
     * straight after can never see the old request id.
     */
    fun cancel(): UUID? {
        val job = createdJobId
        renew()
        return job
    }

    /** Closes a reservation after [cancel] (`delete`); failures are ignored (it expires anyway). */
    suspend fun abandon(job: UUID) {
        try {
            service.delete(accountId, job)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** [cancel] then [abandon], for callers that can wait. */
    suspend fun cancelled() {
        cancel()?.let { abandon(it) }
    }

    /** The sheet closed: drop the file. */
    fun close() {
        file?.remove()
        file = null
    }

    private companion object {
        /** Codes whose copy is built from `status` (2.15), so a refusal refreshes it first. */
        val STATUS_COPY_CODES = setOf("ALLOWANCE_USED", "DAILY_CAP", "SOURCE_TOO_SHORT", "SOURCE_TOO_LONG")
    }
}

/**
 * How a watched job is polled (2.10): every `poll_seconds` clamped to 3…30, the wait doubled
 * after a failed call up to 30 s; after three failures in a row the "can't check" line shows,
 * and the next success removes it. Pure.
 */
class AISongPollPolicy(pollSeconds: Int) {
    val baseMillis: Long = pollSeconds.coerceIn(3, 30) * 1000L
    var failures: Int = 0
        private set
    var nextWaitMillis: Long = baseMillis
        private set

    val showsCantCheck: Boolean get() = failures >= 3

    fun succeeded() {
        failures = 0
        nextWaitMillis = baseMillis
    }

    fun failed() {
        failures += 1
        nextWaitMillis = (nextWaitMillis * 2).coerceAtMost(30_000L)
    }
}

/**
 * Polls one job until it is ready or failed (or the caller's coroutine is cancelled when the
 * screen goes away). [onUpdate] gets every answer and whether to show the "can't check" line.
 */
suspend fun pollAISongJob(
    service: AISongService,
    accountId: UUID,
    jobId: UUID,
    pollSeconds: Int,
    sleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    onUpdate: (job: AISongJob?, cantCheck: Boolean) -> Unit,
): AISongJob? {
    val policy = AISongPollPolicy(pollSeconds)
    while (true) {
        sleep(policy.nextWaitMillis)
        val job = try {
            service.get(accountId, jobId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: AISongException) {
            if (e.code == "NOT_FOUND") {
                onUpdate(null, false)
                return null
            }
            null
        }
        if (job == null) {
            policy.failed()
            onUpdate(null, policy.showsCantCheck)
            continue
        }
        policy.succeeded()
        onUpdate(job, false)
        if (!job.status.isActive) return job
    }
}
