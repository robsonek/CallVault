/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.transcription.cloud

import com.baba.callvault.transcription.TranscriptSegment
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Reads an OpenAI-style `verbose_json` transcription: `segments[]` of `{start, end, text}` in seconds.
 *
 * Timings are not optional here. A transcript row is tapped to seek, and the speaker labeller lines
 * rows up against the energy turns by time, so text with no times is refused rather than stored.
 */
object VerboseJsonParser {

    private const val MS_PER_SECOND = 1000.0

    /** A segment longer than this is a whole request in one piece, not a line; the words split it instead. */
    const val COARSE_SEGMENT_MS = 30_000L

    /**
     * What came back.
     *
     * @param hasSegmentsField whether the response carried a `segments` array at all — the Test
     *   button's question, since one second of silence rightly yields an empty one.
     * @param hasWordsField the same for a `words` array: a model that times words only answers silence with an empty one.
     */
    data class Result(
        val segments: List<TranscriptSegment>,
        val hasSegmentsField: Boolean,
        val text: String,
        val words: List<WordLines.Word> = emptyList(),
        val hasWordsField: Boolean = false,
    )

    /** Parses without judging; throws [JSONException] on a body that is not a JSON object. */
    fun read(body: String): Result {
        val json = JSONObject(body)
        val text = json.optString("text", "").trim()
        val wordArray = json.optJSONArray("words")
        val words = readWords(wordArray)
        val hasWords = wordArray != null
        val array: JSONArray = json.optJSONArray("segments") ?: return Result(emptyList(), false, text, words, hasWords)
        val segments = (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val segmentText = item.optString("text", "").trim()
            if (segmentText.isEmpty()) return@mapNotNull null
            val start = item.optDouble("start", Double.NaN)
            val end = item.optDouble("end", Double.NaN)
            if (start.isNaN() || end.isNaN() || start < 0) return@mapNotNull null
            val startMs = (start * MS_PER_SECOND).toLong()
            TranscriptSegment(
                startMs = startMs,
                endMs = maxOf(startMs, (end * MS_PER_SECOND).toLong()),
                text = segmentText,
            )
        }
        return Result(segments, hasSegmentsField = true, text = text, words = words, hasWordsField = hasWords)
    }

    private fun readWords(array: JSONArray?): List<WordLines.Word> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            val word = item.optString("word", "").trim()
            if (word.isEmpty()) return@mapNotNull null
            val start = item.optDouble("start", Double.NaN)
            val end = item.optDouble("end", Double.NaN)
            if (start.isNaN() || end.isNaN() || start < 0) return@mapNotNull null
            val startMs = (start * MS_PER_SECOND).toLong()
            WordLines.Word(word, startMs, maxOf(startMs, (end * MS_PER_SECOND).toLong()))
        }
    }

    /**
     * The segments of one chunk, times relative to that chunk.
     *
     * With words present, the words build the lines when there are no segments, only one (Scribe answers a
     * whole request as one segment, of any length) or any segment longer than [COARSE_SEGMENT_MS].
     *
     * @throws CloudError NO_SEGMENTS when there is text but no timed line for it, or no `segments` or `words` key at all.
     *   Silence (no text, and an empty `segments` or `words` array) is an empty list, not an error.
     */
    fun segments(body: String, service: String): List<TranscriptSegment> {
        val result = try {
            read(body)
        } catch (e: JSONException) {
            throw CloudError(CloudError.Kind.REJECTED, "$service sent an answer that is not JSON.")
        }
        // Scribe answers a whole request as ONE segment, of any length; only the words say where its lines are.
        val coarse = result.segments.size <= 1 || result.segments.any { it.endMs - it.startMs > COARSE_SEGMENT_MS }
        if (result.words.isNotEmpty() && coarse) return WordLines.split(result.words)
        if (result.segments.isNotEmpty()) return result.segments
        // Silence is either timing key, empty, with no text: what the Test button reports as working (hasWordsField).
        if ((!result.hasSegmentsField && !result.hasWordsField) || result.text.isNotEmpty()) throw CloudError.noSegments(service)
        return emptyList()
    }
}
