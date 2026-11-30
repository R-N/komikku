package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class StructuredSearchQueryTest {

    @Test
    fun `plain title has no author`() {
        StructuredSearchQuery.parse("one piece") shouldBe StructuredSearchQuery(title = "one piece", author = null)
    }

    @Test
    fun `title and author`() {
        StructuredSearchQuery.parse("one piece author:oda") shouldBe
            StructuredSearchQuery(title = "one piece", author = "oda")
    }

    @Test
    fun `quoted author with spaces`() {
        StructuredSearchQuery.parse("author:\"Eiichiro Oda\" one piece") shouldBe
            StructuredSearchQuery(title = "one piece", author = "Eiichiro Oda")
    }

    @Test
    fun `unquoted author value runs to end of query`() {
        StructuredSearchQuery.parse("author:Eiichiro Oda") shouldBe
            StructuredSearchQuery(title = "", author = "Eiichiro Oda")
    }

    @Test
    fun `author only`() {
        StructuredSearchQuery.parse("author:oda") shouldBe
            StructuredSearchQuery(title = "", author = "oda")
    }

    @Test
    fun `artist key maps to author`() {
        StructuredSearchQuery.parse("artist:oda") shouldBe
            StructuredSearchQuery(title = "", author = "oda")
    }

    @Test
    fun `key is case insensitive`() {
        StructuredSearchQuery.parse("one piece AUTHOR:Oda") shouldBe
            StructuredSearchQuery(title = "one piece", author = "Oda")
    }

    @Test
    fun `format round trips`() {
        val query = "one piece author:oda"
        StructuredSearchQuery.parse(query).format() shouldBe query

        val quoted = StructuredSearchQuery(title = "one piece", author = "Eiichiro Oda")
        quoted.format() shouldBe "one piece author:\"Eiichiro Oda\""
        StructuredSearchQuery.parse(quoted.format()) shouldBe quoted
    }
}
