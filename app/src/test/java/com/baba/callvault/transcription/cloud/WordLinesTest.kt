/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.transcription.cloud

import com.baba.callvault.transcription.cloud.WordLines.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordLinesTest {

    @Test
    fun `splits at sentence end followed by a pause`() {
        val lines = WordLines.split(listOf(Word("Tak.", 0, 400), Word("Dobrze", 800, 1200)))
        assertEquals(listOf("Tak.", "Dobrze"), lines.map { it.text })
    }

    @Test
    fun `keeps a sentence end with no pause on one line`() {
        val lines = WordLines.split(listOf(Word("Tak.", 0, 400), Word("dobrze", 450, 800)))
        assertEquals(listOf("Tak. dobrze"), lines.map { it.text })
    }

    @Test
    fun `splits at any long pause`() {
        val lines = WordLines.split(listOf(Word("a", 0, 400), Word("b", 1400, 1800)))
        assertEquals(2, lines.size)
    }

    @Test
    fun `no line is longer than thirty seconds`() {
        val words = (0 until 80).map { Word("w$it", it * 500L, it * 500L + 500) }
        val lines = WordLines.split(words)
        assertTrue(lines.size > 1)
        assertTrue(lines.all { it.endMs - it.startMs <= 30_000 })
        assertEquals(words.joinToString(" ") { it.text }, lines.joinToString(" ") { it.text })
    }

    @Test
    fun `a single word longer than thirty seconds is its own line`() {
        val lines = WordLines.split(listOf(Word("a", 0, 500), Word("[muzyka]", 500, 45_500), Word("b", 45_500, 46_000)))
        assertEquals(3, lines.size)
        assertEquals(500L, lines[1].startMs)
        assertEquals(45_500L, lines[1].endMs)
    }

    @Test
    fun `empty in, empty out`() {
        assertEquals(emptyList<Any>(), WordLines.split(emptyList()))
    }
}
