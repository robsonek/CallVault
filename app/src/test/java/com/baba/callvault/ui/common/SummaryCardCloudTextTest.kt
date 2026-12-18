/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.ui.common

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.baba.callvault.R
import com.baba.callvault.transcription.cloud.CloudError
import com.baba.callvault.ui.theme.CallVaultTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the summary card says when OpenRouter writes the summary (final review, issues 2, 3 and 7): never "written on your phone",
 * why a cloud summary failed, and that a queued one is waiting for Wi-Fi.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SummaryCardCloudTextTest {
    @get:Rule val rule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private fun text(id: Int) = context.getString(id)

    private fun show(state: SummaryCardState) = rule.setContent {
        CallVaultTheme(darkTheme = false) {
            SummaryCard(state, onCreate = {}, onRedo = {}, onStop = {}, onSeek = {}, expanded = false, onExpandedChange = {})
        }
    }

    private fun assertShown(id: Int) = rule.onNodeWithText(text(id)).assertExists()
    private fun assertNotShown(id: Int) = rule.onAllNodesWithText(text(id)).assertCountEquals(0)

    @Test
    fun `a summary written by OpenRouter does not say it is written on the phone`() {
        show(SummaryCardState.Running(10, cloud = true))
        assertShown(R.string.summary_where_openrouter)
        assertNotShown(R.string.summary_card_create_subtitle)
    }

    @Test
    fun `a summary written on the phone still says so`() {
        show(SummaryCardState.Running(10))
        assertShown(R.string.summary_card_create_subtitle)
        assertNotShown(R.string.summary_where_openrouter)
    }

    @Test
    fun `a queued cloud summary says it waits for Wi-Fi`() {
        show(SummaryCardState.Running(0, cloud = true, waitingForWifi = true))
        assertShown(R.string.summary_model_waiting)
        assertNotShown(R.string.summary_where_openrouter)
    }

    @Test
    fun `a refused key says the key was refused`() {
        show(SummaryCardState.Failed(cloud = true, cloudKind = CloudError.Kind.BAD_KEY))
        assertShown(R.string.transcription_cloud_test_bad_key)
        assertNotShown(R.string.summary_card_failed)
        // Summarise again stays, and says where the next one is written.
        assertShown(R.string.summary_card_create)
        assertShown(R.string.summary_where_openrouter)
    }

    @Test
    fun `no network or a busy service says the service could not be reached`() {
        show(SummaryCardState.Failed(cloud = true, cloudKind = CloudError.Kind.RETRY_LATER))
        assertShown(R.string.transcription_cloud_test_unreachable)
    }

    @Test
    fun `any other refusal says the service refused the request`() {
        show(SummaryCardState.Failed(cloud = true, cloudKind = CloudError.Kind.REJECTED))
        assertShown(R.string.transcription_cloud_test_refused)
    }

    @Test
    fun `a failure on the phone keeps the generic text`() {
        show(SummaryCardState.Failed())
        assertShown(R.string.summary_card_failed)
        assertShown(R.string.summary_card_create_subtitle)
    }

    @Test
    fun `the summarise button tells TalkBack that OpenRouter writes it`() {
        rule.setContent {
            CallVaultTheme(darkTheme = false) {
                SummaryActionButton(SummaryCardState.Offered(cloud = true), onCreate = {}, onOpen = {}, expanded = false)
            }
        }
        rule.onNode(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.summary_where_openrouter)))
            .assertExists()
    }
}
