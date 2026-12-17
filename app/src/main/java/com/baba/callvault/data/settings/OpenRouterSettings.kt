/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.data.settings

import android.content.Context
import com.baba.callvault.data.AppPreferences
import com.baba.callvault.transcription.cloud.OpenRouterCatalog
import com.baba.callvault.transcription.cloud.OpenRouterModel
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Who writes the call summary. */
enum class SummaryService(val key: String) { ON_DEVICE("on_device"), OPENROUTER("openrouter") }

/** The OpenRouter choices and the stored model lists, in the app's shared preferences file. */
class OpenRouterSettings(context: Context) {

    private val prefs = context.getSharedPreferences(AppPreferences.PREFS_FILE, Context.MODE_PRIVATE)

    var transcriptionModel: String
        get() = prefs.getString(TRANSCRIPTION_MODEL_KEY, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_TRANSCRIPTION_MODEL
        set(value) = prefs.edit().putString(TRANSCRIPTION_MODEL_KEY, value).apply()

    var summaryModel: String
        get() = prefs.getString(SUMMARY_MODEL_KEY, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_SUMMARY_MODEL
        set(value) = prefs.edit().putString(SUMMARY_MODEL_KEY, value).apply()

    var summaryService: SummaryService
        get() = SummaryService.entries.firstOrNull { it.key == prefs.getString(SUMMARY_SERVICE_KEY, null) } ?: SummaryService.ON_DEVICE
        set(value) = prefs.edit().putString(SUMMARY_SERVICE_KEY, value.key).apply()

    var summaryConsent: Boolean
        get() = prefs.getBoolean(SUMMARY_CONSENT_KEY, false)
        set(value) = prefs.edit().putBoolean(SUMMARY_CONSENT_KEY, value).apply()

    var summaryMobileData: Boolean
        get() = prefs.getBoolean(SUMMARY_MOBILE_DATA_KEY, false)
        set(value) = prefs.edit().putBoolean(SUMMARY_MOBILE_DATA_KEY, value).apply()

    /** The list stored by the last good fetch, or null when none is stored (or it cannot be read). */
    fun cachedModels(kind: OpenRouterCatalog.Kind): List<OpenRouterModel>? {
        val raw = prefs.getString(modelsKey(kind), null) ?: return null
        return try {
            val array = JSONArray(raw)
            List(array.length()) { array.getJSONObject(it).let { o -> OpenRouterModel(o.getString("id"), o.getString("name")) } }
        } catch (_: JSONException) {
            null
        }
    }

    fun storeModels(kind: OpenRouterCatalog.Kind, models: List<OpenRouterModel>) {
        val array = JSONArray()
        models.forEach { array.put(JSONObject().put("id", it.id).put("name", it.name)) }
        prefs.edit().putString(modelsKey(kind), array.toString()).apply()
    }

    private fun modelsKey(kind: OpenRouterCatalog.Kind) = when (kind) {
        OpenRouterCatalog.Kind.TRANSCRIPTION -> "openrouter_models_transcription"
        OpenRouterCatalog.Kind.SUMMARY -> "openrouter_models_summary"
    }

    companion object {
        const val TRANSCRIPTION_MODEL_KEY = "openrouter_transcription_model"
        const val DEFAULT_TRANSCRIPTION_MODEL = "microsoft/mai-transcribe-2"
        const val DEFAULT_SUMMARY_MODEL = "anthropic/claude-haiku-5.5"
        private const val SUMMARY_MODEL_KEY = "openrouter_summary_model"
        private const val SUMMARY_SERVICE_KEY = "openrouter_summary_service"
        private const val SUMMARY_CONSENT_KEY = "openrouter_summary_consent"
        private const val SUMMARY_MOBILE_DATA_KEY = "openrouter_summary_mobile_data"
    }
}
