/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.transcription.cloud

import com.baba.callvault.system.net.HttpsOnly
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** A blocking GET that never throws for an HTTP status: a refusal or a non-2xx is in the [HttpReply]. */
fun interface HttpGetter {
    @Throws(IOException::class)
    fun get(url: String): HttpReply
}

/** [HttpGetter] over [HttpsOnly], the app's only way to open a connection. */
class UrlConnectionGetter(
    private val connectTimeoutMs: Int = 10_000,
    private val readTimeoutMs: Int = 20_000,
) : HttpGetter {

    override fun get(url: String): HttpReply {
        val request = HttpsOnly.Request(url, mapOf("Accept" to "application/json"), body = null, connectTimeoutMs, readTimeoutMs)
        val opened = HttpsOnly.open(request, HttpsOnly.HTTPS)
        if (opened is HttpsOnly.Result.Refused) return HttpReply.refused(opened.cause)
        val connection = (opened as HttpsOnly.Result.Opened).connection
        try {
            val status = opened.status
            if (status !in 200..299) return HttpReply(status, "")
            return HttpReply(status, connection.inputStream.use { readCapped(it, MAX_REPLY_BYTES) }.toString(Charsets.UTF_8))
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        /** 📐 The summary model list is about 1 MB; this leaves room to grow. */
        const val MAX_REPLY_BYTES = 4 * 1024 * 1024
    }
}

/** At most [maxBytes]: a server that answers without end must not run the heap out. */
internal fun readCapped(input: InputStream, maxBytes: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return out.toByteArray()
        if (out.size() + read > maxBytes) throw IOException("Reply larger than $maxBytes bytes")
        out.write(buffer, 0, read)
    }
}
