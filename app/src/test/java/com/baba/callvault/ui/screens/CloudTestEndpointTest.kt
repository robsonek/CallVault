/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.ui.screens

import com.baba.callvault.guards.GuardKit
import com.baba.callvault.transcription.cloud.TranscriptionService
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** The Settings Test button tests the OpenRouter model picked above it, not the preset's (final review, issue 1). */
class CloudTestEndpointTest {

    @Test
    fun `openrouter is tested with the chosen model`() {
        val endpoint = testEndpoint(TranscriptionService.OPENROUTER, "", "", openRouterModel = "openai/whisper-large-v3")
        assertEquals("openai/whisper-large-v3", endpoint?.model)
    }

    @Test
    fun `openrouter with no choice is tested with the preset`() {
        val preset = TranscriptionService.OPENROUTER.preset!!.model
        assertEquals(preset, testEndpoint(TranscriptionService.OPENROUTER, "", "", openRouterModel = null)?.model)
        assertEquals(preset, testEndpoint(TranscriptionService.OPENROUTER, "", "", openRouterModel = " ")?.model)
    }

    @Test
    fun `groq and custom are tested as before`() {
        val groq = testEndpoint(TranscriptionService.GROQ, "", "", openRouterModel = "openai/whisper-large-v3")
        assertEquals(TranscriptionService.GROQ.preset!!.model, groq?.model)
        val custom = testEndpoint(TranscriptionService.CUSTOM, "https://stt.example.org/v1", "whisper-1", openRouterModel = "openai/x")
        assertEquals("whisper-1", custom?.model)
    }

    @Test
    fun `both places that start a Test build the endpoint through testEndpoint`() {
        val src = File(GuardKit.mainRoot, "ui/screens/SettingsTranscriptionServiceRows.kt").readText()
        assertEquals("the Test button and the http OK's Test", 2, Regex("""testEndpoint\(service, baseUrl, model, openRouterModel\)""").findAll(src).count())
        assertEquals("only testEndpoint resolves an endpoint", 1, Regex("""CloudEndpoint\.resolve\(""").findAll(src).count())
    }
}
