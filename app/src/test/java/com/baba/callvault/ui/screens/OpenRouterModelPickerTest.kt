/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.ui.screens

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.baba.callvault.R
import com.baba.callvault.transcription.cloud.OpenRouterModel
import com.baba.callvault.ui.theme.CallVaultTheme
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OpenRouterModelPickerTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val models = listOf(
        OpenRouterModel("microsoft/mai-transcribe-2", "MAI Transcribe 2"),
        OpenRouterModel("elevenlabs/scribe-v2", "ElevenLabs Scribe v2"),
        OpenRouterModel("openai/whisper-large-v3", "Whisper Large v3"),
    )
    private val picked = mutableListOf<String>()

    private fun waitForText(text: String) =
        rule.waitUntil(WAIT_MS) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun show(
        selected: String = "microsoft/mai-transcribe-2",
        waitFor: String? = "elevenlabs/scribe-v2",
        load: suspend (Boolean) -> List<OpenRouterModel>,
    ) {
        rule.setContent {
            CallVaultTheme(darkTheme = false) {
                OpenRouterModelRow(selectedId = selected, load = load, onSelect = { picked += it })
            }
        }
        rule.onNodeWithText(selected, substring = true).performClick()
        // The load runs on a real IO thread, which Compose idling does not wait for.
        waitFor?.let { waitForText(it) }
    }

    private fun assertRowKeepsSelection(selected: String = "microsoft/mai-transcribe-2") {
        rule.onNodeWithText("Cancel").performClick()
        rule.waitForIdle()
        rule.onNodeWithText(selected).assertExists()
        assertEquals(emptyList<String>(), picked)
    }

    @Test
    fun `typing filters the list`() {
        show { models }
        rule.onNodeWithText("Search models").performTextInput("scribe")
        rule.waitForIdle()
        rule.onNodeWithText("elevenlabs/scribe-v2").assertExists()
        rule.onAllNodesWithText("openai/whisper-large-v3").assertCountEquals(0)
        rule.onAllNodesWithText("Whisper Large v3").assertCountEquals(0)
    }

    @Test
    fun `the filter ignores case and matches the name`() {
        // First in the list: the small test window composes only the top rows.
        val named = listOf(OpenRouterModel("acme/x1", "Speech Pro")) + models
        show(waitFor = "acme/x1") { named }
        rule.onNodeWithText("Search models").performTextInput("SPEECH")
        rule.waitForIdle()
        rule.onNodeWithText("acme/x1").assertExists()
        rule.onAllNodesWithText("elevenlabs/scribe-v2").assertCountEquals(0)
    }

    @Test
    fun `choosing a model reports its id`() {
        show { models }
        rule.onNodeWithText("elevenlabs/scribe-v2").performClick()
        rule.waitForIdle()
        assertEquals(listOf("elevenlabs/scribe-v2"), picked)
    }

    @Test
    fun `a failed load shows the message and keeps the selection`() {
        val message = context.getString(R.string.openrouter_model_load_failed)
        show(waitFor = message) { throw IOException("offline") }
        rule.onAllNodesWithText("elevenlabs/scribe-v2").assertCountEquals(0)
        assertRowKeepsSelection()
    }

    @Test
    fun `a refresh that fails after a good load shows the message and keeps the selection`() {
        val message = context.getString(R.string.openrouter_model_load_failed)
        show { refresh -> if (refresh) throw IOException("offline") else models }
        rule.onNodeWithText("Refresh list").performClick()
        waitForText(message)
        rule.onAllNodesWithText("elevenlabs/scribe-v2").assertCountEquals(0)
        assertRowKeepsSelection()
    }

    private companion object {
        const val WAIT_MS = 30_000L // a cold GitHub runner needed more than 5 s for the first dialog (CI run 50265045695)
    }
}
