package tachiyomi.domain.library.model

import eu.kanade.tachiyomi.source.model.SManga
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import kotlin.math.absoluteValue
import kotlin.time.Duration.Companion.days

data class LibraryManga(
    val manga: Manga,
    val categories: List<Long>,
    val totalChapters: Long,
    val readCount: Long,
    val bookmarkCount: Long,
    // KMK -->
    val bookmarkReadCount: Long,
    val chapterFlags: Long,
    // KMK <--
    val latestUpload: Long,
    val chapterFetchedAt: Long,
    val lastRead: Long,
) {
    val id: Long = manga.id

    val unreadCount
        get() = when {
            // KMK -->
            chapterFlags and Manga.CHAPTER_SHOW_NOT_BOOKMARKED != 0L -> totalChapters - bookmarkCount - (readCount - bookmarkReadCount)
            chapterFlags and Manga.CHAPTER_SHOW_BOOKMARKED != 0L -> bookmarkCount - bookmarkReadCount
            // KMK <--
            else -> totalChapters - readCount
        }

    val hasBookmarks
        get() = bookmarkCount > 0

    val hasStarted = readCount > 0

    // KMK -->
    /**
     * Whether no new chapter appeared for longer than [multiplier] times the entry's usual release
     * interval ([Manga.fetchInterval], the median gap between its latest chapters).
     * Only ongoing entries can be stale; entries with unknown/disabled interval never are.
     */
    fun isStale(multiplier: Int, now: Long): Boolean {
        if (multiplier <= 0) return false
        if (manga.status.toInt() != SManga.ONGOING) return false
        val interval = manga.fetchInterval.absoluteValue
        if (interval == 0 || interval >= FetchInterval.MANUAL_DISABLE) return false
        val latestNewChapter = latestUpload.takeIf { it > 0 } ?: chapterFetchedAt
        if (latestNewChapter <= 0) return false
        return now - latestNewChapter > (interval * multiplier).days.inWholeMilliseconds
    }
    // KMK <--
}
