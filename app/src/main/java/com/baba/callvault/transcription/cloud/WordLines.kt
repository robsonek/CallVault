/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.transcription.cloud

import com.baba.callvault.transcription.TranscriptSegment

/**
 * Builds transcript lines from word timings, for engines that answer a whole request with one segment
 * (ElevenLabs Scribe v2 through OpenRouter). A line ends at a sentence end followed by a short pause, at
 * any long pause, or before it would run past [MAX_LINE_MS]; a single word longer than that stays alone.
 */
object WordLines {

    /** One word with its times, in milliseconds. */
    data class Word(val text: String, val startMs: Long, val endMs: Long)

    const val SENTENCE_GAP_MS = 300L
    const val PAUSE_GAP_MS = 1_000L
    const val MAX_LINE_MS = 30_000L

    private val SENTENCE_ENDS = charArrayOf('.', '?', '!', '\u2026')

    fun split(words: List<Word>): List<TranscriptSegment> {
        val lines = mutableListOf<TranscriptSegment>()
        val current = mutableListOf<Word>()
        fun flush() {
            if (current.isEmpty()) return
            lines += TranscriptSegment(
                startMs = current.first().startMs,
                endMs = maxOf(current.first().startMs, current.last().endMs),
                text = join(current.map { it.text }),
            )
            current.clear()
        }
        for (word in words) {
            if (current.isNotEmpty()) {
                val previous = current.last()
                val gap = word.startMs - previous.endMs
                val sentenceEnd = previous.text.trimEnd().lastOrNull()?.let { it in SENTENCE_ENDS } == true
                if ((sentenceEnd && gap >= SENTENCE_GAP_MS) || gap >= PAUSE_GAP_MS ||
                    word.endMs - current.first().startMs > MAX_LINE_MS
                ) {
                    flush()
                }
            }
            current += word
        }
        flush()
        return lines
    }

    /** Written without spaces between words: Chinese, Japanese, Thai, Lao, Khmer and Burmese. */
    private val UNSPACED_SCRIPTS = setOf(
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA,
        Character.UnicodeScript.THAI, Character.UnicodeScript.LAO, Character.UnicodeScript.KHMER, Character.UnicodeScript.MYANMAR,
    )

    /**
     * One line's text: one space between two words, none where the last letter or digit of the left word or the first of the
     * right one is in a script written without spaces, so a Chinese or Japanese line timed word by word reads as it was said.
     */
    private fun join(words: List<String>): String = buildString {
        words.forEachIndexed { i, word ->
            if (i > 0 && !unspaced(lastLetterOrDigit(words[i - 1])) && !unspaced(firstLetterOrDigit(word))) append(' ')
            append(word)
        }
    }

    private fun unspaced(codePoint: Int): Boolean = codePoint >= 0 && Character.UnicodeScript.of(codePoint) in UNSPACED_SCRIPTS

    /** The first letter or digit of [text] as a code point, or -1 when it has none. By code point: CJK reaches past the BMP. */
    private fun firstLetterOrDigit(text: String): Int {
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            if (Character.isLetterOrDigit(codePoint)) return codePoint
            i += Character.charCount(codePoint)
        }
        return -1
    }

    /** The last letter or digit of [text] as a code point, or -1 when it has none. */
    private fun lastLetterOrDigit(text: String): Int {
        var i = text.length
        while (i > 0) {
            val codePoint = text.codePointBefore(i)
            if (Character.isLetterOrDigit(codePoint)) return codePoint
            i -= Character.charCount(codePoint)
        }
        return -1
    }
}
