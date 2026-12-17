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
                text = current.joinToString(" ") { it.text },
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
}
