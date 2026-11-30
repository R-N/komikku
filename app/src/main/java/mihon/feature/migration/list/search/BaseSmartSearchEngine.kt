package mihon.feature.migration.list.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import tachiyomi.core.common.util.QuerySanitizer.sanitize
import tachiyomi.domain.source.service.TitleSimilarity
import java.util.Locale

typealias SearchAction<T> = suspend (String) -> List<T>

abstract class BaseSmartSearchEngine<T>(
    private val extraSearchParams: String? = null,
    private val eligibleThreshold: Double = MIN_ELIGIBLE_THRESHOLD,
) {
    // KMK -->
    protected abstract fun getTitle(result: T): String

    /**
     * Searches [title] and returns eligible results ordered from best to worst match.
     * When nothing matches closely, [altTitles] (original, tracker or translated titles) are searched too.
     * Every result is scored against all known titles, so the source's own result order only breaks ties.
     */
    protected suspend fun regularSearchRanked(
        searchAction: SearchAction<T>,
        title: String,
        altTitles: List<String> = emptyList(),
    ): List<SearchEntry<T>> {
        return searchWithFallback(searchAction, listOf(title), knownTitles(title, altTitles))
    }

    protected suspend fun deepSearch(searchAction: SearchAction<T>, title: String): T? {
        return deepSearchRanked(searchAction, title).firstOrNull()?.entry
    }

    /** Like [regularSearchRanked], but searches keywords of the cleaned [title] for a wider search. */
    protected suspend fun deepSearchRanked(
        searchAction: SearchAction<T>,
        title: String,
        altTitles: List<String> = emptyList(),
    ): List<SearchEntry<T>> {
        val queries = getDeepSearchQueries(cleanDeepSearchTitle(title))
        return searchWithFallback(searchAction, queries, knownTitles(title, altTitles))
    }

    private fun knownTitles(title: String, altTitles: List<String>): List<String> {
        return (listOf(title) + altTitles)
            .filter { it.isNotBlank() }
            .distinctBy(TitleSimilarity::normalize)
    }

    private suspend fun searchWithFallback(
        searchAction: SearchAction<T>,
        queries: List<String>,
        titles: List<String>,
    ): List<SearchEntry<T>> {
        val results = baseSearch(searchAction, queries, titles).toMutableList()
        // Alternative titles cost extra requests: only search them when the main title found no close match
        val altQueries = titles.drop(1).take(MAX_ALT_TITLE_QUERIES)
        if (altQueries.isNotEmpty() && (results.maxOfOrNull { it.distance } ?: 0.0) < TitleSimilarity.CONFIDENT_THRESHOLD) {
            results += try {
                baseSearch(searchAction, altQueries, titles)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        // Stable sort: ties keep search order
        return results.sortedByDescending { it.distance }
    }

    private suspend fun baseSearch(
        searchAction: SearchAction<T>,
        queries: List<String>,
        titles: List<String>,
    ): List<SearchEntry<T>> {
        return supervisorScope {
            queries.map { query ->
                async(Dispatchers.Default) {
                    val builtQuery = if (!extraSearchParams.isNullOrBlank()) {
                        "$query ${extraSearchParams.trim()}"
                    } else {
                        query
                    }

                    val candidates = searchAction(builtQuery.sanitize())
                    candidates.mapNotNull {
                        var similarity = TitleSimilarity.bestScore(getTitle(it), titles)
                        // A lone result of a lone query is the source's own pick: keep it eligible
                        if (queries.size == 1 && candidates.size == 1) {
                            similarity = maxOf(similarity, eligibleThreshold)
                        }
                        SearchEntry(it, similarity).takeIf { similarity >= eligibleThreshold }
                    }
                }
            }
                .flatMap { it.await() }
        }
    }
    // KMK <--

    private fun cleanDeepSearchTitle(title: String): String {
        val preTitle = title.lowercase(Locale.getDefault())

        // Remove text in brackets
        var cleanedTitle = removeTextInBrackets(preTitle, true)
        if (cleanedTitle.length <= 5) { // Title is suspiciously short, try parsing it backwards
            cleanedTitle = removeTextInBrackets(preTitle, false)
        }

        // Strip chapter reference RU
        cleanedTitle = cleanedTitle.replace(chapterRefCyrillicRegexp, " ").trim()

        // Strip non-special characters
        val cleanedTitleEng = cleanedTitle.replace(titleRegex, " ")

        // Do not strip foreign language letters if cleanedTitle is too short
        cleanedTitle = if (cleanedTitleEng.length <= 5) {
            cleanedTitle.replace(titleCyrillicRegex, " ")
        } else {
            cleanedTitleEng
        }

        // Strip splitters and consecutive spaces
        cleanedTitle = cleanedTitle.trim().replace(" - ", " ").replace(consecutiveSpacesRegex, " ").trim()

        return cleanedTitle
    }

    private fun removeTextInBrackets(text: String, readForward: Boolean): String {
        val openingChars = if (readForward) "([<{" else ")]}>"
        val closingChars = if (readForward) ")]}>" else "([<{"
        var depth = 0

        // KMK -->
        val result = buildString {
            for (char in (if (readForward) text else text.reversed())) {
                when {
                    char in openingChars -> depth++
                    char in closingChars && depth > 0 -> {
                        depth-- // Avoid depth going negative on mismatched closing
                        // Unmatched closing bracket (depth = 0) -> treat as normal text
                    }
                    else -> if (depth == 0) {
                        append(char)
                    }
                }
            }
        }
        // If reading backward, the result is reversed
        return if (readForward) result else result.reversed()
        // KMK <--
    }

    private fun getDeepSearchQueries(cleanedTitle: String): List<String> {
        val splitCleanedTitle = cleanedTitle.split(" ")
        val splitSortedByLargest = splitCleanedTitle.sortedByDescending { it.length }

        if (splitCleanedTitle.isEmpty()) {
            return emptyList()
        }

        // Search cleaned title
        // Search two largest words
        // Search largest word
        // Search first two words
        // Search first word
        val searchQueries = listOf(
            listOf(cleanedTitle),
            splitSortedByLargest.take(2),
            splitSortedByLargest.take(1),
            splitCleanedTitle.take(2),
            splitCleanedTitle.take(1),
        )

        return searchQueries
            .map { it.joinToString(" ").trim() }
            .distinct()
    }

    companion object {
        const val MIN_ELIGIBLE_THRESHOLD = 0.4

        // KMK -->
        private const val MAX_ALT_TITLE_QUERIES = 2
        // KMK <--

        private val titleRegex = Regex("[^a-zA-Z0-9- ]")
        private val titleCyrillicRegex = Regex("[^\\p{L}0-9- ]")
        private val consecutiveSpacesRegex = Regex(" +")
        private val chapterRefCyrillicRegexp = Regex("""((- часть|- глава) \d*)""")
    }
}

data class SearchEntry<T>(val entry: T, val distance: Double)
