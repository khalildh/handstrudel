package com.handstrudel.aisong

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.UUID

/** The client algorithm of docs/ai-songs.md 4.11, and polling (2.10), with fakes and an injected clock. */
class AISongCreateRunnerTest {
    private val account = UUID.fromString("11111111-aaaa-1111-1111-111111111111")
    private val status = AISongFixtures.status("status_signed_in")
    private val created = AISongCreateResult.decode(AISongFixtures["create_response"])!!
    private val queued = AISongCreateResult.decode(AISongFixtures["create_response_replay_after_upload"])!!.job
    private val choice = AISongChoice(preset = "lofi", text = null, instrumental = true)

    private class Run(
        val service: FakeAISongService = FakeAISongService(),
        var now: Long = Instant.parse("2026-12-10T18:05:00Z").toEpochMilli(),
        var fresh: AISongStatus? = null,
    ) {
        val sleeps = mutableListOf<Long>()
        val exports = mutableListOf<FakeSourceFile>()
        val phases = mutableListOf<AISongCreateRunner.Phase>()
        var ids = 0
        var exportFails = false

        val runner = AISongCreateRunner(
            service = service,
            accountId = UUID.fromString("11111111-aaaa-1111-1111-111111111111"),
            build = 12,
            region = null,
            sourceId = AISongFixtures.DRAFT_ID,
            export = { format ->
                if (exportFails) throw IllegalStateException("codec")
                FakeSourceFile(format).also { exports += it }
            },
            refreshStatus = { fresh },
            sleep = { sleeps += it },
            newId = { ids += 1; UUID(0, ids.toLong()) },
            now = { now },
        )

        fun go(status: AISongStatus, choice: AISongChoice) = runBlocking { runner.run(status, choice, { phases += it }) }
    }

    @Test fun happyPath() {
        val r = Run()
        r.service.onCreate = { created }
        r.service.onSubmit = { queued }
        val outcome = r.go(status, choice)
        assertEquals(AISongCreateRunner.Outcome.Started(queued), outcome)
        assertEquals(listOf("create", "upload", "submit"), r.service.calls)
        assertEquals(
            listOf(AISongCreateRunner.Phase.PREPARING, AISongCreateRunner.Phase.UPLOADING, AISongCreateRunner.Phase.STARTING),
            r.phases,
        )
        val request = r.service.createRequests.single()
        assertEquals("lofi", request.preset)
        assertNull(request.text)
        assertEquals(AISongFixtures.DRAFT_ID, request.sourceId)
        assertEquals(AISongFormat.WAV, request.format)
        assertEquals(7_497_644L, request.bytes)
        assertEquals("android", request.platform)
        assertTrue("the file is dropped when the attempt ends", r.exports.single().removed)
        assertNotEquals("a new request id for the next attempt", request.requestId, r.runner.requestId)
    }

    @Test fun ownTextIsSentWithoutAPreset() {
        val r = Run()
        r.service.onCreate = { created }
        r.service.onSubmit = { queued }
        r.go(status, AISongChoice(preset = null, text = "dreamy synth pop", instrumental = false))
        val request = r.service.createRequests.single()
        assertNull(request.preset)
        assertEquals("dreamy synth pop", request.text)
        assertFalse(request.instrumental)
    }

    @Test fun networkFailuresReplayCreateWithTheSameId() {
        val r = Run()
        var n = 0
        r.service.onCreate = { if (n++ < 2) throw AISongException(null, httpStatus = 503) else created }
        r.service.onSubmit = { queued }
        assertTrue(r.go(status, choice) is AISongCreateRunner.Outcome.Started)
        assertEquals(listOf(1_000L, 3_000L), r.sleeps)
        assertEquals(1, r.service.createRequests.map { it.requestId }.toSet().size)
        assertEquals(3, r.service.createRequests.size)
    }

    @Test fun createGivesUpAfterTwoRetries() {
        val r = Run()
        r.service.onCreate = { throw AISongException(null) }
        val outcome = r.go(status, choice) as AISongCreateRunner.Outcome.Error
        assertEquals(AISongText.GENERIC, outcome.message)
        assertEquals(3, r.service.createRequests.size)
        val id = r.service.createRequests.first().requestId
        // The same choice tapped again keeps the request id: the server replays it.
        r.go(status, choice)
        assertEquals(id, r.service.createRequests.last().requestId)
    }

    @Test fun aReplayThatGotFurtherSkipsTheUpload() {
        val r = Run()
        r.service.onCreate = { AISongCreateResult(queued, null) }
        assertEquals(AISongCreateRunner.Outcome.Started(queued), r.go(status, choice))
        assertEquals(listOf("create"), r.service.calls)
    }

    @Test fun preconditionFailedCountsAsStored() {
        val r = Run()
        r.service.onCreate = { created }
        r.service.onUpload = { 412 }
        r.service.onSubmit = { queued }
        assertTrue(r.go(status, choice) is AISongCreateRunner.Outcome.Started)
        assertEquals(listOf("create", "upload", "submit"), r.service.calls)
    }

    @Test fun anExpiredLinkCreatesOnceMoreWithTheSameId() {
        val r = Run()
        r.service.onCreate = { created }
        var puts = 0
        r.service.onUpload = { if (puts++ == 0) 403 else 200 }
        r.service.onSubmit = { queued }
        assertTrue(r.go(status, choice) is AISongCreateRunner.Outcome.Started)
        assertEquals(listOf("create", "upload", "create", "upload", "submit"), r.service.calls)
        assertEquals(1, r.service.createRequests.map { it.requestId }.toSet().size)
    }

    @Test fun anExpiredLinkTwiceIsAnUploadFailure() {
        val r = Run()
        r.service.onCreate = { created }
        r.service.onUpload = { 403 }
        val outcome = r.go(status, choice) as AISongCreateRunner.Outcome.Error
        assertEquals(AISongText.UPLOAD_FAILED, outcome.message)
        assertEquals(listOf("create", "upload", "create", "upload"), r.service.calls)
    }

    @Test fun aLinkPastItsExpiryIsNotUsed() {
        val r = Run(now = Instant.parse("2026-12-10T18:15:00Z").toEpochMilli())
        r.service.onCreate = { created }
        val outcome = r.go(status, choice) as AISongCreateRunner.Outcome.Error
        assertEquals(AISongText.UPLOAD_FAILED, outcome.message)
        assertEquals("no PUT with an expired link", listOf("create", "create"), r.service.calls)
    }

    @Test fun anotherPutFailureIsTriedOnceMore() {
        val r = Run()
        r.service.onCreate = { created }
        var puts = 0
        r.service.onUpload = { if (puts++ == 0) 500 else 201 }
        r.service.onSubmit = { queued }
        assertTrue(r.go(status, choice) is AISongCreateRunner.Outcome.Started)
        assertEquals(listOf("create", "upload", "upload", "submit"), r.service.calls)

        val fails = Run()
        fails.service.onCreate = { created }
        fails.service.onUpload = { 500 }
        assertEquals(AISongText.UPLOAD_FAILED, (fails.go(status, choice) as AISongCreateRunner.Outcome.Error).message)
        assertEquals(listOf("create", "upload", "upload"), fails.service.calls)
    }

    @Test fun uploadMissingUploadsAgainOnce() {
        val r = Run()
        r.service.onCreate = { created }
        var submits = 0
        r.service.onSubmit = { if (submits++ == 0) throw AISongException("UPLOAD_MISSING", httpStatus = 409) else queued }
        assertTrue(r.go(status, choice) is AISongCreateRunner.Outcome.Started)
        assertEquals(listOf("create", "upload", "submit", "create", "upload", "submit"), r.service.calls)
    }

    @Test fun submitRetriesTryAgain() {
        val r = Run()
        r.service.onCreate = { created }
        var submits = 0
        r.service.onSubmit = { if (submits++ < 3) throw AISongException("TRY_AGAIN", httpStatus = 503) else queued }
        assertTrue(r.go(status, choice) is AISongCreateRunner.Outcome.Started)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), r.sleeps)
    }

    @Test fun aRefusedSubmitMakesANewRequestId() {
        val r = Run()
        r.service.onCreate = { created }
        r.service.onSubmit = { throw AISongException("STYLE_BLOCKED", httpStatus = 422) }
        val outcome = r.go(status, choice) as AISongCreateRunner.Outcome.Error
        assertEquals("STYLE_BLOCKED", outcome.code)
        assertEquals(AISongText.messageFor("STYLE_BLOCKED"), outcome.message)
        val first = r.service.createRequests.single().requestId
        r.service.onSubmit = { queued }
        r.go(status, choice)
        assertNotEquals(first, r.service.createRequests.last().requestId)
    }

    @Test fun aChangedChoiceMakesANewRequestId() {
        val r = Run()
        r.service.onCreate = { throw AISongException(null) }
        r.go(status, choice)
        val first = r.service.createRequests.first().requestId
        r.go(status, choice.copy(instrumental = false))
        assertNotEquals(first, r.service.createRequests.last().requestId)
        val second = r.service.createRequests.last().requestId
        r.runner.choiceChanged()
        r.go(status, choice.copy(instrumental = false))
        assertNotEquals(second, r.service.createRequests.last().requestId)
    }

    @Test fun aChangedFormatIsRetriedOnceAfterARefresh() {
        val m4a = status.copy(source = status.source!!.copy(format = AISongFormat.M4A, contentType = "audio/mp4"))
        val r = Run(fresh = m4a)
        var creates = 0
        r.service.onCreate = { if (creates++ == 0) throw AISongException("SOURCE_FORMAT", httpStatus = 422) else AISongCreateResult(queued, null) }
        assertTrue(r.go(status, choice) is AISongCreateRunner.Outcome.Started)
        assertEquals(listOf(AISongFormat.WAV, AISongFormat.M4A), r.service.createRequests.map { it.format })
        assertNotEquals(r.service.createRequests[0].requestId, r.service.createRequests[1].requestId)
        assertEquals(listOf(AISongFormat.WAV, AISongFormat.M4A), r.exports.map { it.format })

        val twice = Run(fresh = m4a)
        twice.service.onCreate = { throw AISongException("SOURCE_FORMAT", httpStatus = 422) }
        assertEquals("SOURCE_FORMAT", (twice.go(status, choice) as AISongCreateRunner.Outcome.Error).code)
        assertEquals(2, twice.service.createRequests.size)
    }

    @Test fun aSourceOutsideTheLimitsIsNotSent() {
        val r = Run()
        val tight = status.copy(source = status.source!!.copy(maxSeconds = 30.0))
        val outcome = r.go(tight, choice) as AISongCreateRunner.Outcome.Error
        assertEquals("SOURCE_TOO_LONG", outcome.code)
        assertEquals(AISongText.tooLong(30.0), outcome.message)
        assertTrue(r.service.calls.isEmpty())

        val small = status.copy(source = status.source!!.copy(maxBytes = 1_000))
        assertEquals("SOURCE_TOO_LARGE", (r.go(small, choice) as AISongCreateRunner.Outcome.Error).code)
    }

    @Test fun anExportFailureSaysSo() {
        val r = Run()
        r.exportFails = true
        assertEquals(AISongCreateRunner.Outcome.Error(null, AISongText.EXPORT_FAILED), r.go(status, choice))
        assertTrue(r.service.calls.isEmpty())
    }

    @Test fun aFailedJobEndsTheAttempt() {
        val failed = AISongFixtures.job("get_response_failed")
        val r = Run()
        r.service.onCreate = { AISongCreateResult(failed, null) }
        assertEquals(AISongCreateRunner.Outcome.JobFailed(failed, AISongText.failureText("rejected", false)), r.go(status, choice))
    }

    @Test fun cancelClosesTheReservation() {
        val r = Run()
        r.service.onCreate = { created }
        r.service.onUpload = { 500 }
        r.go(status, choice)
        assertEquals(AISongFixtures.JOB_ID, r.runner.createdJobId)
        runBlocking { r.runner.cancelled() }
        assertEquals("delete", r.service.calls.last())
        assertNull(r.runner.createdJobId)

        val none = Run()
        runBlocking { none.runner.cancelled() }
        assertTrue("nothing reserved, nothing to delete", none.service.calls.isEmpty())
    }

    @Test fun cancelIsSynchronousAndTheDeleteCanRunElsewhere() {
        val r = Run()
        r.service.onCreate = { created }
        r.service.onUpload = { 500 }
        r.go(status, choice)
        val before = r.runner.requestId
        // The sheet cancels on the main thread and runs the delete in a scope that outlives the page.
        assertEquals(AISongFixtures.JOB_ID, r.runner.cancel())
        assertNotEquals("a new attempt straight after never reuses the old id", before, r.runner.requestId)
        assertNull(r.runner.createdJobId)
        assertTrue("the exported file is dropped", r.exports.single().removed)
        assertFalse("nothing sent yet", "delete" in r.service.calls)
        r.service.onDelete = { throw AISongException(null) }
        runBlocking { r.runner.abandon(AISongFixtures.JOB_ID) }
        assertEquals("a failed delete is ignored", "delete", r.service.calls.last())
        assertNull("nothing left to close", r.runner.cancel())
    }

    // ---- Refusals whose copy depends on status (2.15) ----

    private fun withAllowance(remaining: Int, used: Int) =
        status.copy(allowance = status.allowance!!.copy(limit = 3, used = used, remaining = remaining))

    @Test fun allowanceUsedIsWordedFromAFreshStatus() {
        // The tap checked a status that still had songs left; another device used the last one.
        val stale = withAllowance(remaining = 2, used = 1)
        val r = Run(fresh = withAllowance(remaining = 0, used = 3))
        r.service.onCreate = { throw AISongException("ALLOWANCE_USED", httpStatus = 429) }
        val outcome = r.go(stale, choice) as AISongCreateRunner.Outcome.Error
        assertEquals("ALLOWANCE_USED", outcome.code)
        assertEquals(AISongText.messageFor("ALLOWANCE_USED", null, r.fresh), outcome.message)
        assertTrue(outcome.message!!, outcome.message!!.startsWith("You've made your 3 AI songs for this month."))
        assertFalse(outcome.message!!.contains("left this month"))
    }

    @Test fun aFailedRefreshFallsBackToTheStatusItHad() {
        val stale = withAllowance(remaining = 2, used = 1)
        val r = Run(fresh = null)
        r.service.onCreate = { throw AISongException("ALLOWANCE_USED", httpStatus = 429) }
        val outcome = r.go(stale, choice) as AISongCreateRunner.Outcome.Error
        assertEquals(AISongText.messageFor("ALLOWANCE_USED", null, stale), outcome.message)
    }

    @Test fun aDailyCapFromSubmitUsesTheFreshResetTime() {
        val fresh = status.copy(dailyResetsAt = Instant.parse("2026-12-11T00:00:00Z"))
        val r = Run(fresh = fresh)
        r.service.onCreate = { created }
        r.service.onSubmit = { throw AISongException("DAILY_CAP", httpStatus = 429) }
        val outcome = r.go(status.copy(dailyResetsAt = null), choice) as AISongCreateRunner.Outcome.Error
        assertEquals(AISongText.messageFor("DAILY_CAP", null, fresh), outcome.message)
    }

    @Test fun otherRefusalsDoNotWaitForARefresh() {
        var refreshes = 0
        val service = FakeAISongService().apply { onCreate = { throw AISongException("STYLE_BLOCKED", httpStatus = 422) } }
        val runner = AISongCreateRunner(
            service = service, accountId = account, build = 12, region = null, sourceId = null,
            export = { FakeSourceFile(it) }, refreshStatus = { refreshes++; status }, sleep = {},
        )
        runBlocking { runner.run(status, choice, {}) }
        assertEquals(0, refreshes)
    }

    @Test fun closeDropsTheFile() {
        val r = Run()
        r.service.onCreate = { throw AISongException(null) }
        r.go(status, choice)
        assertFalse(r.exports.single().removed)
        r.runner.close()
        assertTrue(r.exports.single().removed)
    }

    // ---- Polling (2.10) ----

    @Test fun pollPolicyClampsAndBacksOff() {
        assertEquals(3_000L, AISongPollPolicy(1).baseMillis)
        assertEquals(30_000L, AISongPollPolicy(120).baseMillis)
        val p = AISongPollPolicy(5)
        assertEquals(5_000L, p.nextWaitMillis)
        p.failed(); assertEquals(10_000L, p.nextWaitMillis); assertFalse(p.showsCantCheck)
        p.failed(); assertEquals(20_000L, p.nextWaitMillis); assertFalse(p.showsCantCheck)
        p.failed(); assertEquals(30_000L, p.nextWaitMillis); assertTrue("three failures in a row", p.showsCantCheck)
        p.failed(); assertEquals(30_000L, p.nextWaitMillis)
        p.succeeded()
        assertEquals(5_000L, p.nextWaitMillis)
        assertFalse(p.showsCantCheck)
    }

    @Test fun pollingUntilReady() = runBlocking {
        val service = FakeAISongService()
        val ready = AISongFixtures.job("get_response_ready")
        val generating = AISongFixtures.job("get_response_generating")
        var n = 0
        service.onGet = {
            when (n++) {
                0, 1, 2 -> throw AISongException(null)
                3 -> generating
                else -> ready
            }
        }
        val sleeps = mutableListOf<Long>()
        val updates = mutableListOf<Pair<AISongJob?, Boolean>>()
        val result = pollAISongJob(service, account, AISongFixtures.JOB_ID, 5, sleep = { sleeps += it }) { job, cant -> updates += job to cant }
        assertEquals(ready, result)
        assertEquals(listOf(5_000L, 10_000L, 20_000L, 30_000L, 5_000L), sleeps)
        assertEquals(listOf(false, false, true, false, false), updates.map { it.second })
    }

    @Test fun pollingStopsWhenTheJobIsGone() = runBlocking {
        val service = FakeAISongService()
        service.onGet = { throw AISongException("NOT_FOUND", httpStatus = 404) }
        assertNull(pollAISongJob(service, account, AISongFixtures.JOB_ID, 5, sleep = {}) { _, _ -> })
        assertEquals(1, service.calls.size)
    }
}
