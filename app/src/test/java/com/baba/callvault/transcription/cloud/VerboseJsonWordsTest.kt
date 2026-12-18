/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.transcription.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class) // for a real org.json
@Config(sdk = [35])
class VerboseJsonWordsTest {

    @Test
    fun `scribe answer becomes one line per sentence or pause`() {
        val body = requireNotNull(javaClass.getResource("/cloud/scribe-v2-words.json")).readText()
        val lines = VerboseJsonParser.segments(body, "OpenRouter")
        assertEquals(listOf(60L, 4180L, 4880L, 5840L, 8800L, 13900L, 14880L), lines.map { it.startMs })
                assertEquals(listOf("Dzień", "Tak.", "Słucham.", "W", "Faktura", "Rozumiem.", "Wyślę"), lines.map { it.text.substringBefore(' ') })
        assertTrue(lines[3].text.startsWith("W czym"))
    }

    @Test
    fun `fine segments are kept even when words came too`() {
        val body = """{"text":"a b c","segments":[
            {"start":0,"end":5,"text":"a"},{"start":5,"end":10,"text":"b"},{"start":10,"end":15,"text":"c"}],
            "words":[{"word":"a","start":0,"end":1},{"word":"b","start":5,"end":6},{"word":"c","start":10,"end":11}]}"""
        val lines = VerboseJsonParser.segments(body, "OpenRouter")
        assertEquals(listOf("a", "b", "c"), lines.map { it.text })
        assertEquals(listOf(0L, 5000L, 10000L), lines.map { it.startMs })
    }

    @Test
    fun `one short segment with words is split by its words`() {
        val body = """{"text":"a. b","segments":[{"start":0,"end":5,"text":"a. b"}],
            "words":[{"word":"a.","start":0,"end":1},{"word":"b","start":3,"end":4}]}"""
        assertEquals(listOf("a.", "b"), VerboseJsonParser.segments(body, "OpenRouter").map { it.text })
    }

    @Test
    fun `a silent pass with only an empty words key is silence, not a refusal`() {
        // The shape the Settings Test button reports as WORKS; one silent pass of a long call must not fail the whole transcription.
        assertEquals(emptyList<Any>(), VerboseJsonParser.segments("""{"text":"","words":[]}""", "OpenRouter"))
    }

    @Test
    fun `text with an empty words key and no segments is still refused`() {
        assertNoSegments("""{"text":"hi","words":[]}""")
    }

    @Test
    fun `a reply with neither timing key is still refused, even when silent`() {
        assertNoSegments("""{"text":""}""")
        assertNoSegments("""{"text":"hello there"}""")
    }

    private fun assertNoSegments(body: String) {
        val error = runCatching { VerboseJsonParser.segments(body, "OpenRouter") }.exceptionOrNull()
        assertEquals(body, CloudError.Kind.NO_SEGMENTS, (error as? CloudError)?.kind)
    }

    @Test
    fun `words alone without segments still give lines`() {
        val body = """{"text":"a b","words":[{"word":"a","start":0,"end":1},{"word":"b","start":3,"end":4}]}"""
        val lines = VerboseJsonParser.segments(body, "OpenRouter")
        assertEquals(listOf("a", "b"), lines.map { it.text })
        assertTrue(VerboseJsonParser.read(body).words.size == 2)
    }
}
