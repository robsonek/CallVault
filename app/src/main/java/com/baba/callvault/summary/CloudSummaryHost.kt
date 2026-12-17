/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.summary

import com.baba.callvault.transcription.RunToken
import com.baba.callvault.transcription.cloud.CloudError
import com.baba.callvault.transcription.cloud.CloudTranscriptionClient
import com.baba.callvault.transcription.cloud.HttpPoster
import com.baba.callvault.transcription.cloud.RefusalWords
import com.baba.callvault.transcription.cloud.UrlConnectionPoster
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Summary passes sent to an OpenRouter chat model instead of the phone's own: the same prompts, so chunking, merging, citations
 * and dedupe stay in [SummaryRunner] and are shared.
 *
 * Nothing is loaded, so [run] ignores the model path, and nothing here touches [SummaryEngine], the native library or the
 * heavy-model permit. Every refusal is a [CloudError] thrown out of the run; the worker ends it as a failed summary, never a retry
 * (each try is a paid request).
 *
 * The key travels in the Authorization header and nowhere else: not in a message, a log line or [toString].
 */
class CloudSummaryHost(
    private val model: String,
    private val apiKey: String,
    private val http: HttpPoster = UrlConnectionPoster(readTimeoutMs = 120_000),
) : SummaryModelHost {

    /** What a summary written here is stored as: `cloud:openrouter/<model>` ([SummaryRouting.engineId]). */
    val engineId: String get() = ENGINE_PREFIX + model

    override suspend fun run(modelPath: String, block: suspend (SummarySession) -> CallSummary?): CallSummary? {
        // The run's token, read once: a stopped run never sends (and pays for) another pass, as the engine never starts one.
        val token = RunToken.current()
        return withContext(Dispatchers.IO) {
            block { prompt, maxTokens, grammar -> if (token?.isInterrupted == true) "" else generate(prompt, maxTokens, grammar) }
        }
    }

    /** One pass, blocking. @throws CloudError for every way it can fail. */
    private fun generate(prompt: String, maxTokens: Int, grammar: String?): String {
        val key = apiKey.trim()
        if (key.isEmpty()) throw CloudError.notSetUp(SERVICE)
        // A header value must be printable ASCII; anything else makes HttpURLConnection throw an exception whose message can
        // quote the header, which is the key. Refused here, in our own words.
        if (!CloudTranscriptionClient.isPlausibleKey(key)) {
            throw CloudError(CloudError.Kind.BAD_KEY, "The $SERVICE key has characters a key cannot contain. Paste it again.")
        }
        val body = CloudSummaryRequest.body(
            model, prompt, maxOf(maxTokens, CloudSummaryRequest.CLOUD_MIN_TOKENS), withTags = grammar == SummaryGrammar.JSON_WITH_TAGS,
        )
        val reply = try {
            http.post(
                CloudSummaryRequest.CHAT_URL,
                mapOf(
                    "Authorization" to "Bearer $key",
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                ),
                body.toByteArray(Charsets.UTF_8),
            )
        } catch (e: IOException) {
            throw CloudError.network(SERVICE, e)
        }
        // Nothing was sent there (a redirect to another address): waiting cannot fix it.
        reply.refusal?.let { throw CloudError(CloudError.Kind.REJECTED, RefusalWords.ENGLISH.text(it, SERVICE)) }
        if (reply.status !in HTTP_OK) throw CloudError.forHttpStatus(reply.status, SERVICE, reply.errorBody)
        return CloudSummaryRequest.content(reply.body)
    }

    /** The model only: never the key. */
    override fun toString(): String = "CloudSummaryHost(model=$model)"

    companion object {
        /** The prefix of [engineId]: the shape a cloud transcription's engine id has (`cloud:<service>/<model>`). */
        const val ENGINE_PREFIX = "cloud:openrouter/"

        private const val SERVICE = "OpenRouter"
        private val HTTP_OK = 200..299
    }
}
