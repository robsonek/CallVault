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
    fun `chinese words join without spaces`() {
        val lines = WordLines.split(listOf(Word("我们", 0, 300), Word("明天", 300, 600), Word("见面。", 600, 900)))
        assertEquals(listOf("我们明天见面。"), lines.map { it.text })
    }

    @Test
    fun `japanese kana and kanji join without spaces`() {
        val words = listOf("今日", "は", "コーヒー", "を", "飲みました。").mapIndexed { i, w -> Word(w, i * 300L, i * 300L + 300) }
        assertEquals(listOf("今日はコーヒーを飲みました。"), WordLines.split(words).map { it.text })
    }

    @Test
    fun `thai words join without spaces, past a trailing vowel sign`() {
        // สวัสดี ends in a combining vowel sign, which is not a letter: the consonant before it decides.
        assertEquals(listOf("สวัสดีครับ"), WordLines.split(listOf(Word("สวัสดี", 0, 400), Word("ครับ", 400, 700))).map { it.text })
    }

    @Test
    fun `a latin word next to a han word joins without a space on that boundary`() {
        val words = listOf("我用", "iPhone", "打电话", "OK").mapIndexed { i, w -> Word(w, i * 300L, i * 300L + 300) }
        assertEquals(listOf("我用iPhone打电话OK"), WordLines.split(words).map { it.text })
    }

    @Test
    fun `a han character outside the basic plane is read as one code point`() {
        // U+20BB7 is a surrogate pair; read Char by Char, neither half is a letter and a space would be added.
        assertEquals(listOf("\uD842\uDFB7abc"), WordLines.split(listOf(Word("\uD842\uDFB7", 0, 300), Word("abc", 300, 600))).map { it.text })
    }

    @Test
    fun `polish and english words still join with one space`() {
        val words = listOf("Dzień", "dobry,", "hello", "there").mapIndexed { i, w -> Word(w, i * 300L, i * 300L + 300) }
        assertEquals(listOf("Dzień dobry, hello there"), WordLines.split(words).map { it.text })
    }

    @Test
    fun `empty in, empty out`() {
        assertEquals(emptyList<Any>(), WordLines.split(emptyList()))
    }
}
