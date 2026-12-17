/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.summary

import com.baba.callvault.transcription.RunEngine
import com.baba.callvault.transcription.RunKind
import com.baba.callvault.transcription.RunToken
import com.baba.callvault.transcription.cloud.CloudError
import com.baba.callvault.transcription.cloud.HttpPoster
import com.baba.callvault.transcription.cloud.HttpReply
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [CloudSummaryHost] over a fake [HttpPoster]: what one summary pass sends to OpenRouter, and how a refusal ends. */
@RunWith(RobolectricTestRunner::class) // for a real org.json
@Config(sdk = [35])
class CloudSummaryHostTest {

    private class Post(val url: String, val headers: Map<String, String>, val body: JSONObject)

    private class FakePoster(private val answer: () -> HttpReply = { ok(ANSWER) }) : HttpPoster {
        val posts = mutableListOf<Post>()
        override fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply {
            posts += Post(url, headers, JSONObject(body.toString(Charsets.UTF_8)))
            return answer()
        }
    }

    private fun generate(host: CloudSummaryHost, grammar: String? = SummaryGrammar.JSON): String = runBlocking {
        var out = ""
        host.run("/ignored/model/path") { session ->
            out = session.generate("Summarise this.", 1_600, grammar)
            null
        }
        out
    }

    private fun failure(host: CloudSummaryHost): CloudError = try {
        generate(host)
        fail("expected a CloudError")
        error("unreachable")
    } catch (e: CloudError) {
        e
    }

    @Test
    fun `generate posts to the chat route with the key as bearer`() {
        val poster = FakePoster()

        val answer = generate(CloudSummaryHost(MODEL, KEY, poster))

        assertEquals(ANSWER, answer)
        val post = poster.posts.single()
        assertEquals(CloudSummaryRequest.CHAT_URL, post.url)
        assertEquals("Bearer $KEY", post.headers["Authorization"])
        assertEquals("application/json", post.headers["Content-Type"])
        assertEquals("application/json", post.headers["Accept"])
        assertEquals(MODEL, post.body.getString("model"))
        assertEquals("Summarise this.", post.body.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test
    fun `a pass is given at least the cloud token floor, so a reasoning model is not cut off`() = runBlocking {
        val poster = FakePoster()
        val host = CloudSummaryHost(MODEL, KEY, poster)

        host.run("") { session ->
            session.generate("chunk", 1_600, SummaryGrammar.JSON)
            session.generate("merge", 2_000, SummaryGrammar.JSON_WITH_TAGS)
            session.generate("bigger", 12_000, SummaryGrammar.JSON)
            null
        }

        assertEquals(
            listOf(CloudSummaryRequest.CLOUD_MIN_TOKENS, CloudSummaryRequest.CLOUD_MIN_TOKENS, 12_000),
            poster.posts.map { it.body.getInt("max_tokens") },
        )
        assertEquals(8_000, CloudSummaryRequest.CLOUD_MIN_TOKENS)
    }

    @Test
    fun `the merge grammar asks for tags`() {
        val poster = FakePoster()
        val host = CloudSummaryHost(MODEL, KEY, poster)

        generate(host, SummaryGrammar.JSON)
        generate(host, SummaryGrammar.JSON_WITH_TAGS)

        val (chunk, merge) = poster.posts.map { it.body.schemaProperties() }
        assertFalse("a chunk pass asked for tags", chunk.has("tags"))
        assertTrue("the final pass did not ask for tags", merge.has("tags"))
    }

    @Test
    fun `401 is a bad key`() {
        val e = failure(CloudSummaryHost(MODEL, KEY, FakePoster { HttpReply(401, "", errorBody = """{"error":"no auth"}""") }))

        assertEquals(CloudError.Kind.BAD_KEY, e.kind)
        assertFalse(e.isRetryable)
        assertFalse("the key reached the message", e.message.orEmpty().contains(KEY))
    }

    @Test
    fun `400 is a rejection, not a retry`() {
        listOf(400, 404).forEach { status ->
            val e = failure(CloudSummaryHost(MODEL, KEY, FakePoster { HttpReply(status, "", errorBody = """{"error":"no such model"}""") }))
            assertEquals(CloudError.Kind.REJECTED, e.kind)
            assertFalse(e.isRetryable)
            assertEquals(status, e.httpStatus)
        }
    }

    @Test
    fun `an IOException is a retryable network error`() {
        listOf(IOException("no route"), SocketTimeoutException("Read timed out")).forEach { cause ->
            val e = failure(CloudSummaryHost(MODEL, KEY, FakePoster { throw cause }))
            assertEquals(CloudError.Kind.RETRY_LATER, e.kind)
            assertTrue(e.isRetryable)
        }
    }

    @Test
    fun `a key that cannot travel in a header is refused before anything is sent`() {
        listOf("sk-or-v1-\nInjected: yes", "sk ör", "   ").forEach { bad ->
            val poster = FakePoster()
            val e = failure(CloudSummaryHost(MODEL, bad, poster))
            assertTrue(e.kind == CloudError.Kind.BAD_KEY || e.kind == CloudError.Kind.NOT_SET_UP)
            assertTrue("a malformed key reached the poster", poster.posts.isEmpty())
            assertFalse(e.isRetryable)
        }
    }

    @Test
    fun `an interrupted run sends nothing more`() = runBlocking {
        val poster = FakePoster()
        val token = RunToken(RunKind.SUMMARY, "call.ogg", RunEngine.CLOUD)
        token.interrupt(com.baba.callvault.transcription.Interrupt.UserStop)

        val answer = withContext(token) {
            var out = "unset"
            CloudSummaryHost(MODEL, KEY, poster).run("") { session ->
                out = session.generate("Summarise this.", 1_600, SummaryGrammar.JSON)
                null
            }
            out
        }

        assertEquals("", answer)
        assertTrue("a stopped run paid for another request", poster.posts.isEmpty())
    }

    @Test
    fun `the host never prints its key`() {
        assertFalse(CloudSummaryHost(MODEL, KEY, FakePoster()).toString().contains(KEY))
    }

    private fun JSONObject.schemaProperties(): JSONObject =
        getJSONObject("response_format").getJSONObject("json_schema").getJSONObject("schema").getJSONObject("properties")

    private companion object {
        const val MODEL = "anthropic/claude-haiku-5.5"
        const val KEY = "sk-or-v1-test-key-0123456789"
        const val ANSWER = """{"intent":"a","summary":"b","keyPoints":[],"decisions":[],"actionItems":[],"keyFacts":[]}"""

        fun ok(content: String) = HttpReply(
            200,
            JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("content", content)))).toString(),
        )
    }
}
