package mihon.feature.migration.list.search

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.model.Manga

class SmartSourceSearchEngine(extraSearchParams: String?) : BaseSmartSearchEngine<SManga>(extraSearchParams) {

    override fun getTitle(result: SManga) = result.originalTitle

    suspend fun deepSearch(source: Source, title: String): Manga? {
        return deepSearch(makeSearchAction(source), title).let {
            it?.toDomainManga(source.id)
        }
    }

    // KMK -->
    /**
     * Eligible results ordered from best to worst match, deduplicated by URL.
     * [altTitles] are searched when [title] finds no close match.
     */
    suspend fun searchRanked(
        source: Source,
        title: String,
        deepSearch: Boolean,
        altTitles: List<String> = emptyList(),
    ): List<SearchEntry<Manga>> {
        val searchAction = makeSearchAction(source)
        val results = if (deepSearch) {
            deepSearchRanked(searchAction, title, altTitles)
        } else {
            regularSearchRanked(searchAction, title, altTitles)
        }
        return results
            .distinctBy { it.entry.url }
            .map { SearchEntry(it.entry.toDomainManga(source.id), it.distance) }
    }
    // KMK <--

    private fun makeSearchAction(source: Source): SearchAction<SManga> = { query ->
        source.getSearchManga(1, query, source.getFilterList()).mangas
    }
}
