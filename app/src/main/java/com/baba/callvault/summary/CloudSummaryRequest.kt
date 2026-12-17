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
import org.json.JSONException
import org.json.JSONObject

/**
 * One summary pass as an OpenRouter chat completion, and the text of its answer.
 *
 * The cloud counterpart of [SummaryGrammar]: where the phone's model is held to a GBNF grammar, a cloud model is held to a
 * strict JSON schema of the same keys in the same order, with the same list bounds. `provider.require_parameters` makes
 * OpenRouter route only to providers that honour that schema, rather than to one that would quietly ignore it.
 *
 * Built with `org.json`, never by joining strings: the prompt is a call's own words, quotes and line breaks included.
 */
object CloudSummaryRequest {

    const val CHAT_URL = "https://openrouter.ai/api/v1/chat/completions"

    /**
     * The fewest output tokens a cloud pass is given. Reasoning models spend `max_tokens` on thinking first: measured on
     * 2026-12-18, deepseek-v4.1-flash cut its answer mid-object at 600 and was whole at 2 000. The phone's budgets stay its own.
     */
    const val CLOUD_MIN_TOKENS = 8_000

    private const val SERVICE = "OpenRouter"
    private const val FENCE = "```"

    private val PROSE_KEYS = listOf("intent", "summary")
    private val LIST_KEYS = listOf("keyPoints", "decisions", "actionItems", "keyFacts")
    private const val TAGS_KEY = "tags"

    /**
     * The request body for one pass: [withTags] only for the pass whose answer is the summary (the one chunk, or the merge).
     *
     * No `temperature`: with `require_parameters` it left anthropic/claude-haiku-5.5 and openai/gpt-5.4-mini with no provider (404, measured 2026-12-18).
     */
    fun body(model: String, prompt: String, maxTokens: Int, withTags: Boolean): String = JSONObject()
        .put("model", model)
        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        .put("max_tokens", maxTokens)
        .put("provider", JSONObject().put("require_parameters", true))
        .put(
            "response_format",
            JSONObject()
                .put("type", "json_schema")
                .put("json_schema", JSONObject().put("name", "call_summary").put("strict", true).put("schema", schema(withTags))),
        )
        .toString()

    /** The [SummaryGrammar] shape as a schema. Strict mode wants every property required, so `tags` is too when it is there. */
    private fun schema(withTags: Boolean): JSONObject {
        val properties = JSONObject()
        val required = JSONArray()
        PROSE_KEYS.forEach { key ->
            properties.put(key, JSONObject().put("type", "string"))
            required.put(key)
        }
        LIST_KEYS.forEach { key ->
            properties.put(key, list(SummaryGrammar.MAX_LIST_ITEMS))
            required.put(key)
        }
        if (withTags) {
            properties.put(TAGS_KEY, list(CallSummary.MAX_TAGS))
            required.put(TAGS_KEY)
        }
        return JSONObject()
            .put("type", "object")
            .put("properties", properties)
            .put("required", required)
            .put("additionalProperties", false)
    }

    private fun list(maxItems: Int): JSONObject =
        JSONObject().put("type", "array").put("items", JSONObject().put("type", "string")).put("maxItems", maxItems)

    /**
     * The answer's text (`choices[0].message.content`), without a code fence around it: some models wrap their JSON in
     * ```` ```json ```` even under a schema. A reply with no choices, no message or no text is a refusal of this pass.
     *
     * @throws CloudError of kind [CloudError.Kind.REJECTED], with our own words; never the reply's.
     */
    fun content(reply: String): String {
        val text = try {
            val message = JSONObject(reply).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
            // optString would turn a JSON null into the word "null".
            message?.takeUnless { it.isNull("content") }?.optString("content")
        } catch (_: JSONException) {
            null
        }
        val unfenced = text?.let(::unfenced)
        if (unfenced.isNullOrBlank()) throw CloudError(CloudError.Kind.REJECTED, "$SERVICE answered without a summary.")
        return unfenced
    }

    /** [text] trimmed, and without an opening ```` ``` ```` (with its language word) and a closing one. */
    private fun unfenced(text: String): String {
        val trimmed = text.trim()
        if (!trimmed.startsWith(FENCE)) return trimmed
        val opened = trimmed.removePrefix(FENCE)
        val lineEnd = opened.indexOf('\n')
        val inner = if (lineEnd >= 0) opened.substring(lineEnd + 1) else opened.dropWhile { it.isLetter() }
        return inner.trimEnd().removeSuffix(FENCE).trim()
    }
}
