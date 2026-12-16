package com.maxrave.kotlinytmusicscraper.utils

import java.io.IOException
import java.util.regex.Pattern
import kotlinx.serialization.json.Json

/** Keep the anonymous page configuration and its own attestation challenge together. */
internal data class GuestBrowserPage(val configuration: String, val challengeLiteral: String) {
    companion object {
        private val delimiters = Pattern.compile("""[{}'"]""")

        fun parse(html: String): GuestBrowserPage {
            val challenge = arguments(html, "window.ytAtN").firstOrNull()
                ?: throw IOException("Guest page challenge is unavailable")
            // Keep the full literal instead of building and re-encoding a large Kotlin JSON
            // tree. The VM receives it as a string and validates it with JSON.parse, never eval.
            val config = arguments(html, "ytcfg.set").firstOrNull { literal ->
                val value = Regex("\"EVENT_ID\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\")")
                    .find(literal)?.groupValues?.get(1)
                value != null && runCatching { Json.decodeFromString<String>(value).isNotBlank() }.getOrDefault(false)
            } ?: throw IOException("Guest page configuration is unavailable")
            return GuestBrowserPage(config, challenge)
        }

        // Balance the object, respecting quoted strings. A non-greedy regex stops inside
        // encoded program data; a JavaScript evaluator would unnecessarily execute page data.
        private fun arguments(html: String, call: String): Sequence<String> = sequence {
            for (match in Regex("${Regex.escape(call)}\\(\\s*(?=\\{)").findAll(html)) {
                val start = match.range.last + 1
                var depth = 0
                val end = minOf(html.length, start + 2_000_000)
                val symbols = delimiters.matcher(html).region(start, end)
                var quote: Char? = null
                while (symbols.find()) {
                    val i = symbols.start()
                    val c = html[i]
                    if (quote != null) {
                        if (c == quote) {
                            var slash = i - 1
                            while (slash >= start && html[slash] == '\\') slash--
                            if ((i - slash - 1) % 2 == 0) quote = null
                        }
                        continue
                    }
                    when (c) {
                        '\'', '"' -> quote = c
                        '{' -> depth++
                        '}' -> if (--depth == 0) { yield(html.substring(start, i + 1)); break }
                    }
                }
            }
        }
    }
}
