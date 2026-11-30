package eu.kanade.tachiyomi.ui.browse.source.globalsearch

/**
 * A global search query with optional structured fields, e.g. `one piece author:oda`
 * or `author:"Eiichiro Oda"`.
 *
 * Supported keys (case-insensitive): `author:` and `artist:`. A value containing spaces
 * may be double-quoted; an unquoted value runs to the end of the query or up to the next
 * field key, whichever comes first. Everything outside field values is the title.
 */
data class StructuredSearchQuery(
    val title: String,
    val author: String?,
) {
    /** Rebuilds the query string, quoting values that contain spaces. */
    fun format(): String {
        val parts = mutableListOf<String>()
        if (title.isNotBlank()) parts += title
        author?.takeIf { it.isNotBlank() }?.let {
            val value = if (' ' in it) "\"$it\"" else it
            parts += "$AUTHOR_KEY$value"
        }
        return parts.joinToString(" ")
    }

    companion object {
        private const val AUTHOR_KEY = "author:"
        private const val ARTIST_KEY = "artist:"

        /** Matches a field key at the start of the query or after whitespace. */
        private val FIELD_KEYS = Regex(
            """(?<=^|\s)(${Regex.escape(AUTHOR_KEY)}|${Regex.escape(ARTIST_KEY)})""",
            RegexOption.IGNORE_CASE,
        )

        fun parse(query: String): StructuredSearchQuery {
            val trimmed = query.trim()
            val matches = FIELD_KEYS.findAll(trimmed).toList()
            if (matches.isEmpty()) return StructuredSearchQuery(title = trimmed, author = null)

            var title = trimmed.substring(0, matches.first().range.first)
            var author: String? = null
            var cursor = 0

            for ((index, match) in matches.withIndex()) {
                if (match.range.first < cursor) continue // key inside the previous quoted value
                val valueStart = match.range.last + 1
                val rest = trimmed.substring(valueStart)

                if (rest.startsWith('"')) {
                    val closing = rest.indexOf('"', 1)
                    if (closing != -1) {
                        author = rest.substring(1, closing)
                        cursor = valueStart + closing + 1
                        continue
                    }
                }

                val end = matches.getOrNull(index + 1)?.range?.first ?: trimmed.length
                author = trimmed.substring(valueStart, end).trim()
                cursor = end
            }

            val finalTitle = listOf(title, trimmed.substring(cursor))
                .joinToString(" ")
                .trim()

            return StructuredSearchQuery(
                title = finalTitle,
                author = author?.takeIf { it.isNotBlank() },
            )
        }
    }
}
