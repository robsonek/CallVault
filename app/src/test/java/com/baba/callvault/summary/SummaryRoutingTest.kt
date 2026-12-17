/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.summary

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.NetworkType
import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.data.settings.SummaryService
import com.baba.callvault.testing.IsolatedDbRule
import com.baba.callvault.testing.IsolatedWorkManagerRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Which engine writes a summary: OpenRouter only when it is chosen, agreed to and has a key; the phone otherwise. And the
 * network a queued summary waits for. The summariser model is never downloaded here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SummaryRoutingTest {

    @get:Rule
    val workManagerRule = IsolatedWorkManagerRule()

    @get:Rule
    val isolatedDb = IsolatedDbRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings get() = OpenRouterSettings(context)

    @Before
    fun setUp() = SummaryTestKit.reset(context)

    @After
    fun tearDown() = SummaryTestKit.reset(context)

    private fun chooseOpenRouter(consent: Boolean = true, key: String? = KEY) {
        settings.summaryService = SummaryService.OPENROUTER
        settings.summaryConsent = consent
        SummaryRouting.keyOf = { key }
    }

    @Test
    fun `on device by default`() {
        SummaryRouting.keyOf = { KEY }

        assertNull(SummaryRouting.cloudHost(context))
        assertNull(SummaryRouting.engineId(context))
        assertFalse("not ready: the summariser is not downloaded", SummaryRouting.isReady(context))
    }

    @Test
    fun `openrouter without consent is not used`() {
        chooseOpenRouter(consent = false)

        assertNull(SummaryRouting.cloudHost(context))
        assertNull(SummaryRouting.engineId(context))
        assertFalse(SummaryRouting.isReady(context))
    }

    @Test
    fun `openrouter without a key is not used`() {
        for (key in listOf(null, "", "   ")) {
            chooseOpenRouter(key = key)

            assertNull(SummaryRouting.cloudHost(context))
            assertNull(SummaryRouting.engineId(context))
            assertFalse(SummaryRouting.isReady(context))
        }
    }

    @Test
    fun `openrouter with consent and key is ready even without the downloaded model`() {
        chooseOpenRouter()
        settings.summaryModel = "openai/gpt-5-mini"

        assertNotNull(SummaryRouting.cloudHost(context))
        assertTrue(SummaryRouting.isReady(context))
        assertEquals("cloud:openrouter/openai/gpt-5-mini", SummaryRouting.engineId(context))
    }

    @Test
    fun `a cloud summary waits for an unmetered network unless mobile data is allowed`() {
        SummaryTestKit.startWorkManager(workManagerRule, SummaryTestKit.Script())
        chooseOpenRouter()

        SummaryScheduler.runNow(context, "wifi.ogg")
        settings.summaryMobileData = true
        SummaryScheduler.runNow(context, "mobile.ogg")

        assertEquals(NetworkType.UNMETERED, networkOf("wifi.ogg"))
        assertEquals(NetworkType.CONNECTED, networkOf("mobile.ogg"))
    }

    @Test
    fun `an on-device summary needs no network`() {
        SummaryTestKit.startWorkManager(workManagerRule, SummaryTestKit.Script())
        settings.summaryMobileData = true

        SummaryScheduler.runNow(context, "local.ogg")

        assertEquals(NetworkType.NOT_REQUIRED, networkOf("local.ogg"))
    }

    private fun networkOf(name: String): NetworkType = SummaryTestKit.infos(context, name).single().constraints.requiredNetworkType

    private companion object {
        const val KEY = "sk-or-v1-test-key-0123456789"
    }
}
