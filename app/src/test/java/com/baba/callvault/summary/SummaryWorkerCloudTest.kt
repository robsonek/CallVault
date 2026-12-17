/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.summary

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.workDataOf
import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.data.transcripts.db.TranscriptDatabase
import com.baba.callvault.testing.IsolatedDbRule
import com.baba.callvault.transcription.HeavyModelPermit
import com.baba.callvault.transcription.RunEngine
import com.baba.callvault.transcription.RunKind
import com.baba.callvault.transcription.RunToken
import com.baba.callvault.transcription.TranscriptionDeferrals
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

    private class Chat(private val answer: () -> HttpReply) : HttpPoster {
        var posts = 0
        override fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply {
            posts++
            return answer()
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
    fun `a refused key fails the card and is never retried`() = runBlocking {
        assertFailsOnce(Chat { HttpReply(401, "", errorBody = """{"error":{"message":"No auth credentials found"}}""") })
    }

    @Test
    fun `a model OpenRouter no longer has fails the card and is never retried`() = runBlocking {
        assertFailsOnce(Chat { HttpReply(404, "", errorBody = """{"error":{"message":"No endpoints found"}}""") })
        assertFailsOnce(Chat { HttpReply(400, "", errorBody = """{"error":{"message":"not a valid model ID"}}""") })
    }

    @Test
    fun `no connection fails the card too, never a paid retry loop`() = runBlocking {
        assertFailsOnce(Chat { throw IOException("Unable to resolve host") })
        assertFailsOnce(Chat { HttpReply(503, "", retryAfter = "30") })
    }

    /** One request, then `failure(no-summary)` with no reason (the card's Failed), nothing stored, and the chosen model kept. */
    private suspend fun assertFailsOnce(chat: Chat) {
        OpenRouterSettings(context).summaryModel = MODEL
        useCloud(chat)
        val worker = SummaryTestKit.worker(context, CALL)

        val result = worker.doWork()

        assertEquals(ListenableWorker.Result.failure(workDataOf(SummaryWorker.KEY_ERROR to SummaryWorker.ERROR_NO_SUMMARY)), result)
        assertEquals("one request, no retry inside the run", 1, chat.posts)
        assertNull("a refusal was recorded as a deferral", TranscriptionDeferrals.summaryLastCause(context, worker.id))
        assertNull(TranscriptDatabase.get(context).summaryDao().summary(CALL))
        assertEquals("the chosen model must not change", MODEL, OpenRouterSettings(context).summaryModel)
    }

    private companion object {
        const val CALL = "call.ogg"
        const val MODEL = "anthropic/claude-haiku-5.5"
        const val KEY = "sk-or-v1-test-key-0123456789"

        fun ok(content: String) = HttpReply(
            200,
            JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", content)))).toString(),
        )
    }
}
