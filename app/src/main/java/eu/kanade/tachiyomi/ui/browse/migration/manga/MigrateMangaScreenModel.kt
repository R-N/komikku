package eu.kanade.tachiyomi.ui.browse.migration.manga

import android.content.Context
import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.data.library.toUpdateErrorMessage
import eu.kanade.tachiyomi.source.Source
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.core.common.utils.mutate
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.InsertLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateErrorMessage.interactor.GetLibraryUpdateErrorMessages
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MigrateMangaScreenModel(
    private val sourceId: Long,
    private val sourceManager: SourceManager = Injekt.get(),
    private val getFavorites: GetFavorites = Injekt.get(),
    // KMK -->
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    private val getLibraryUpdateErrors: GetLibraryUpdateErrors = Injekt.get(),
    private val getLibraryUpdateErrorMessages: GetLibraryUpdateErrorMessages = Injekt.get(),
    private val insertLibraryUpdateErrors: InsertLibraryUpdateErrors = Injekt.get(),
    private val deleteLibraryUpdateErrors: DeleteLibraryUpdateErrors = Injekt.get(),
    private val updateMangaFromRemote: UpdateMangaFromRemote = Injekt.get(),
    // KMK <--
) : StateScreenModel<MigrateMangaScreenModel.State>(State()) {

    private val _events: Channel<MigrationMangaEvent> = Channel()
    val events: Flow<MigrationMangaEvent> = _events.receiveAsFlow()

    // KMK -->
    // First and last selected index in list
    private val selectedPositions: Array<Int> = arrayOf(-1, -1)
    // KMK <--

    init {
        screenModelScope.launch {
            mutableState.update { state ->
                state.copy(source = sourceManager.getOrStub(sourceId))
            }

            getFavorites.subscribe(sourceId)
                .catch {
                    logcat(LogPriority.ERROR, it)
                    _events.send(MigrationMangaEvent.FailedFetchingFavorites)
                    mutableState.update { state ->
                        state.copy(
                            titleList = persistentListOf(),
                            // KMK -->
                            selection = emptySet(),
                            // KMK <--
                        )
                    }
                }
                .map { manga ->
                    manga
                        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
                        .toImmutableList()
                }
                .collectLatest { list ->
                    // KMK -->
                    updateVisibleState { it.copy(titleList = list) }
                    // KMK <--
                }
        }

        // KMK -->
        screenModelScope.launch {
            combine(
                getLibraryManga.subscribe(),
                libraryPreferences.staleThreshold().changes(),
            ) { libraryManga, threshold ->
                val now = System.currentTimeMillis()
                threshold to libraryManga
                    .filter { it.manga.source == sourceId && it.isStale(threshold, now) }
                    .mapTo(mutableSetOf()) { it.id }
            }
                .catch { logcat(LogPriority.ERROR, it) }
                .collectLatest { (threshold, staleIds) ->
                    updateVisibleState {
                        it.copy(
                            staleEnabled = threshold > 0,
                            staleIds = staleIds,
                            staleOnly = it.staleOnly && threshold > 0,
                        )
                    }
                }
        }

        // Failed library updates and entry checks share the same storage
        screenModelScope.launch {
            combine(
                getLibraryUpdateErrors.subscribe(),
                getLibraryUpdateErrorMessages.subscribe(),
            ) { errors, messages ->
                val messageById = messages.associate { it.id to it.message }
                errors.associate { it.mangaId to messageById[it.messageId].orEmpty() }
            }
                .catch { logcat(LogPriority.ERROR, it) }
                .collectLatest { failedUpdates ->
                    updateVisibleState {
                        it.copy(
                            failedUpdates = failedUpdates,
                            failedOnly = it.failedOnly && it.allTitles.any { manga -> manga.id in failedUpdates },
                        )
                    }
                }
        }
        // KMK <--
    }

    fun toggleSelection(
        item: Manga,
        // KMK -->
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        mutableState.update { state ->
            if (item.id in state.selection == selected) return@update state
            val selectedIndex = state.titles.indexOfFirst { it.id == item.id }
            if (selectedIndex < 0) return@update state

            val selection = state.selection.mutate { list ->
                state.titles.run {
                    val firstSelection = list.isEmpty()
                    if (selected) list.add(item.id) else list.remove(item.id)

                    if (selected && fromLongPress) {
                        if (firstSelection) {
                            selectedPositions[0] = selectedIndex
                            selectedPositions[1] = selectedIndex
                        } else {
                            // Try to select the items in-between when possible
                            val range: IntRange
                            if (selectedIndex < selectedPositions[0]) {
                                range = selectedIndex + 1 until selectedPositions[0]
                                selectedPositions[0] = selectedIndex
                            } else if (selectedIndex > selectedPositions[1]) {
                                range = (selectedPositions[1] + 1) until selectedIndex
                                selectedPositions[1] = selectedIndex
                            } else {
                                // Just select itself
                                range = IntRange.EMPTY
                            }

                            range.forEach {
                                val inBetweenItem = get(it)
                                if (inBetweenItem.id !in list) {
                                    list.add(inBetweenItem.id)
                                }
                            }
                        }
                    } else if (!fromLongPress) {
                        if (!selected) {
                            if (selectedIndex == selectedPositions[0]) {
                                selectedPositions[0] = indexOfFirst { it.id in list }
                            } else if (selectedIndex == selectedPositions[1]) {
                                selectedPositions[1] = indexOfLast { it.id in list }
                            }
                        } else {
                            if (selectedIndex < selectedPositions[0]) {
                                selectedPositions[0] = selectedIndex
                            } else if (selectedIndex > selectedPositions[1]) {
                                selectedPositions[1] = selectedIndex
                            }
                        }
                    }
                }
            }
            // KMK <--
            state.copy(selection = selection)
        }
    }

    // KMK -->
    private fun updateSelectedPositions(titles: List<Manga>, selection: Set<Long>) {
        if (selection.isEmpty()) {
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            return
        }

        selectedPositions[0] = titles.indexOfFirst { it.id in selection }
        selectedPositions[1] = titles.indexOfLast { it.id in selection }
    }

    fun toggleAllSelection(selected: Boolean = true) {
        mutableState.update { state ->
            val selection = if (selected) {
                state.titles.mapTo(mutableSetOf()) { it.id }
            } else {
                emptySet()
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            state.copy(selection = selection)
        }
    }

    fun invertSelection() {
        mutableState.update { state ->
            val selection = state.selection.mutate { list ->
                state.titles.forEach { item ->
                    if (!list.remove(item.id)) list.add(item.id)
                }
            }
            selectedPositions[0] = -1
            selectedPositions[1] = -1
            state.copy(selection = selection)
        }
    }
    // KMK <--

    fun clearSelection() {
        // KMK -->
        toggleAllSelection(false)
        // KMK <--
    }

    // KMK -->
    fun toggleFailedOnly() {
        updateVisibleState { it.copy(failedOnly = !it.failedOnly) }
    }

    private var checkJob: Job? = null

    /**
     * Refreshes the chapter list of the selected entries (or all shown ones) like a library update,
     * recording failures in library update errors and clearing them on success.
     * Calling it again while a check runs stops that check.
     */
    fun checkEntries(context: Context) {
        if (checkJob?.isActive == true) {
            checkJob?.cancel()
            return
        }
        val current = state.value
        val entries = if (current.selectionMode) current.titles.filter { it.id in current.selection } else current.titles
        if (entries.isEmpty()) return
        val ids = entries.mapTo(mutableSetOf()) { it.id }
        mutableState.update { it.copy(checking = it.checking + ids) }
        clearSelection()
        checkJob = screenModelScope.launchIO {
            try {
                // One at a time like library updates, to avoid hammering the source
                entries.forEach { manga ->
                    val result = updateMangaFromRemote(manga, fetchChapters = true)
                    // UpdateMangaFromRemote reports cancellation as a failure: don't record it
                    ensureActive()
                    result
                        .onSuccess { deleteLibraryUpdateErrors.deleteMangaError(listOf(manga.id)) }
                        .onFailure { e ->
                            insertLibraryUpdateErrors.upsert(
                                mangaId = manga.id,
                                message = e.toUpdateErrorMessage(context)
                                    ?: context.stringResource(MR.strings.unknown_error),
                            )
                        }
                    mutableState.update { it.copy(checking = it.checking - manga.id) }
                }
            } finally {
                mutableState.update { it.copy(checking = it.checking - ids) }
            }
        }
    }

    fun toggleStaleOnly() {
        updateVisibleState { it.copy(staleOnly = !it.staleOnly) }
    }

    /** Applies [transform] and drops selected entries that are no longer visible. */
    private fun updateVisibleState(transform: (State) -> State) {
        mutableState.update { state ->
            val newState = transform(state)
            val visibleIds = newState.titles.mapTo(mutableSetOf()) { it.id }
            val selection = newState.selection.intersect(visibleIds)
            updateSelectedPositions(newState.titles, selection)
            newState.copy(selection = selection)
        }
    }
    // KMK <--

    @Immutable
    data class State(
        val source: Source? = null,
        val selection: Set<Long> = emptySet(),
        private val titleList: ImmutableList<Manga>? = null,
        // KMK -->
        val staleEnabled: Boolean = false,
        val staleIds: Set<Long> = emptySet(),
        val staleOnly: Boolean = false,
        /** Last failed update message per entry id. */
        val failedUpdates: Map<Long, String> = emptyMap(),
        val failedOnly: Boolean = false,
        /** Entries being checked right now. */
        val checking: Set<Long> = emptySet(),
        // KMK <--
    ) {

        // KMK -->
        val allTitles: ImmutableList<Manga>
            get() = titleList ?: persistentListOf()

        val hasFailedUpdates: Boolean
            get() = allTitles.any { it.id in failedUpdates }

        /** Active filters show entries matching any of them. */
        val titles: ImmutableList<Manga> = (titleList ?: persistentListOf())
            .let { list ->
                if (!staleOnly && !failedOnly) return@let list
                list.filter { (staleOnly && it.id in staleIds) || (failedOnly && it.id in failedUpdates) }
                    .toImmutableList()
            }
        // KMK <--

        val isLoading: Boolean
            get() = source == null || titleList == null

        val isEmpty: Boolean
            get() = titles.isEmpty()

        val selectionMode = selection.isNotEmpty()
    }
}

sealed interface MigrationMangaEvent {
    data object FailedFetchingFavorites : MigrationMangaEvent
}
