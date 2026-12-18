/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.summary

import android.content.Context
import android.os.PowerManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.workDataOf
import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.data.transcripts.db.TranscriptDatabase
import com.baba.callvault.services.recording.CallActivity.AudioModeRead
import com.baba.callvault.services.recording.CallActivity.CallSignals
import com.baba.callvault.testing.IsolatedDbRule
import com.baba.callvault.transcription.HeavyModelPermit
import com.baba.callvault.transcription.RunEngine
import com.baba.callvault.transcription.RunKind
import com.baba.callvault.transcription.RunToken
import com.baba.callvault.transcription.RunYield
import com.baba.callvault.transcription.TranscriptionDeferrals
import com.baba.callvault.transcription.cloud.CloudError
import com.baba.callvault.transcription.cloud.HttpPoster
import com.baba.callvault.transcription.cloud.HttpReply
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The real [SummaryWorker] with an OpenRouter host over a fake [HttpPoster]: a cloud summary needs neither the downloaded model nor
 * the heavy-model permit, and every refusal (a bad key, a model that is gone, no network) ends the card as Failed, never a retry —
 * each try is a paid request.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SummaryWorkerCloudTest {

    @get:Rule
    val isolatedDb = IsolatedDbRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var foregrounds = 0

    /** Answers with [answer], given the 1-based number of this request. */
    private class Chat(private val answer: (Int) -> HttpReply) : HttpPoster {
        var posts = 0
        override fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply {
            posts++
            return answer(posts)
        }
    }

    private fun useCloud(chat: Chat) {
        SummaryWorker.cloudHostOf = { CloudSummaryHost(MODEL, KEY, chat) }
    }

    @Before
    fun setUp() {
        SummaryTestKit.reset(context)
        SummaryTestKit.present(CALL)
        SummaryWorker.foregroundHook = { foregrounds++ }
        // No downloaded summariser on this phone.
        SummaryWorker.modelPathOf = { _, _ -> null }
        // On Wi-Fi unless a test says otherwise; never Robolectric's own idea of the network.
        SummaryWorker.unmeteredNowOf = { true }
        runBlocking { SummaryTestKit.giveTranscript(context, CALL) }
    }

    @After
    fun tearDown() = SummaryTestKit.reset(context)

    @Test
    fun `a cloud summary runs without the downloaded model`() = runBlocking {
        val chat = Chat { ok(SummaryTestKit.json("Chasing an invoice")) }
        useCloud(chat)

        val result = SummaryTestKit.worker(context, CALL).doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals(1, chat.posts)
        assertEquals(1, foregrounds)
        val stored = TranscriptDatabase.get(context).summaryDao().summary(CALL)!!
        assertEquals("Chasing an invoice", CallSummary.parse(stored.document)?.intent)
        assertEquals("cloud:openrouter/$MODEL", stored.model)
    }

    @Test
    fun `a cloud summary does not wait for the heavy-model permit`() = runBlocking {
        val chat = Chat { ok(SummaryTestKit.json("While a transcription runs")) }
        useCloud(chat)
        val holder = RunToken(RunKind.SWEEP, "other.ogg", RunEngine.ON_DEVICE)
        check(HeavyModelPermit.tryAcquire(holder))
        try {
            val worker = SummaryTestKit.worker(context, CALL)

            assertEquals(ListenableWorker.Result.success(), worker.doWork())
            assertEquals(1, chat.posts)
            assertNull("a cloud summary was deferred for the permit", TranscriptionDeferrals.summaryLastCause(context, worker.id))
            assertEquals("the cloud run took the permit from its holder", holder, HeavyModelPermit.holder.value)
        } finally {
            HeavyModelPermit.release(holder)
        }
    }

    @Test
    fun `a call that starts during a cloud run does not stop it, and each pass is sent once`() = runBlocking {
        // Two parts and a merge. The call starts while the first part is in flight, and the run's ticker looks every few ms.
        SummaryTestKit.giveTranscript(context, CALL, List(7) { "x".repeat(10_000) })
        SummaryWorker.pollMs = 5L
        val chat = Chat {
            RunYield.reader = { _, _ -> inACall() }
            if (it == 1) Thread.sleep(CALL_WINDOW_MS)
            ok(SummaryTestKit.json("Kept through the call", listOf("Plumbing")))
        }
        useCloud(chat)
        val worker = SummaryTestKit.worker(context, CALL)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.success(), result)
        assertEquals("one request per pass: two parts and a merge", 3, chat.posts)
        assertNull("a cloud run was deferred for the call", TranscriptionDeferrals.summaryLastCause(context, worker.id))
        assertEquals("Kept through the call", CallSummary.parse(TranscriptDatabase.get(context).summaryDao().summary(CALL)!!.document)?.intent)
    }

    @Test
    fun `a call before a cloud run still defers it, before anything is sent`() = runBlocking {
        RunYield.reader = { _, _ -> inACall() }
        val chat = Chat { ok(SummaryTestKit.json("never")) }
        useCloud(chat)
        val worker = SummaryTestKit.worker(context, CALL)

        assertEquals(ListenableWorker.Result.retry(), worker.doWork())
        assertEquals(0, chat.posts)
        assertEquals(TranscriptionDeferrals.Cause.YIELD, TranscriptionDeferrals.summaryLastCause(context, worker.id))
    }

    @Test
    fun `a refused key fails the card and is never retried`() = runBlocking {
        assertFailsOnce(Chat { HttpReply(401, "", errorBody = """{"error":{"message":"No auth credentials found"}}""") }, CloudError.Kind.BAD_KEY)
    }

    @Test
    fun `a model OpenRouter no longer has fails the card and is never retried`() = runBlocking {
        assertFailsOnce(Chat { HttpReply(404, "", errorBody = """{"error":{"message":"No endpoints found"}}""") }, CloudError.Kind.REJECTED)
        assertFailsOnce(Chat { HttpReply(400, "", errorBody = """{"error":{"message":"not a valid model ID"}}""") }, CloudError.Kind.REJECTED)
    }

    @Test
    fun `no connection fails the card too, never a paid retry loop`() = runBlocking {
        assertFailsOnce(Chat { throw IOException("Unable to resolve host") }, CloudError.Kind.RETRY_LATER)
        assertFailsOnce(Chat { HttpReply(503, "", retryAfter = "30") }, CloudError.Kind.RETRY_LATER)
    }

    @Test
    fun `with mobile data off, a cloud summary on a metered network or none sends nothing and waits`() = runBlocking {
        // A summary queued for the phone has no network rule; OpenRouter was turned on while it waited. Unknown is not Wi-Fi.
        for (unmetered in listOf(false, null)) {
            val chat = Chat { ok(SummaryTestKit.json("never")) }
            useCloud(chat)
            SummaryWorker.unmeteredNowOf = { unmetered }
            val worker = SummaryTestKit.worker(context, CALL)

            val result = worker.doWork()

            assertEquals("network read $unmetered", ListenableWorker.Result.retry(), result)
            assertEquals("the transcript went out over mobile data", 0, chat.posts)
            assertEquals("the notification was posted for a summary that could not run", 0, foregrounds)
            assertEquals(TranscriptionDeferrals.Cause.SYSTEM_STOP, TranscriptionDeferrals.summaryLastCause(context, worker.id))
            assertEquals(1, TranscriptionDeferrals.summaryCountOrNull(context, worker.id))
            assertNull(TranscriptDatabase.get(context).summaryDao().summary(CALL))
        }
    }

    @Test
    fun `with mobile data off, a cloud summary on an unmetered network runs`() = runBlocking {
        val chat = Chat { ok(SummaryTestKit.json("Over Wi-Fi")) }
        useCloud(chat)
        SummaryWorker.unmeteredNowOf = { true }

        assertEquals(ListenableWorker.Result.success(), SummaryTestKit.worker(context, CALL).doWork())
        assertEquals(1, chat.posts)
        assertEquals("Over Wi-Fi", CallSummary.parse(TranscriptDatabase.get(context).summaryDao().summary(CALL)!!.document)?.intent)
    }

    @Test
    fun `with mobile data allowed, a cloud summary runs on a metered network`() = runBlocking {
        OpenRouterSettings(context).summaryMobileData = true
        val chat = Chat { ok(SummaryTestKit.json("Over mobile data")) }
        useCloud(chat)
        SummaryWorker.unmeteredNowOf = { false }

        assertEquals(ListenableWorker.Result.success(), SummaryTestKit.worker(context, CALL).doWork())
        assertEquals(1, chat.posts)
        assertEquals("Over mobile data", CallSummary.parse(TranscriptDatabase.get(context).summaryDao().summary(CALL)!!.document)?.intent)
    }

    @Test
    fun `the phone's model is never held for the network`() = runBlocking {
        SummaryWorker.cloudHostOf = { null }
        SummaryWorker.modelPathOf = { _, _ -> "/not/read" }
        SummaryWorker.runnerFactory = { SummaryRunner(it, SummaryTestKit.FakeHost(answer = { SummaryTestKit.json("On the phone") })) }
        SummaryWorker.unmeteredNowOf = { false }

        assertEquals(ListenableWorker.Result.success(), SummaryTestKit.worker(context, CALL).doWork())
        assertEquals("On the phone", CallSummary.parse(TranscriptDatabase.get(context).summaryDao().summary(CALL)!!.document)?.intent)
    }

    /**
     * One request, then `failure(no-summary)` with no reason (the card's Failed) and the refusal's [kind] for the card to name,
     * nothing stored, and the chosen model kept.
     */
    private suspend fun assertFailsOnce(chat: Chat, kind: CloudError.Kind) {
        OpenRouterSettings(context).summaryModel = MODEL
        useCloud(chat)
        val worker = SummaryTestKit.worker(context, CALL)

        val result = worker.doWork()

        val output = workDataOf(SummaryWorker.KEY_ERROR to SummaryWorker.ERROR_NO_SUMMARY, SummaryWorker.KEY_CLOUD_KIND to kind.name)
        assertEquals(ListenableWorker.Result.failure(output), result)
        assertEquals("one request, no retry inside the run", 1, chat.posts)
        assertNull("a refusal was recorded as a deferral", TranscriptionDeferrals.summaryLastCause(context, worker.id))
        assertNull(TranscriptDatabase.get(context).summaryDao().summary(CALL))
        assertEquals("the chosen model must not change", MODEL, OpenRouterSettings(context).summaryModel)
    }

    private companion object {
        const val CALL = "call.ogg"
        const val MODEL = "anthropic/claude-haiku-5.5"
        const val KEY = "sk-or-v1-test-key-0123456789"

        /** Long enough for many ticks at a 5 ms poll; the phone's ticker would yield within the first few. */
        const val CALL_WINDOW_MS = 300L

        /** A phone call in progress, as the yield watch reads it. */
        fun inACall() = RunYield.Reading(
            CallSignals(true, false, AudioModeRead.NOT_NORMAL, false, false, false, false),
            PowerManager.THERMAL_STATUS_NONE, false, true, 1, 0L,
        )

        fun ok(content: String) = HttpReply(
            200,
            JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", content)))).toString(),
        )
    }
}
