package eu.kanade.tachiyomi.ui.browse.migration.sources

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.CatalogueSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.time.Duration.Companion.seconds

sealed interface SourceHealth {
    data object Checking : SourceHealth

    data object Ok : SourceHealth

    /** Access denied, rate limited or anti-bot challenge (e.g. Cloudflare): opening the site in WebView may fix it. */
    data class Blocked(val message: String) : SourceHealth

    /** Site unreachable or failing server side. */
    data class Down(val message: String) : SourceHealth

    /** Site answered but the source could not read it, e.g. layout changed. `null` message: no entries returned. */
    data class Broken(val message: String?) : SourceHealth
}

/** Blocked, unreachable or broken source. */
val SourceHealth?.isProblem: Boolean
    get() = this is SourceHealth.Blocked || this is SourceHealth.Down || this is SourceHealth.Broken

private const val SEPARATOR = '\t'

/** Serializes a check result as `id<TAB>kind<TAB>message`, or `null` for [SourceHealth.Checking]. */
fun SourceHealth.encode(sourceId: Long): String? {
    val (kind, message) = when (this) {
        SourceHealth.Checking -> return null
        SourceHealth.Ok -> "ok" to null
        is SourceHealth.Blocked -> "blocked" to message
        is SourceHealth.Down -> "down" to message
        is SourceHealth.Broken -> "broken" to message
    }
    val cleanMessage = message.orEmpty().replace(SEPARATOR, ' ').replace('\n', ' ')
    return "$sourceId$SEPARATOR$kind$SEPARATOR$cleanMessage"
}

/** Parses entries written by [encode], skipping malformed ones. */
fun decodeSourceHealth(entries: Set<String>): Map<Long, SourceHealth> = entries.mapNotNull { entry ->
    val parts = entry.split(SEPARATOR, limit = 3)
    val id = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
    val message = parts.getOrNull(2).orEmpty()
    val health = when (parts.getOrNull(1)) {
        "ok" -> SourceHealth.Ok
        "blocked" -> SourceHealth.Blocked(message)
        "down" -> SourceHealth.Down(message)
        "broken" -> SourceHealth.Broken(message.ifEmpty { null })
        else -> return@mapNotNull null
    }
    id to health
}.toMap()

private val HEALTH_CHECK_TIMEOUT = 60.seconds
private val BLOCKED_HTTP_CODES = setOf(401, 403, 429, 503)
private val HTTP_CODE_REGEX = Regex("""HTTP error (\d{3})""")

/** Loads the first popular page of [source] and reports whether it works. */
suspend fun checkSourceHealth(source: CatalogueSource): SourceHealth {
    return try {
        val page = withTimeout(HEALTH_CHECK_TIMEOUT) { source.getPopularManga(1) }
        if (page.mangas.isEmpty()) SourceHealth.Broken(null) else SourceHealth.Ok
    } catch (e: Throwable) {
        if (e is CancellationException && e !is TimeoutCancellationException) throw e
        e.toSourceHealth()
    }
}

internal fun Throwable.toSourceHealth(): SourceHealth {
    val chain = generateSequence(this) { it.cause }.toList()
    val message = chain.firstNotNullOfOrNull { it.message } ?: this::class.simpleName.orEmpty()
    val httpCode = chain.firstNotNullOfOrNull { (it as? HttpException)?.code }
        ?: chain.firstNotNullOfOrNull { e -> e.message?.let { HTTP_CODE_REGEX.find(it) }?.groupValues?.get(1)?.toInt() }
    return when {
        httpCode in BLOCKED_HTTP_CODES -> SourceHealth.Blocked(message)
        chain.any { it.message?.contains("cloudflare", ignoreCase = true) == true } -> SourceHealth.Blocked(message)
        httpCode != null -> SourceHealth.Down(message)
        chain.any {
            it is UnknownHostException ||
                it is ConnectException ||
                it is SocketTimeoutException ||
                it is SSLException ||
                it is TimeoutCancellationException
        } -> SourceHealth.Down(message)
        else -> SourceHealth.Broken(message)
    }
}
