/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.ui.screens

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.baba.callvault.R
import com.baba.callvault.data.AppPreferences
import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.data.settings.SummaryService
import com.baba.callvault.ui.theme.CallVaultTheme
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SummaryServiceRowsTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val onDevice = context.getString(R.string.summary_where_on_device)
    private val openRouter = context.getString(R.string.summary_where_openrouter)
    private val consentTitle = context.getString(R.string.summary_cloud_consent_title)

    @Before
    @After
    fun clearPrefs() {
        context.getSharedPreferences(AppPreferences.PREFS_FILE, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun stored() = OpenRouterSettings(context)

    /** The settings are read on a real IO thread, which Compose idling does not wait for. */
    private fun waitUntilShown(matcher: SemanticsMatcher) =
        rule.waitUntil(WAIT_MS) { rule.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }

    /** In a Column, as on the Settings screen: at the root the rows would be stacked on top of each other and steal the taps. */
    private fun show() {
        rule.setContent { CallVaultTheme(darkTheme = false) { Column { SummaryServiceRows(updateTrigger = 0) } } }
    }

    /** Shows the rows with "On this phone" read and selected, then taps OpenRouter. */
    private fun chooseOpenRouter() {
        show()
        waitUntilShown(hasText(onDevice) and isSelected())
        rule.onNodeWithText(openRouter).performClick()
        rule.waitForIdle()
    }

    @Test
    fun `choosing openrouter asks for consent first`() {
        stored().summaryModel = "openai/gpt-5.4-mini"
        chooseOpenRouter()
        rule.onNodeWithText(consentTitle).assertExists()
        // The body names the stored model, the one the transcripts would go to.
        rule.onNodeWithText(context.getString(R.string.summary_cloud_consent_body, "openai/gpt-5.4-mini")).assertExists()
        assertEquals(SummaryService.ON_DEVICE, stored().summaryService)
        assertFalse(stored().summaryConsent)
    }

    @Test
    fun `cancelling the consent keeps on this phone`() {
        chooseOpenRouter()
        rule.onNodeWithText(context.getString(R.string.general_cancel)).performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText(consentTitle).assertCountEquals(0)
        rule.onAllNodes(hasText(onDevice) and isSelected()).assertCountEquals(1)
        rule.onAllNodesWithText(context.getString(R.string.openrouter_model_label)).assertCountEquals(0)
        assertEquals(SummaryService.ON_DEVICE, stored().summaryService)
        assertFalse(stored().summaryConsent)
    }

    @Test
    fun `confirming stores openrouter and consent`() {
        chooseOpenRouter()
        rule.onNodeWithText(context.getString(R.string.transcription_cloud_consent_confirm, "OpenRouter")).performClick()
        // Written on IO: wait for the store, not for Compose.
        rule.waitUntil(WAIT_MS) { stored().summaryService == SummaryService.OPENROUTER && stored().summaryConsent }
        rule.onAllNodesWithText(consentTitle).assertCountEquals(0)
        rule.onAllNodes(hasText(openRouter) and isSelected()).assertCountEquals(1)
    }

    @Test
    fun `the model row shows the stored summary model`() {
        stored().apply {
            summaryService = SummaryService.OPENROUTER
            summaryConsent = true
            summaryModel = "openai/gpt-5.4-mini"
        }
        show()
        waitUntilShown(hasText("openai/gpt-5.4-mini"))
        rule.onNodeWithText(context.getString(R.string.openrouter_model_label)).assertExists()
        rule.onNodeWithText(context.getString(R.string.transcription_cloud_key_label, "OpenRouter")).assertExists()
    }

    @Test
    fun `choosing on this phone stores it at once and keeps the consent`() {
        stored().apply {
            summaryService = SummaryService.OPENROUTER
            summaryConsent = true
        }
        show()
        waitUntilShown(hasText(openRouter) and isSelected())
        rule.onNodeWithText(onDevice).performClick()
        rule.waitUntil(WAIT_MS) { stored().summaryService == SummaryService.ON_DEVICE }
        assertTrue(stored().summaryConsent)
        rule.onAllNodesWithText(consentTitle).assertCountEquals(0)
    }

    @Test
    fun `the settings line says openrouter when it writes the summaries`() {
        stored().apply {
            summaryService = SummaryService.OPENROUTER
            summaryConsent = true
        }
        val preferences = AppPreferences(context)
        rule.setContent {
            CallVaultTheme(darkTheme = false) {
                Text(groupSummaryText(SettingsGroup.TRANSCRIPTION_AND_SUMMARIES, preferences, 0, false, mockk(relaxed = true)))
            }
        }
        // Read on IO, like the rows.
        rule.waitUntil(WAIT_MS) { rule.onAllNodesWithText(openRouter, substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithText(context.getString(R.string.settings_summary_not_downloaded), substring = true).assertCountEquals(0)
    }

    private companion object {
        // The first test in a fork loads Compose and Material classes while it waits: 5 s was measured too tight for it.
        const val WAIT_MS = 10_000L
    }
}
