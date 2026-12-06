package com.handstrudel.aisong

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException
import java.util.UUID

/** The shared contract fixtures (docs/ai-songs.md Appendix A), read from the repository. */
object AISongFixtures {
    private const val PATH = "supabase/functions/_shared/ai-songs/contract-v1.json"

    val all: JsonObject by lazy {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, PATH).isFile) dir = dir.parentFile
        val file = File(dir ?: error("$PATH not found above ${System.getProperty("user.dir")}"), PATH)
        AISongContract.json.parseToJsonElement(file.readText()).jsonObject
    }

    operator fun get(name: String): JsonObject = all[name]?.jsonObject ?: error("No fixture $name")

    fun status(name: String): AISongStatus = AISongStatus.decode(get(name)) ?: error("$name did not decode")

    fun job(name: String): AISongJob = AISongJob.decode(get(name)["job"]!!.jsonObject)!!

    val JOB_ID: UUID = UUID.fromString("0b6f0c1e-6a55-4d0e-9a53-0e3f0a3f2c11")
    val DRAFT_ID: UUID = UUID.fromString("5d2c7a52-58a0-4f8d-b5f3-2b0d1f6c9e10")
}

/** A scripted [AISongService]; every call is recorded by name in [calls]. */
class FakeAISongService : AISongService {
    val calls = mutableListOf<String>()
    val createRequests = mutableListOf<AISongCreateRequest>()

    var onStatus: () -> AISongStatus = { throw AISongException(null) }
    var onCreate: (AISongCreateRequest) -> AISongCreateResult = { throw AISongException(null) }
    var onSubmit: (UUID) -> AISongJob = { throw AISongException(null) }
    var onGet: (UUID) -> AISongJob = { throw AISongException(null) }
    var onUpload: (AISongUpload) -> Int = { 200 }
    var onDelete: (UUID) -> Unit = {}

    override suspend fun status(): AISongStatus { calls += "status"; return onStatus() }
    override suspend fun acceptTerms(version: Int) { calls += "acceptTerms" }
    override suspend fun withdrawConsent() { calls += "withdrawConsent" }
    override suspend fun create(accountId: UUID, request: AISongCreateRequest): AISongCreateResult {
        calls += "create"; createRequests += request; return onCreate(request)
    }
    override suspend fun submit(accountId: UUID, jobId: UUID): AISongJob { calls += "submit"; return onSubmit(jobId) }
    override suspend fun get(accountId: UUID, jobId: UUID): AISongJob { calls += "get"; return onGet(jobId) }
    override suspend fun list(accountId: UUID, before: String?, limit: Int): AISongPage { calls += "list"; return AISongPage(emptyList(), null) }
    override suspend fun delete(accountId: UUID, jobId: UUID) { calls += "delete"; onDelete(jobId) }
    override suspend fun report(accountId: UUID, jobId: UUID, version: Int, reason: String, note: String?) { calls += "report" }
    override suspend fun upload(upload: AISongUpload, file: File, onProgress: (Float) -> Unit): Int {
        calls += "upload"; return onUpload(upload)
    }
    override suspend fun download(url: String, to: File) { throw IOException("not in tests") }
}

/** An exported source backed by a real temporary file. */
class FakeSourceFile(
    override val format: AISongFormat = AISongFormat.WAV,
    override val bytes: Long = 7_497_644,
    override val seconds: Double = 42.5,
) : AISongSourceFile {
    override val file: File = File.createTempFile("ai-song-source", ".${format.ext}").apply { deleteOnExit() }
    var removed = false
        private set
    override fun remove() { removed = true; file.delete() }
}
