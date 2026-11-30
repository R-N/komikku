package tachiyomi.domain.source.service

import com.aallam.similarity.JaroWinkler
import com.aallam.similarity.SorensenDice
import java.text.Normalizer
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Fuzzy title matching for manga titles, cheap enough to run on every search result.
 *
 * Score = weighted mix of a word-level match (Monge-Elkan with Jaro-Winkler, rare words weigh more)
 * and a character-level match (trigram Dice, catches titles without spaces), then penalized when
 * the titles look like different works: different numbers (sequels, seasons), a spin-off marker on
 * one side only, or a distinctive word without counterpart (`Blue Lock` vs `Blue Box`).
 */
object TitleSimilarity {
    private val jaroWinkler = JaroWinkler()
    private val trigramDice = SorensenDice(3)

    private val combiningMarks = Regex("""\p{Mn}+""")
    private val bracketedNote = Regex("""[(\[{<【「『（][^)\]}>】」』）]*[)\]}>】」』）]""")
    private val nonWord = Regex("""[^\p{L}\p{N}]+""")
    private val digits = Regex("""\d+""")

    /** Particles and articles: matter little for identity. */
    private val stopWords = setOf(
        "a", "an", "the", "of", "in", "on", "at", "to", "and", "or", "for", "with", "is", "as",
        "no", "wa", "ga", "ni", "o", "de", "e", "mo", "ka", "na", "ya", "yo", "ne", "kara", "made",
        "le", "la", "les", "el", "los", "las", "der", "die", "das", "di", "da", "du", "des",
    )

    /** Release/format words that differ between sources but not between works. */
    private val genericWords = setOf(
        "manga", "manhwa", "manhua", "comic", "comics", "webtoon", "official", "novel", "edition",
        "deluxe", "colored", "coloured", "color", "colour", "full", "digital", "remastered", "raw",
        "volume", "vol", "chapter", "ch", "season", "part", "arc", "series", "story",
    )

    /** Words marking a spin-off when present in only one of the titles. */
    private val spinOffMarkers = listOf(
        "side story", "gaiden", "spin off", "spinoff", "anthology", "after story", "special",
        "one shot", "oneshot", "omake", "extra", "extras", "doujinshi", "prequel", "sequel", "if story",
    )

    private val romanNumerals = mapOf(
        "ii" to 2,
        "iii" to 3,
        "iv" to 4,
        "vi" to 6,
        "vii" to 7,
        "viii" to 8,
        "ix" to 9,
    )

    /** Score from which a search result counts as a title match of the query. */
    const val RELEVANT_THRESHOLD = 0.5

    /** At least this close counts as a confident match. */
    const val CONFIDENT_THRESHOLD = 0.85

    private const val WORD_WEIGHT = 0.6
    private const val CHAR_WEIGHT = 0.4
    private const val PARTNER_THRESHOLD = 0.9
    private const val DISTINCTIVE_WEIGHT = 0.6
    private const val NUMBER_PENALTY = 0.5
    private const val SPIN_OFF_PENALTY = 0.6
    private const val LENGTH_PENALTY = 0.8

    /** Ceiling for titles where a distinctive word has no counterpart: never confident, ranks under real matches. */
    const val UNMATCHED_WORD_CAP = 0.55

    fun normalize(title: String): String {
        val folded = Normalizer.normalize(title, Normalizer.Form.NFKD)
            .replace(combiningMarks, "")
            .lowercase(Locale.ROOT)
            .replace("&", " and ")
        // Drop notes like "(Official)" or "[Webtoon]", unless the whole title is bracketed
        val words = folded.replace(bracketedNote, " ").replace(nonWord, " ").trim()
            .ifEmpty { folded.replace(nonWord, " ").trim() }
        if (words.isEmpty()) return ""
        return words.split(' ').joinToString(" ", transform = ::foldRomaji)
    }

    /** Folds romaji spelling variants: shoujo/shojo/shōjo, yuuki/yuki, "wo"/"o" particle. */
    private fun foldRomaji(word: String): String {
        if (word == "wo") return "o"
        return word.replace("ou", "o").replace("oo", "o").replace("uu", "u")
    }

    private fun weight(word: String): Double = when {
        word in stopWords -> 0.1
        word in genericWords -> 0.2
        word.any { it.isDigit() } -> 0.3 // compared separately by the number penalty
        // Short words are weak evidence, long words are distinctive
        else -> min(1.0, 0.4 + word.length / 8.0)
    }

    /** Weighted mean of each word's best Jaro-Winkler match in [other]. */
    private fun mongeElkan(words: List<String>, other: List<String>): Double {
        var total = 0.0
        var weights = 0.0
        for (word in words) {
            val w = weight(word)
            total += w * other.maxOf { jaroWinkler.similarity(word, it) }
            weights += w
        }
        return if (weights == 0.0) 0.0 else total / weights
    }

    private fun hasUnmatchedDistinctiveWord(words: List<String>, other: List<String>): Boolean {
        // Words written joined on the other side ("kaguya sama" vs "kaguyasama") still count as present
        val otherJoined = other.joinToString("")
        return words.any { word ->
            weight(word) >= DISTINCTIVE_WEIGHT &&
                !(word.length >= 4 && word in otherJoined) &&
                other.none { jaroWinkler.similarity(word, it) >= PARTNER_THRESHOLD }
        }
    }

    private fun numbers(words: List<String>): Set<Int> = buildSet {
        for (word in words) {
            romanNumerals[word]?.let(::add)
            digits.findAll(word).forEach { match -> match.value.toIntOrNull()?.let(::add) }
        }
    }

    private fun spinOffMarkers(normalized: String): Set<String> {
        val padded = " $normalized "
        return spinOffMarkers.filterTo(mutableSetOf()) { " $it " in padded }
    }

    /** Similarity of two titles in `0.0..1.0`. */
    fun score(a: String, b: String): Double {
        val x = normalize(a)
        val y = normalize(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        if (x == y) return 1.0

        val xWords = x.split(' ')
        val yWords = y.split(' ')
        // Release/format words ("Deluxe Edition", "Colored") are not part of the work's name
        val xCore = xWords.filterNot { it in genericWords }.ifEmpty { xWords }
        val yCore = yWords.filterNot { it in genericWords }.ifEmpty { yWords }
        val xJoined = xCore.joinToString("")
        val yJoined = yCore.joinToString("")
        val wordScore = (mongeElkan(xCore, yCore) + mongeElkan(yCore, xCore)) / 2
        val charScore = if (xJoined == yJoined) 1.0 else trigramDice.similarity(xJoined, yJoined)
        var score = WORD_WEIGHT * wordScore + CHAR_WEIGHT * charScore

        if (numbers(xWords) != numbers(yWords)) score *= NUMBER_PENALTY
        if (spinOffMarkers(x) != spinOffMarkers(y)) score *= SPIN_OFF_PENALTY
        val xLength = xJoined.length.toDouble()
        val yLength = yJoined.length.toDouble()
        if (min(xLength, yLength) / max(xLength, yLength) < 0.5) score *= LENGTH_PENALTY
        if (hasUnmatchedDistinctiveWord(xWords, yWords) || hasUnmatchedDistinctiveWord(yWords, xWords)) {
            score = min(score, UNMATCHED_WORD_CAP)
        }
        return score.coerceIn(0.0, 1.0)
    }

    /** Best similarity of [candidate] against any of the known [titles] of an entry. */
    fun bestScore(candidate: String, titles: Collection<String>): Double =
        titles.maxOfOrNull { score(candidate, it) } ?: 0.0

    private val authorSeparators = Regex("""\s*(?:[,;/&、・]|\band\b)\s*""")

    /**
     * Multiplier from comparing authors when both are known: same author confirms the match,
     * a different one is strong evidence of a different work with a similar title.
     */
    fun authorFactor(a: String?, b: String?): Double {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return 1.0
        val aNames = a.split(authorSeparators).filter { it.isNotBlank() }
        val bNames = b.split(authorSeparators).filter { it.isNotBlank() }
        // Name word order often differs ("Oda Eiichiro" vs "Eiichiro Oda"): compare sorted words
        val best = aNames.maxOfOrNull { aName ->
            val aSorted = normalize(aName).split(' ').sorted().joinToString(" ")
            bNames.maxOf { bName -> jaroWinkler.similarity(aSorted, normalize(bName).split(' ').sorted().joinToString(" ")) }
        } ?: return 1.0
        return when {
            best >= 0.9 -> 1.15
            best < 0.7 -> 0.6
            else -> 1.0
        }
    }

    /**
     * Relevance of [title] to a typed search [query], which is often only part of the title:
     * every distinctive query word found in the title scores almost like an exact match.
     */
    fun queryScore(query: String, title: String): Double {
        val full = score(query, title)
        val queryWords = normalize(query).split(' ').filter { it.isNotEmpty() }
        val titleWords = normalize(title).split(' ').filter { it.isNotEmpty() }
        if (queryWords.isEmpty() || titleWords.isEmpty() || hasUnmatchedDistinctiveWord(queryWords, titleWords)) {
            return full
        }
        return max(full, PARTIAL_QUERY_WEIGHT * mongeElkan(queryWords, titleWords))
    }

    private const val PARTIAL_QUERY_WEIGHT = 0.9

    /**
     * Moves results whose title matches [query] to the top, best match first.
     * Other results keep the source's order after them, so tag/author searches or queries
     * not matching any title are left as the source returned them.
     */
    fun <T> rerank(query: String, items: List<T>, title: (T) -> String): List<T> {
        if (query.isBlank() || items.size < 2) return items
        val scored = items.map { it to queryScore(query, title(it)) }
        val (relevant, others) = scored.partition { it.second >= RELEVANT_THRESHOLD }
        if (relevant.isEmpty()) return items
        // Stable sort: equal scores keep the source's order
        return relevant.sortedByDescending { it.second }.map { it.first } + others.map { it.first }
    }
}
