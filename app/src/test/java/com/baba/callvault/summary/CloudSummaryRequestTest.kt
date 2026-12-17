/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.summary

import com.baba.callvault.transcription.cloud.CloudError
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

/** The OpenRouter chat request a summary pass sends, and how its answer is read. No network. */
@RunWith(RobolectricTestRunner::class) // for a real org.json
@Config(sdk = [35])
class CloudSummaryRequestTest {

    private fun body(withTags: Boolean = false) =
        JSONObject(CloudSummaryRequest.body("anthropic/claude-haiku-5.5", "Summarise this.", 1_600, withTags))

    private fun schemaOf(body: JSONObject): JSONObject =
        body.getJSONObject("response_format").getJSONObject("json_schema").getJSONObject("schema")

    private fun JSONArray.strings(): List<String> = List(length()) { getString(it) }

    @Test
    fun `body asks for strict json schema with the six keys`() {
        val format = body().getJSONObject("response_format")
        assertEquals("json_schema", format.getString("type"))
        val jsonSchema = format.getJSONObject("json_schema")
        assertEquals("call_summary", jsonSchema.getString("name"))
        assertTrue(jsonSchema.getBoolean("strict"))

        val schema = jsonSchema.getJSONObject("schema")
        assertEquals("object", schema.getString("type"))
        assertFalse(schema.getBoolean("additionalProperties"))
        assertEquals(SIX_KEYS, schema.getJSONArray("required").strings())
        val properties = schema.getJSONObject("properties")
        assertEquals(SIX_KEYS, properties.keys().asSequence().toList())
        listOf("intent", "summary").forEach { assertEquals("string", properties.getJSONObject(it).getString("type")) }
        LIST_KEYS.forEach { key ->
            val list = properties.getJSONObject(key)
            assertEquals("array", list.getString("type"))
            assertEquals("string", list.getJSONObject("items").getString("type"))
            assertEquals(SummaryGrammar.MAX_LIST_ITEMS, list.getInt("maxItems"))
        }
    }

    @Test
    fun `body adds tags only when asked`() {
        assertFalse(schemaOf(body(withTags = false)).getJSONObject("properties").has("tags"))
        assertFalse("tags" in schemaOf(body(withTags = false)).getJSONArray("required").strings())

        val schema = schemaOf(body(withTags = true))
        val tags = schema.getJSONObject("properties").getJSONObject("tags")
        assertEquals("array", tags.getString("type"))
        assertEquals("string", tags.getJSONObject("items").getString("type"))
        assertEquals(CallSummary.MAX_TAGS, tags.getInt("maxItems"))
        // Strict mode requires every property to be listed as required.
        assertEquals(SIX_KEYS + "tags", schema.getJSONArray("required").strings())
    }

    @Test
    fun `body sends no temperature, the token cap and require_parameters`() {
        val body = body()
        assertEquals("anthropic/claude-haiku-5.5", body.getString("model"))
        val message = body.getJSONArray("messages").let {
            assertEquals(1, it.length())
            it.getJSONObject(0)
        }
        assertEquals("user", message.getString("role"))
        assertEquals("Summarise this.", message.getString("content"))
        // With require_parameters, a temperature left the default model with no provider at all (404, measured 2026-12-18).
        assertFalse("temperature must not be sent", body.has("temperature"))
        assertEquals(1_600, body.getInt("max_tokens"))
        assertTrue(body.getJSONObject("provider").getBoolean("require_parameters"))
    }

    @Test
    fun `body keeps quotes and line breaks in the prompt intact`() {
        val prompt = "She said \"no\",\nthen {left}."
        val sent = JSONObject(CloudSummaryRequest.body("m", prompt, 10, withTags = false))
        assertEquals(prompt, sent.getJSONArray("messages").getJSONObject(0).getString("content"))
    }

    @Test
    fun `content strips a json code fence`() {
        val inner = """{"intent":"a","summary":"b"}"""
        assertEquals(inner, CloudSummaryRequest.content(reply("```json\n$inner\n```")))
        assertEquals(inner, CloudSummaryRequest.content(reply("```\n$inner\n```\n")))
        assertEquals(inner, CloudSummaryRequest.content(reply("  $inner  ")))
    }

    @Test
    fun `content without choices is a rejection`() {
        assertRejected("""{"error":{"code":502,"message":"upstream"}}""")
        assertRejected("""{"choices":[]}""")
    }

    @Test
    fun `content that is null, blank or not json is a rejection`() {
        assertRejected("""{"choices":[{"message":{"role":"assistant","content":null}}]}""")
        assertRejected(reply("   "))
        assertRejected("<html>")
    }

    private fun assertRejected(raw: String) {
        try {
            CloudSummaryRequest.content(raw)
            fail("expected a rejection for $raw")
        } catch (e: CloudError) {
            assertEquals(CloudError.Kind.REJECTED, e.kind)
            assertFalse(e.isRetryable)
        }
    }

    private companion object {
        val LIST_KEYS = listOf("keyPoints", "decisions", "actionItems", "keyFacts")
        val SIX_KEYS = listOf("intent", "summary") + LIST_KEYS

        fun reply(content: String): String = JSONObject()
            .put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content))))
            .toString()
    }
}
