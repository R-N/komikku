package eu.kanade.tachiyomi.ui.browse.migration.sources

import eu.kanade.tachiyomi.network.HttpException
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.UnknownHostException

class SourceHealthTest {

    @Test
    fun `access denied, rate limit and cloudflare are blocked`() {
        HttpException(403).toSourceHealth().shouldBeInstanceOf<SourceHealth.Blocked>()
        HttpException(429).toSourceHealth().shouldBeInstanceOf<SourceHealth.Blocked>()
        Exception("HTTP error 503").toSourceHealth().shouldBeInstanceOf<SourceHealth.Blocked>()
        IOException("Failed to bypass Cloudflare").toSourceHealth().shouldBeInstanceOf<SourceHealth.Blocked>()
    }

    @Test
    fun `network failures and other http errors are down`() {
        IOException(UnknownHostException("example.org")).toSourceHealth().shouldBeInstanceOf<SourceHealth.Down>()
        HttpException(500).toSourceHealth().shouldBeInstanceOf<SourceHealth.Down>()
    }

    @Test
    fun `parsing failures are broken`() {
        NullPointerException("selector").toSourceHealth().shouldBeInstanceOf<SourceHealth.Broken>()
    }

    @Test
    fun `saved results survive a round trip, including messages with separators`() {
        val results = mapOf(
            1L to SourceHealth.Ok,
            2L to SourceHealth.Blocked("HTTP error 403\tforbidden\nnow"),
            3L to SourceHealth.Broken(null),
        )
        val decoded = decodeSourceHealth(results.mapNotNull { (id, health) -> health.encode(id) }.toSet() + "garbage")
        decoded shouldBe mapOf(
            1L to SourceHealth.Ok,
            2L to SourceHealth.Blocked("HTTP error 403 forbidden now"),
            3L to SourceHealth.Broken(null),
        )
        SourceHealth.Checking.encode(4L) shouldBe null
    }
}
