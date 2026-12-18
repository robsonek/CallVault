/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.transcription.cloud

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baba.callvault.data.AppPreferences
import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.summary.CloudSummaryRequest
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenRouterCatalogTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var settings: OpenRouterSettings

    @Before
    fun setUp() {
        context.getSharedPreferences(AppPreferences.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
        settings = OpenRouterSettings(context)
    }

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("cloud/$name")!!.use { it.readBytes().toString(Charsets.UTF_8) }

    private class CountingGetter(private val reply: () -> HttpReply) : HttpGetter {
        var calls = 0
        override fun get(url: String): HttpReply {
            calls++
            return reply()
        }
    }

    private val transcription get() = fixture("openrouter-transcription-models.json")
    private val chat get() = fixture("openrouter-chat-models.json")

    @Test
    fun `transcription keeps only models that return timings`() {
        val ids = OpenRouterCatalog.parse(OpenRouterCatalog.Kind.TRANSCRIPTION, transcription).map { it.id }
        assertTrue("elevenlabs/scribe-v2" in ids)
        assertTrue("microsoft/mai-transcribe-2" in ids)
        assertFalse("openai/gpt-transcribe" in ids)
        assertFalse("google/gemini-3.5-transcribe" in ids)
    }

    @Test
    fun `transcription also reads a bare array`() {
        val array = org.json.JSONObject(transcription).getJSONArray("data").toString()
        assertEquals(2, OpenRouterCatalog.parse(OpenRouterCatalog.Kind.TRANSCRIPTION, array).size)
    }

    @Test
    fun `summary keeps text models with structured outputs and drops batch variants`() {
        val ids = OpenRouterCatalog.parse(OpenRouterCatalog.Kind.SUMMARY, chat).map { it.id }
        assertEquals(setOf("anthropic/claude-haiku-5.5", "mistralai/mistral-5-flash", "qwen/qwen-4-plus"), ids.toSet())
    }

    @Test
    fun `summary drops a model whose output cap is under the cloud floor`() {
        val ids = OpenRouterCatalog.parse(OpenRouterCatalog.Kind.SUMMARY, chat).map { it.id }
        assertFalse("max_completion_tokens 4096", "openai/gpt-5-nano-small-out" in ids)
    }

    @Test
    fun `summary drops a model whose context is too short for a cloud chunk`() {
        val ids = OpenRouterCatalog.parse(OpenRouterCatalog.Kind.SUMMARY, chat).map { it.id }
        assertFalse("context_length 32768", "meta-llama/llama-5-8b-short" in ids)
    }

    @Test
    fun `summary keeps a model with no stated output cap`() {
        val ids = OpenRouterCatalog.parse(OpenRouterCatalog.Kind.SUMMARY, chat).map { it.id }
        assertTrue("max_completion_tokens null", "qwen/qwen-4-plus" in ids)
        assertTrue("no top_provider at all", "mistralai/mistral-5-flash" in ids)
    }

    @Test
    fun `the output cap and the context are compared at their floors`() {
        fun model(id: String, context: Int, cap: Int) = JSONObject()
            .put("id", id)
            .put("context_length", context)
            .put("top_provider", JSONObject().put("max_completion_tokens", cap))
            .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("text")))
            .put("supported_parameters", JSONArray().put("structured_outputs"))
        val floor = CloudSummaryRequest.CLOUD_MIN_TOKENS
        val context = OpenRouterCatalog.MIN_CONTEXT_TOKENS
        val list = JSONObject().put(
            "data",
            JSONArray()
                .put(model("at/floor", context, floor))
                .put(model("under/cap", context, floor - 1))
                .put(model("under/context", context - 1, floor)),
        ).toString()
        assertEquals(listOf("at/floor"), OpenRouterCatalog.parse(OpenRouterCatalog.Kind.SUMMARY, list).map { it.id })
    }

    @Test
    fun `a model listed twice is offered once`() {
        // The picker keys its rows by id: a repeated id would crash it.
        val chatTwice = JSONObject(chat).getJSONArray("data").let { rows ->
            JSONArray().apply { repeat(2) { for (i in 0 until rows.length()) put(rows.get(i)) } }
        }.toString()
        val summary = OpenRouterCatalog.parse(OpenRouterCatalog.Kind.SUMMARY, chatTwice).map { it.id }
        assertEquals(summary.distinct(), summary)
        assertEquals(3, summary.size)
        val transcriptionTwice = JSONObject(transcription).getJSONArray("data").let { rows ->
            JSONArray().apply { repeat(2) { for (i in 0 until rows.length()) put(rows.get(i)) } }
        }.toString()
        val heard = OpenRouterCatalog.parse(OpenRouterCatalog.Kind.TRANSCRIPTION, transcriptionTwice).map { it.id }
        assertEquals(heard.distinct(), heard)
        assertEquals(2, heard.size)
    }

    @Test
    fun `lists are sorted by name`() {
        val names = OpenRouterCatalog.parse(OpenRouterCatalog.Kind.SUMMARY, chat).map { it.name }
        assertEquals(names.sortedBy { it.lowercase() }, names)
        assertEquals(3, names.size)
    }

    @Test
    fun `load uses the stored list unless refreshed`() {
        val getter = CountingGetter { HttpReply(200, chat) }
        val first = OpenRouterCatalog.load(settings, OpenRouterCatalog.Kind.SUMMARY, refresh = false, http = getter)
        val second = OpenRouterCatalog.load(settings, OpenRouterCatalog.Kind.SUMMARY, refresh = false, http = getter)
        assertEquals(1, getter.calls)
        assertEquals(first, second)
        OpenRouterCatalog.load(settings, OpenRouterCatalog.Kind.SUMMARY, refresh = true, http = getter)
        assertEquals(2, getter.calls)
    }

    @Test
    fun `load without network and without a stored list throws IOException`() {
        val getter = CountingGetter { throw IOException("offline") }
        try {
            OpenRouterCatalog.load(settings, OpenRouterCatalog.Kind.TRANSCRIPTION, refresh = false, http = getter)
            fail("expected IOException")
        } catch (_: IOException) {
        }
        assertNull(settings.cachedModels(OpenRouterCatalog.Kind.TRANSCRIPTION))
    }

    @Test
    fun `load without network keeps the stored list`() {
        val stored = listOf(OpenRouterModel("a/b", "A B"))
        settings.storeModels(OpenRouterCatalog.Kind.SUMMARY, stored)
        val offline = CountingGetter { throw IOException("offline") }
        assertEquals(stored, OpenRouterCatalog.load(settings, OpenRouterCatalog.Kind.SUMMARY, refresh = true, http = offline))
        val bad = CountingGetter { HttpReply(503, "") }
        assertEquals(stored, OpenRouterCatalog.load(settings, OpenRouterCatalog.Kind.SUMMARY, refresh = true, http = bad))
        val junk = CountingGetter { HttpReply(200, "not json") }
        assertEquals(stored, OpenRouterCatalog.load(settings, OpenRouterCatalog.Kind.SUMMARY, refresh = true, http = junk))
        val refused = CountingGetter { HttpReply.refused(com.baba.callvault.system.net.HttpsOnly.RefusalCause.NOT_ALLOWED) }
        assertEquals(stored, OpenRouterCatalog.load(settings, OpenRouterCatalog.Kind.SUMMARY, refresh = true, http = refused))
    }
}
