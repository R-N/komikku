package tachiyomi.domain.library.model

import eu.kanade.tachiyomi.source.model.SManga
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import kotlin.time.Duration.Companion.days

@Execution(ExecutionMode.CONCURRENT)
class LibraryMangaStaleTest {

    private val now = 1_000.days.inWholeMilliseconds

    private fun libraryManga(
        fetchInterval: Int = 7,
        status: Int = SManga.ONGOING,
        latestUpload: Long = now - 10.days.inWholeMilliseconds,
        chapterFetchedAt: Long = 0,
    ) = LibraryManga(
        manga = Manga.create().copy(fetchInterval = fetchInterval, ogStatus = status.toLong()),
        categories = emptyList(),
        totalChapters = 0,
        readCount = 0,
        bookmarkCount = 0,
        bookmarkReadCount = 0,
        chapterFlags = 0,
        latestUpload = latestUpload,
        chapterFetchedAt = chapterFetchedAt,
        lastRead = 0,
    )

    @Test
    fun `stale only once time since latest chapter exceeds multiplier times interval`() {
        // 7 days interval, 3x threshold = 21 days
        libraryManga(latestUpload = now - 21.days.inWholeMilliseconds).isStale(3, now) shouldBe false
        libraryManga(latestUpload = now - 22.days.inWholeMilliseconds).isStale(3, now) shouldBe true
    }

    @Test
    fun `disabled threshold is never stale`() {
        libraryManga(latestUpload = now - 500.days.inWholeMilliseconds).isStale(0, now) shouldBe false
    }

    @Test
    fun `custom negative interval uses its absolute value`() {
        libraryManga(fetchInterval = -2, latestUpload = now - 5.days.inWholeMilliseconds).isStale(2, now) shouldBe true
    }

    @Test
    fun `only ongoing entries with a known interval can be stale`() {
        val old = now - 500.days.inWholeMilliseconds
        libraryManga(status = SManga.COMPLETED, latestUpload = old).isStale(2, now) shouldBe false
        libraryManga(status = SManga.ON_HIATUS, latestUpload = old).isStale(2, now) shouldBe false
        libraryManga(status = SManga.UNKNOWN, latestUpload = old).isStale(2, now) shouldBe false
        libraryManga(fetchInterval = 0, latestUpload = old).isStale(2, now) shouldBe false
        libraryManga(fetchInterval = -FetchInterval.MANUAL_DISABLE, latestUpload = old).isStale(2, now) shouldBe false
    }

    @Test
    fun `falls back to fetch date when source has no upload dates`() {
        libraryManga(latestUpload = 0, chapterFetchedAt = now - 30.days.inWholeMilliseconds).isStale(2, now) shouldBe true
        libraryManga(latestUpload = 0, chapterFetchedAt = 0).isStale(2, now) shouldBe false
    }
}
