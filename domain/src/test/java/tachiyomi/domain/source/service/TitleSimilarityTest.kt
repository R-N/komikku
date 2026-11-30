package tachiyomi.domain.source.service

import io.kotest.assertions.withClue
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeGreaterThanOrEqual
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class TitleSimilarityTest {

    /** Same work written differently by different sources: must be a confident match. */
    private val sameWork = listOf(
        "Shōjo Shūmatsu Ryokō" to "shoujo shuumatsu ryokou",
        "ＯＮＥ ＰＩＥＣＥ" to "One Piece",
        "Kaguya-sama: Love Is War" to "kaguya sama love is war",
        "Kaguya-sama wa Kokurasetai" to "Kaguyasama wa Kokurasetai",
        "Love Is War Kaguya-sama" to "Kaguya-sama Love Is War",
        "Berserk (Official)" to "Berserk",
        "Berserk" to "Berserk Deluxe Edition",
        "Spy & Family" to "Spy and Family",
        "Shingeki no Kyojin" to "Shingueki no Kyojin",
        "[Oshi no Ko]" to "Oshi no Ko",
        "Solo Leveling" to "Solo Leveling (Webtoon)",
        "The Kindaichi Case Files" to "Kindaichi Case Files",
        "Boku no Hero Academia" to "Boku no Hero Academia",
        "Jujutsu Kaisen" to "Jujutsu Kaisen (Colored)",
    )

    /** Similar titles of different works: must never be a confident match. */
    private val differentWork = listOf(
        "Vinland Saga" to "Vinland Saga Side Story",
        "Shingeki no Kyojin" to "Shingeki no Kyojin Season 2",
        "Shingeki no Kyojin" to "Shingeki no Kyojin: Before the Fall",
        "Blue Lock" to "Blue Box",
        "Kingdom" to "Kingdom Hearts",
        "Solo Leveling" to "Solo Leveling: Ragnarok",
        "Kindaichi Shounen no Jikenbo" to "Kenmochi Keibu no Jikenbo",
        "Kindaichi Shounen no Jikenbo" to "Kindaichi 37-sai no Jikenbo",
        "Kindaichi Shounen no Jikenbo" to "Kindaichi Shounen no Jikenbo Gaiden: Hannin-tachi no Jikenbo",
        "Tokyo Ghoul" to "Tokyo Ghoul:re",
        "Dragon Ball" to "Dragon Ball Super",
        "Naruto" to "Boruto: Naruto Next Generations",
        "Monster" to "Monster Musume",
        "Overlord" to "Overlord II",
        "Blue Lock" to "Blue Lock: Episode Nagi",
    )

    @Test
    fun `same work scores as a confident match`() {
        sameWork.forEach { (a, b) ->
            withClue("$a / $b") {
                TitleSimilarity.score(a, b) shouldBeGreaterThanOrEqual TitleSimilarity.CONFIDENT_THRESHOLD
            }
        }
    }

    @Test
    fun `similar titles of different works are never confident`() {
        differentWork.forEach { (a, b) ->
            withClue("$a / $b") {
                TitleSimilarity.score(a, b) shouldBeLessThan TitleSimilarity.CONFIDENT_THRESHOLD
            }
        }
    }

    @Test
    fun `score is symmetric`() {
        (sameWork + differentWork).forEach { (a, b) ->
            withClue("$a / $b") { TitleSimilarity.score(a, b) shouldBe TitleSimilarity.score(b, a) }
        }
    }

    @Test
    fun `exact title outranks its spin-off and unrelated titles`() {
        val exact = TitleSimilarity.score("Vinland Saga", "Vinland Saga")
        exact shouldBeGreaterThan TitleSimilarity.score("Vinland Saga", "Vinland Saga Side Story")
        TitleSimilarity.score("Vinland Saga", "Blue Lock") shouldBeLessThan TitleSimilarity.RELEVANT_THRESHOLD
    }

    @Test
    fun `best score uses any known title`() {
        val titles = listOf("Shingeki no Kyojin", "Attack on Titan")
        TitleSimilarity.bestScore("Attack on Titan", titles) shouldBe 1.0
    }

    @Test
    fun `author confirms or contradicts a match`() {
        TitleSimilarity.authorFactor("Oda Eiichiro", "Eiichiro Oda") shouldBeGreaterThan 1.0
        TitleSimilarity.authorFactor("Amagi Seimaru, Satou Fumiya", "Satou Fumiya") shouldBeGreaterThan 1.0
        TitleSimilarity.authorFactor("Isayama Hajime", "Inoue Takehiko") shouldBeLessThan 1.0
        TitleSimilarity.authorFactor(null, "Inoue Takehiko") shouldBe 1.0
    }

    @Test
    fun `partial query still ranks titles containing it`() {
        TitleSimilarity.queryScore("kaguya", "Kaguya-sama wa Kokurasetai") shouldBeGreaterThan
            TitleSimilarity.queryScore("kaguya", "Blue Lock")
        TitleSimilarity.queryScore("kaguya", "Kaguya-sama wa Kokurasetai") shouldBeGreaterThanOrEqual
            TitleSimilarity.RELEVANT_THRESHOLD
    }

    @Test
    fun `rerank moves title matches first and keeps the rest in source order`() {
        val results = listOf("Blue Lock", "Vinland Saga Side Story", "Berserk", "Vinland Saga")
        TitleSimilarity.rerank("vinland saga", results) { it } shouldBe
            listOf("Vinland Saga", "Vinland Saga Side Story", "Blue Lock", "Berserk")
    }

    @Test
    fun `rerank keeps source order when nothing matches the title, e g author search`() {
        val results = listOf("Berserk", "Vinland Saga", "Blue Lock")
        TitleSimilarity.rerank("Kentaro Miura", results) { it } shouldBe results
        TitleSimilarity.rerank("", results) { it } shouldBe results
    }
}
