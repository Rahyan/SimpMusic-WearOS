package com.maxrave.kotlinytmusicscraper.utils

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.regex.Pattern

/** Stop after the paired guest configuration, before unrelated homepage recommendations. */
internal object GuestPageReader {
    // Android can interpret String.indexOf character by character on the first
    // lookup. Let the platform matcher scan long stretches of unrelated data.
    private const val MARKER = "window.ytAtN"
    private val markerPattern = Pattern.compile(MARKER, Pattern.LITERAL)
    private val closingBrace = Pattern.compile("}", Pattern.LITERAL)

    data class Page(val context: GuestWebContext, val browser: GuestBrowserPage, val bytesRead: Int)

    private fun parse(html: String, bytesRead: Int, phase: (String) -> Unit): Page {
        phase("guest_fields")
        val context = GuestWebContext.parse(html)
        phase("guest_challenge")
        return Page(context, GuestBrowserPage.parse(html), bytesRead)
    }

    fun read(input: InputStream, limit: Int, phase: (String) -> Unit = {}): Page {
        require(limit > 0)
        val body = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        var nextCheck = 0
        var markerTail = ""
        var hasMarker = false
        var possibleEnd = false
        while (true) {
            phase("guest_page")
            BlockingExtraction.ensureActive()
            val count = input.read(buffer)
            if (count < 0) break
            if (body.size() + count > limit) throw IOException("Guest web response exceeded its limit")
            body.write(buffer, 0, count)
            if (!possibleEnd) {
                // A complete object needs a closing brace after the marker. Large quoted
                // payloads can span many buffers. Avoid decoding and scanning the full
                // prefix until it could succeed. The real parser still checks nesting.
                val chunk = markerTail + String(buffer, 0, count, Charsets.ISO_8859_1)
                val start = if (hasMarker) 0 else markerPattern.matcher(chunk).let { if (it.find()) it.end() else -1 }
                hasMarker = start >= 0
                possibleEnd = hasMarker && closingBrace.matcher(chunk).find(start)
                markerTail = if (hasMarker) "" else chunk.takeLast(MARKER.length - 1)
            }
            if (possibleEnd && body.size() >= nextCheck) {
                val prefix = body.toString(Charsets.UTF_8.name())
                val page = try { parse(prefix, body.size(), phase) } catch (_: Exception) { null }
                if (page != null) return page
                nextCheck = body.size() + 65_536
            }
        }
        return parse(body.toString(Charsets.UTF_8.name()), body.size(), phase)
    }
}
