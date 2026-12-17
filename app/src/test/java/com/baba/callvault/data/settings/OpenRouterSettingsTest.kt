/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.data.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.baba.callvault.data.AppPreferences
import com.baba.callvault.transcription.cloud.OpenRouterCatalog
import com.baba.callvault.transcription.cloud.OpenRouterModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenRouterSettingsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        context.getSharedPreferences(AppPreferences.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `defaults`() {
        val s = OpenRouterSettings(context)
        assertEquals("microsoft/mai-transcribe-2", s.transcriptionModel)
        assertEquals("anthropic/claude-haiku-5.5", s.summaryModel)
        assertEquals(SummaryService.ON_DEVICE, s.summaryService)
        assertFalse(s.summaryConsent)
        assertFalse(s.summaryMobileData)
    }

    @Test
    fun `every field is stored and read back`() {
        OpenRouterSettings(context).apply {
            transcriptionModel = "elevenlabs/scribe-v2"
            summaryModel = "x/y"
            summaryService = SummaryService.OPENROUTER
            summaryConsent = true
            summaryMobileData = true
        }
        val s = OpenRouterSettings(context)
        assertEquals("elevenlabs/scribe-v2", s.transcriptionModel)
        assertEquals("x/y", s.summaryModel)
        assertEquals(SummaryService.OPENROUTER, s.summaryService)
        assertTrue(s.summaryConsent)
        assertTrue(s.summaryMobileData)
        val raw = context.getSharedPreferences(AppPreferences.PREFS_FILE, Context.MODE_PRIVATE)
        assertEquals("elevenlabs/scribe-v2", raw.getString(OpenRouterSettings.TRANSCRIPTION_MODEL_KEY, null))
    }

    @Test
    fun `models round-trip per kind`() {
        val s = OpenRouterSettings(context)
        assertNull(s.cachedModels(OpenRouterCatalog.Kind.SUMMARY))
        val list = listOf(OpenRouterModel("a/b", "A \"B\""), OpenRouterModel("c/d", "C D"))
        s.storeModels(OpenRouterCatalog.Kind.SUMMARY, list)
        assertEquals(list, OpenRouterSettings(context).cachedModels(OpenRouterCatalog.Kind.SUMMARY))
        assertNull(s.cachedModels(OpenRouterCatalog.Kind.TRANSCRIPTION))
    }
}
