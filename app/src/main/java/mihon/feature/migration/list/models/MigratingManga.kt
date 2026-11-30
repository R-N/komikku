package mihon.feature.migration.list.models

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import mihon.feature.migration.list.MigrationListScreenModel.ChapterInfo
import mihon.feature.migration.list.MigrationListScreenModel.MatchConfidence
import mihon.feature.migration.list.MigrationListScreenModel.SourceMatch
import tachiyomi.domain.manga.model.Manga
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.CoroutineContext

class MigratingManga(
    val manga: Manga,
    val chapterCount: Int,
    val latestChapter: Double?,
    val source: String,
    // KMK -->
    val oldChapterNumbers: Set<Double> = emptySet(),
    // KMK <--
    parentContext: CoroutineContext,
) {
    val migrationScope = CoroutineScope(parentContext + SupervisorJob() + Dispatchers.Default)

    // KMK -->
    var searchingJob: Deferred<SourceMatch?>? = null

    /** Top smart-search results per source id, reused by manual search to avoid searching again. */
    val cachedResults = ConcurrentHashMap<Long, List<Manga>>()
    // KMK <--

    val searchResult = MutableStateFlow<SearchResult>(SearchResult.Searching)

    sealed interface SearchResult {
        data object Searching : SearchResult
        data object NotFound : SearchResult
        data class Success(
            val manga: Manga,
            val chapterCount: Int,
            val latestChapter: Double?,
            val source: String,
            // KMK -->
            /** Chapters migration would add (numbered chapters on the target missing from the old entry). */
            val newChapters: Int = 0,
            /** Chapters the old entry has that the target is missing. */
            val lostChapters: Int = 0,
            val confidence: MatchConfidence = MatchConfidence.HIGH,
            // KMK <--
        ) : SearchResult
    }
}
