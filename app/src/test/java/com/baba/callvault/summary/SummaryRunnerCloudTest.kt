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
import com.baba.callvault.data.transcripts.db.TranscriptDatabase
import com.baba.callvault.testing.IsolatedDbRule
import com.baba.callvault.transcription.cloud.CloudError
import com.baba.callvault.transcription.cloud.HttpPoster
import com.baba.callvault.transcription.cloud.HttpReply
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The shared pipeline (chunks, merge, tags, store) driven by [CloudSummaryHost] over a fake [HttpPoster]: the cloud host is only a
 * different way to generate, so a long call is still parts plus a merge, and a refusal stores nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SummaryRunnerCloudTest {

    @get:Rule
    val isolatedDb = IsolatedDbRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    /** Answers a pass by what its request asks for: the merge (tags in its schema) or a part. */
    private class Chat(private val status: Int = 200, private val mergeStatus: Int = status) : HttpPoster {
        val bodies = mutableListOf<JSONObject>()
        override fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply {
            val sent = JSONObject(body.toString(Charsets.UTF_8))
            bodies += sent
            val refusal = if (sent.asksForTags()) mergeStatus else status
            if (refusal != 200) return HttpReply(refusal, "", errorBody = """{"error":{"message":"refused"}}""")
            val answer = if (sent.asksForTags()) SummaryTestKit.json("The whole call", listOf("Plumbing")) else SummaryTestKit.json("part")
            // Wrapped in a fence on purpose: a model does that even under json_schema.
            return HttpReply(200, reply("```json\n$answer\n```"))
        }
    }

    @Before
    fun setUp() = runBlocking {
        // 70 000 characters: more than one 60 000-character cloud chunk, so two parts and a merge.
        SummaryTestKit.giveTranscript(context, CALL, List(7) { "x".repeat(10_000) })
    }

    @After
    fun tearDown() = runBlocking {
        TranscriptDatabase.get(context).transcriptDao().deleteFor(CALL)
        TranscriptDatabase.get(context).summaryDao().deleteFor(CALL)
    }

    private fun runner(chat: Chat) =
        SummaryRunner(context, CloudSummaryHost(MODEL, KEY, chat), wasAborted = { false }, chunkChars = SummaryRouting.CLOUD_CHUNK_CHARS)

    @Test
    fun `a long call is two cloud parts and a merge that asks for tags`() = runBlocking {
        val chat = Chat()
        val runner = runner(chat)

        val summary = runner.run(CALL, ENGINE_ID, "", "en", now = 3L)

        assertEquals("two parts and one merge", 3, chat.bodies.size)
        chat.bodies.take(2).forEach { assertFalse("a part asked for tags", it.asksForTags()) }
        assertTrue("the merge must ask for tags", chat.bodies.last().asksForTags())
        assertTrue("the last pass must be the merge", chat.bodies.last().prompt().contains("consecutive parts"))
        assertEquals("The whole call", summary?.intent)
        assertEquals(SummaryRunner.Outcome.STORED, runner.outcome)
        val stored = TranscriptDatabase.get(context).summaryDao().summary(CALL)!!
        assertEquals(listOf("Plumbing"), CallSummary.parse(stored.document)?.tags)
        assertEquals(ENGINE_ID, stored.model)
    }

    @Test
    fun `a refused merge falls back to the parts that were already paid for`() = runBlocking {
        val chat = Chat(mergeStatus = 400)
        val runner = runner(chat)

        val summary = runner.run(CALL, ENGINE_ID, "", "en", now = 3L)

        assertEquals("two parts and the refused merge", 3, chat.bodies.size)
        assertTrue(chat.bodies.last().asksForTags())
        assertEquals("the parts' own intent", "part", summary?.intent)
        assertEquals(SummaryRunner.Outcome.STORED, runner.outcome)
        val stored = TranscriptDatabase.get(context).summaryDao().summary(CALL)!!
        assertEquals("part", CallSummary.parse(stored.document)?.intent)
        assertEquals(ENGINE_ID, stored.model)
    }

    @Test
    fun `a refused key stores nothing`() = runBlocking {
        val chat = Chat(status = 401)
        val runner = runner(chat)

        try {
            runner.run(CALL, ENGINE_ID, "", "en", now = 3L)
            fail("expected the refusal to reach the worker")
        } catch (e: CloudError) {
            assertEquals(CloudError.Kind.BAD_KEY, e.kind)
        }

        assertEquals("the first refusal ends the run", 1, chat.bodies.size)
        assertNotEquals(SummaryRunner.Outcome.STORED, runner.outcome)
        assertNull(TranscriptDatabase.get(context).summaryDao().summary(CALL))
    }

    private companion object {
        const val CALL = "call.ogg"
        const val MODEL = "anthropic/claude-haiku-5.5"
        const val KEY = "sk-or-v1-test-key-0123456789"
        const val ENGINE_ID = "cloud:openrouter/$MODEL"

        fun JSONObject.asksForTags(): Boolean =
            getJSONObject("response_format").getJSONObject("json_schema").getJSONObject("schema").getJSONObject("properties").has("tags")

        fun JSONObject.prompt(): String = getJSONArray("messages").getJSONObject(0).getString("content")

        fun reply(content: String) = JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", content))))
            .toString()
    }
}
