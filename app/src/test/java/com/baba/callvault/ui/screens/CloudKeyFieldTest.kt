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
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.baba.callvault.R
import com.baba.callvault.transcription.cloud.CloudKeySaver
import com.baba.callvault.transcription.cloud.TranscriptionService
import com.baba.callvault.ui.theme.CallVaultTheme
import java.util.concurrent.ConcurrentHashMap
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The transcription and summary rows can both show the OpenRouter key: the two fields must always agree. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CloudKeyFieldTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = ConcurrentHashMap<TranscriptionService, String>()
    // In memory, never the shared saver: Robolectric has no Keystore, and the shared one outlives the test.
    private val saver = CloudKeySaver(write = { s, k -> store[s] = k }, read = { store[it] })

    private fun fieldText(index: Int): String? =
        rule.onAllNodes(hasSetTextAction()).fetchSemanticsNodes()[index].config
            .getOrNull(SemanticsProperties.EditableText)?.text

    /** Both fields' keys shown in clear, once the stored key has loaded into both. */
    private fun showTwoFields(stored: String) {
        store[TranscriptionService.OPENROUTER] = stored
        rule.setContent {
            CallVaultTheme(darkTheme = false) {
                Column {
                    CloudKeyField(TranscriptionService.OPENROUTER, keySaver = saver)
                    CloudKeyField(TranscriptionService.OPENROUTER, keySaver = saver)
                }
            }
        }
        val show = context.getString(R.string.transcription_cloud_key_show)
        repeat(2) { rule.onAllNodesWithContentDescription(show)[0].performClick() }
        // Loaded on the saver's IO queue, which Compose idling does not wait for.
        rule.waitUntil(WAIT_MS) { fieldText(0) == stored && fieldText(1) == stored }
    }

    @Test
    fun `a key typed in one field shows in the other`() {
        showTwoFields(stored = "")
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("sk-or-new")
        rule.waitUntil(WAIT_MS) { fieldText(1) == "sk-or-new" }
        assertEquals("sk-or-new", fieldText(0))
    }

    @Test
    fun `editing the other field starts from the new key, not the old one`() {
        showTwoFields(stored = "sk-or-old")
        rule.onAllNodes(hasSetTextAction())[0].performTextReplacement("sk-or-new")
        rule.waitUntil(WAIT_MS) { fieldText(1) == "sk-or-new" }
        rule.onAllNodes(hasSetTextAction())[1].performTextInput("2")
        // Where the "2" lands depends on the cursor; what matters is that it is added to the new key.
        val edited = fieldText(1).orEmpty()
        assertEquals("sk-or-new", edited.replace("2", ""))
        rule.waitUntil(WAIT_MS) { fieldText(0) == edited }
        assertEquals(edited, saver.current(TranscriptionService.OPENROUTER).value)
    }

    @Test
    fun `a restored page shows the key hidden again`() {
        store[TranscriptionService.OPENROUTER] = "sk-or-secret"
        val restoration = StateRestorationTester(rule)
        restoration.setContent {
            CallVaultTheme(darkTheme = false) { CloudKeyField(TranscriptionService.OPENROUTER, keySaver = saver) }
        }
        val show = context.getString(R.string.transcription_cloud_key_show)
        val hide = context.getString(R.string.transcription_cloud_key_hide)
        rule.onNodeWithContentDescription(show).performClick()
        rule.waitUntil(WAIT_MS) { fieldText(0) == "sk-or-secret" }
        rule.onNodeWithContentDescription(hide).assertExists()

        // Rotation, or the process coming back: the page must not open with the key in clear.
        restoration.emulateSavedInstanceStateRestore()

        rule.onNodeWithContentDescription(show).assertExists()
        rule.onAllNodesWithContentDescription(hide).assertCountEquals(0)
    }

    private companion object {
        // The first test in a fork loads Compose and Material classes while it waits.
        const val WAIT_MS = 10_000L
    }
}
