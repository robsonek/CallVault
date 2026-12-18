/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.transcription.cloud

import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.summary.CloudSummaryRequest
import com.baba.callvault.summary.SummaryRouting
import java.io.IOException
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class OpenRouterModel(val id: String, val name: String)

/** The models OpenRouter offers for the two jobs the app sends there: transcription and summaries. */
object OpenRouterCatalog {

    /**
     * The shortest context a summary model may have (ruling R17, 2026-12-18): a pass sends a chunk of up to
     * [SummaryRouting.CLOUD_CHUNK_CHARS] characters with its prompt, and asks for at least [CloudSummaryRequest.CLOUD_MIN_TOKENS] back.
     */
    const val MIN_CONTEXT_TOKENS = 48_000

    enum class Kind(val url: String) {
        TRANSCRIPTION("https://openrouter.ai/api/v1/audio/transcriptions/models"),
        SUMMARY("https://openrouter.ai/api/v1/models"),
    }

    /**
     * The models of [json] that suit [kind], each id once (the picker keys its rows by id), sorted by name. Throws
     * [JSONException] when [json] is not a model list.
     */
    fun parse(kind: Kind, json: String): List<OpenRouterModel> {
        val trimmed = json.trim()
        val array = if (trimmed.startsWith("[")) JSONArray(trimmed) else JSONObject(trimmed).getJSONArray("data")
        val models = ArrayList<OpenRouterModel>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
            val suits = when (kind) {
                Kind.TRANSCRIPTION -> returnsTimings(item)
                Kind.SUMMARY -> summarises(item, id)
            }
            if (suits) models += OpenRouterModel(id, item.optString("name").ifBlank { id })
        }
        return models.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }

    private fun returnsTimings(item: JSONObject): Boolean {
        val outputs = item.optJSONArray("output_modalities") ?: return false
        for (i in 0 until outputs.length()) {
            val output = outputs.optJSONObject(i) ?: continue
            if (output.optString("type") != "transcription") continue
            val params = output.optJSONObject("supported_parameters") ?: continue
            val formats = params.optJSONObject("response_format")?.optJSONArray("values").strings()
            val granularities = params.optJSONObject("timestamp_granularities")?.optJSONObject("items")?.optJSONArray("values").strings()
            if ("verbose_json" in formats && ("segment" in granularities || "word" in granularities)) return true
        }
        return false
    }

    /**
     * A text-to-text model with structured outputs that the summary request can use: its output cap (when it states one) at least
     * the [CloudSummaryRequest.CLOUD_MIN_TOKENS] every pass asks for, and a context of at least [MIN_CONTEXT_TOKENS]. No rule on
     * `max_tokens` in `supported_parameters`: models that do not list it still accept it (measured 2026-12-18, ruling R17).
     */
    private fun summarises(item: JSONObject, id: String): Boolean {
        if (id.endsWith(":batch") || id.startsWith("~")) return false
        val architecture = item.optJSONObject("architecture") ?: return false
        val outputCap = item.optJSONObject("top_provider")?.takeUnless { it.isNull("max_completion_tokens") }
            ?.optLong("max_completion_tokens", Long.MAX_VALUE) ?: Long.MAX_VALUE
        return "text" in architecture.optJSONArray("input_modalities").strings() &&
            architecture.optJSONArray("output_modalities").strings() == listOf("text") &&
            "structured_outputs" in item.optJSONArray("supported_parameters").strings() &&
            outputCap >= CloudSummaryRequest.CLOUD_MIN_TOKENS &&
            item.optLong("context_length", 0L) >= MIN_CONTEXT_TOKENS
    }

    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { optString(it) }

    /**
     * Blocking (call from IO). The stored list unless [refresh] or none is stored; otherwise fetches, parses, stores and
     * returns. When the fetch fails (network, status, refusal, unreadable or empty list) the stored list, else [IOException].
     */
    @Throws(IOException::class)
    fun load(settings: OpenRouterSettings, kind: Kind, refresh: Boolean, http: HttpGetter = UrlConnectionGetter()): List<OpenRouterModel> {
        val stored = settings.cachedModels(kind)
        if (stored != null && !refresh) return stored
        val fetched = try {
            val reply = http.get(kind.url)
            if (reply.status !in 200..299) throw IOException("Model list answered ${reply.status}")
            parse(kind, reply.body).also { if (it.isEmpty()) throw IOException("Model list is empty") }
        } catch (e: IOException) {
            return stored ?: throw e
        } catch (e: JSONException) {
            return stored ?: throw IOException("Model list is not readable", e)
        }
        settings.storeModels(kind, fetched)
        return fetched
    }
}
