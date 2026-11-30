package eu.kanade.tachiyomi.ui.browse.migration.sources

import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.source.interactor.GetSourcesWithFavoriteCount
import eu.kanade.domain.source.interactor.SetMigrateSorting
import eu.kanade.domain.source.model.installedExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.components.SEARCH_DEBOUNCE_MILLIS
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.MERGED_SOURCE_ID
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.ImmutableSet
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import logcat.LogPriority
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private const val HEALTH_CHECK_CONCURRENCY = 5

class MigrateSourceScreenModel(
    // KMK -->
    private val preferences: SourcePreferences = Injekt.get(),
    // KMK <--
    private val getSourcesWithFavoriteCount: GetSourcesWithFavoriteCount = Injekt.get(),
    private val setMigrateSorting: SetMigrateSorting = Injekt.get(),
    // KMK -->
    private val sourceManager: SourceManager = Injekt.get(),
    // KMK <--
) : StateScreenModel<MigrateSourceScreenModel.State>(State()) {

    private val _channel = Channel<Event>(Int.MAX_VALUE)
    val channel = _channel.receiveAsFlow()

    init {
        screenModelScope.launchIO {
            // KMK -->
            combine(
                state.map { it.searchQuery }.distinctUntilChanged().debounce(SEARCH_DEBOUNCE_MILLIS),
                // KMK <--
                getSourcesWithFavoriteCount.subscribe(),
                // KMK -->
            ) { searchQuery, sourceCounts ->
                val queryFilter: (String?) -> ((Pair<Source, Long>) -> Boolean) = { query ->
                    filter@{ pair ->
                        val source = pair.first
                        if (query.isNullOrBlank()) return@filter true
                        query.split(",").any {
                            val input = it.trim()
                            if (input.isEmpty()) return@any false
                            source.installedExtension?.name?.contains(input, ignoreCase = true) == true ||
                                source.name.contains(input, ignoreCase = true) ||
                                source.id == input.toLongOrNull()
                        }
                    }
                }
                sourceCounts.filter(queryFilter(searchQuery))
            }
                // KMK <--
                .catch {
                    logcat(LogPriority.ERROR, it)
                    _channel.send(Event.FailedFetchingSourcesWithCount)
                }
                .collectLatest { sources ->
                    mutableState.update {
                        it.copy(
                            isLoading = false,
                            items = sources.toImmutableList(),
                        )
                    }
                }
        }

        preferences.migrationSortingDirection().changes()
            .onEach { mutableState.update { state -> state.copy(sortingDirection = it) } }
            .launchIn(screenModelScope)

        preferences.migrationSortingMode().changes()
            .onEach { mutableState.update { state -> state.copy(sortingMode = it) } }
            .launchIn(screenModelScope)

        // KMK -->
        preferences.migrationSourceHealth().changes()
            .map { decodeSourceHealth(it).toImmutableMap() }
            .onEach { mutableState.update { state -> state.copy(health = it) } }
            .launchIn(screenModelScope)
        // KMK <--
    }

    fun toggleSortingMode() {
        with(state.value) {
            val newMode = when (sortingMode) {
                SetMigrateSorting.Mode.ALPHABETICAL -> SetMigrateSorting.Mode.TOTAL
                SetMigrateSorting.Mode.TOTAL -> SetMigrateSorting.Mode.ALPHABETICAL
            }

            setMigrateSorting.await(newMode, sortingDirection)
        }
    }

    fun toggleSortingDirection() {
        with(state.value) {
            val newDirection = when (sortingDirection) {
                SetMigrateSorting.Direction.ASCENDING -> SetMigrateSorting.Direction.DESCENDING
                SetMigrateSorting.Direction.DESCENDING -> SetMigrateSorting.Direction.ASCENDING
            }

            setMigrateSorting.await(sortingMode, newDirection)
        }
    }

    // KMK -->
    fun search(query: String?) {
        mutableState.update {
            it.copy(searchQuery = query)
        }
    }

    private var healthCheckJob: Job? = null

    /** Checks every listed installed online source; results are kept in [SourcePreferences.migrationSourceHealth]. */
    fun checkHealth() {
        healthCheckJob?.cancel()
        val sources = state.value.items
            .mapNotNull { (source, _) -> sourceManager.get(source.id) as? CatalogueSource }
            .filter { it.id != LocalSource.ID && it.id != MERGED_SOURCE_ID }
        mutableState.update { state -> state.copy(checking = sources.mapTo(mutableSetOf()) { it.id }.toImmutableSet()) }
        healthCheckJob = screenModelScope.launchIO {
            val semaphore = Semaphore(HEALTH_CHECK_CONCURRENCY)
            sources.forEach { source ->
                launch {
                    val health = semaphore.withPermit { checkSourceHealth(source) }
                    val prefix = "${source.id}\t"
                    preferences.migrationSourceHealth().getAndSet { entries ->
                        entries.filterNot { it.startsWith(prefix) }.toSet() + listOfNotNull(health.encode(source.id))
                    }
                    mutableState.update { state -> state.copy(checking = (state.checking - source.id).toImmutableSet()) }
                }
            }
        }
    }

    fun getHttpSource(sourceId: Long): HttpSource? = sourceManager.get(sourceId) as? HttpSource
    // KMK <--

    @Immutable
    data class State(
        val isLoading: Boolean = true,
        val items: ImmutableList<Pair<Source, Long>> = persistentListOf(),
        val sortingMode: SetMigrateSorting.Mode = SetMigrateSorting.Mode.ALPHABETICAL,
        val sortingDirection: SetMigrateSorting.Direction = SetMigrateSorting.Direction.ASCENDING,
        // KMK -->
        val searchQuery: String? = null,
        /** Last known health per source id. */
        val health: ImmutableMap<Long, SourceHealth> = persistentMapOf(),
        /** Sources being checked right now. */
        val checking: ImmutableSet<Long> = persistentSetOf(),
        // KMK <--
    ) {
        val isEmpty = items.isEmpty()

        // KMK -->
        fun healthOf(sourceId: Long): SourceHealth? = if (sourceId in checking) SourceHealth.Checking else health[sourceId]
        // KMK <--
    }

    sealed interface Event {
        data object FailedFetchingSourcesWithCount : Event
    }
}
