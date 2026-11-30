package eu.kanade.tachiyomi.ui.browse.migration.search

import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchScreenModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.source.service.TitleSimilarity
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MigrateSearchScreenModel(
    val mangaId: Long,
    // KMK -->
    cachedResults: Map<Long, List<Manga>> = emptyMap(),
    // KMK <--
    getManga: GetManga = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val sourcePreferences: SourcePreferences = Injekt.get(),
    // KMK -->
    private val getTracks: GetTracks = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
    // KMK <--
) : SearchScreenModel() {

    private val migrationSources by lazy { sourcePreferences.migrationSources().get() }

    override val sortComparator = { map: Map<Source, SearchItemResult> ->
        compareBy<Source>(
            { (map[it] as? SearchItemResult.Success)?.isEmpty ?: true },
            { migrationSources.indexOf(it.id) },
        )
    }

    init {
        screenModelScope.launch {
            // KMK -->
            val manga = getManga.await(mangaId) ?: return@launch
            knownTitles = (listOf(manga.title, manga.ogTitle) + getTracks.await(manga.id).map { it.title })
                .filter { it.isNotBlank() }
                .distinct()
            // KMK <--
            mutableState.update {
                it.copy(
                    from = manga,
                    searchQuery = manga.title,
                )
            }
            // KMK -->
            if (cachedResults.isNotEmpty()) {
                seedResults(
                    query = manga.title,
                    results = cachedResults.entries
                        .mapNotNull { (sourceId, mangas) ->
                            sourceManager.get(sourceId)?.let { it to SearchItemResult.Success(mangas) }
                        }
                        .toMap(),
                )
            }
            // KMK <--
            search()
        }

        // KMK -->
        shouldPinnedSourcesHidden()
        // KMK <--
    }

    override fun getEnabledSources(): List<Source> {
        return migrationSources.mapNotNull { sourceManager.get(it) }
    }

    // KMK -->
    /** Known titles of the entry being migrated; results are ranked against them as well as the query. */
    @Volatile
    private var knownTitles: List<String> = emptyList()

    /** Best title match first; ties keep the source's own order. */
    override fun rankResults(query: String, results: List<Manga>): List<Manga> {
        val titles = (listOf(query) + knownTitles).distinct()
        return results.sortedByDescending { TitleSimilarity.bestScore(it.title, titles) }
    }

    // Chapter facts of every result, fetched in the background so the cards can show them
    private val _chapterSummaries = MutableStateFlow<Map<Long, ChapterSummary>>(emptyMap())
    val chapterSummaries: StateFlow<Map<Long, ChapterSummary>> = _chapterSummaries

    data class ChapterSummary(
        val total: Int,
        val latest: Double?,
        val newChapters: Int,
        val lostChapters: Int,
    )

    init {
        screenModelScope.launchIO {
            val old = getManga.await(mangaId) ?: return@launchIO
            val oldChapterNumbers = getChaptersByMangaId.await(old.id).mapTo(mutableSetOf()) { it.chapterNumber }
            val semaphore = Semaphore(2)
            state
                .map { it.items.values.filterIsInstance<SearchItemResult.Success>().flatMap { result -> result.result } }
                .collectLatest { results ->
                    results.forEach { result ->
                        if (result.id in _chapterSummaries.value) return@forEach
                        semaphore.withPermit {
                            if (result.id in _chapterSummaries.value) return@withPermit
                            var chapters = getChaptersByMangaId.await(result.id)
                            if (chapters.isEmpty()) {
                                val source = sourceManager.get(result.source) ?: return@withPermit
                                try {
                                    updateMangaFromRemote(manga = result, fetchChapters = true).getOrThrow()
                                } catch (e: Exception) {
                                    logcat(LogPriority.ERROR, e)
                                }
                                chapters = getChaptersByMangaId.await(result.id)
                            }
                            val numbers = chapters.mapTo(mutableSetOf()) { it.chapterNumber }
                            _chapterSummaries.update {
                                it + (
                                    result.id to ChapterSummary(
                                        total = chapters.size,
                                        latest = chapters.maxOfOrNull { chapter -> chapter.chapterNumber },
                                        newChapters = numbers.count { number -> number !in oldChapterNumbers },
                                        lostChapters = oldChapterNumbers.count { number -> number !in numbers },
                                    )
                                    )
                            }
                        }
                    }
                }
        }
    }
    // KMK <--
}
