/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.summary

import android.content.Context
import androidx.annotation.VisibleForTesting
import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.data.settings.SummaryService
import com.baba.callvault.transcription.cloud.CloudKeyStore
import com.baba.callvault.transcription.cloud.TranscriptionService
import com.baba.callvault.transcription.model.ModelRepository

/**
 * Who writes a summary: the phone's own model, or an OpenRouter chat model.
 *
 * OpenRouter only when the user chose it for summaries, agreed to send call text there, and has saved an OpenRouter key; the phone
 * otherwise. Blocking (the key is read through the Keystore): call off the main thread.
 */
object SummaryRouting {

    /**
     * A cloud chunk, in characters. A chat model reads far more than the phone's 4k-token window, so a call is cut ten times less
     * often ([SummaryChunking.DEFAULT_MAX_CHARS] is for the phone), and a long call is still parts plus a merge.
     */
    const val CLOUD_CHUNK_CHARS = 60_000

    /** The OpenRouter host to summarise with, or null for the phone. */
    fun cloudHost(context: Context): CloudSummaryHost? {
        val settings = OpenRouterSettings(context)
        // Settings before the key: the on-device path never reads the Keystore.
        if (settings.summaryService != SummaryService.OPENROUTER || !settings.summaryConsent) return null
        val key = keyOf(context)?.takeIf { it.isNotBlank() } ?: return null
        return CloudSummaryHost(settings.summaryModel, key)
    }

    /** Whether a summary can be written now: OpenRouter is set up, or the phone's summariser is downloaded. */
    fun isReady(context: Context): Boolean = cloudHost(context) != null || ModelRepository.isInstalled(context, SummaryModel.DEFAULT)

    /** What a summary written now is stored as: `cloud:openrouter/<model>` with OpenRouter, else null (the phone's model id). */
    fun engineId(context: Context): String? = cloudHost(context)?.engineId

    /** The saved OpenRouter key. A test seam: Robolectric has no Keystore. */
    @VisibleForTesting
    internal var keyOf: (Context) -> String? = ::savedKey

    @VisibleForTesting
    internal fun resetForTest() {
        keyOf = ::savedKey
    }

    private fun savedKey(context: Context): String? = CloudKeyStore(context).get(TranscriptionService.OPENROUTER)
}
