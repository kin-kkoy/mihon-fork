package eu.kanade.tachiyomi.ui.browse.source.globalsearch

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import eu.kanade.domain.otherside.OtherSideEntries
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.OtherSideBrowseState
import eu.kanade.tachiyomi.ui.security.RepressManager
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.service.SourceManager

@AssistedInject
class GlobalSearchViewModel(
    @Assisted initialQuery: String,
    @Assisted initialExtensionFilter: String?,
    sourcePreferences: SourcePreferences,
    sourceManager: SourceManager,
    extensionManager: ExtensionManager,
    networkToLocalManga: NetworkToLocalManga,
    getManga: GetManga,
    private val preferences: SourcePreferences,
    otherSideEntries: OtherSideEntries,
) : SearchViewModel(
    initialState = State(searchQuery = initialQuery),
    sourcePreferences = sourcePreferences,
    sourceManager = sourceManager,
    extensionManager = extensionManager,
    networkToLocalManga = networkToLocalManga,
    getManga = getManga,
    preferences = preferences,
) {

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    interface Factory : ManualViewModelAssistedFactory {
        fun create(initialQuery: String, initialExtensionFilter: String?): GlobalSearchViewModel
    }

    // Opening the search from Browse's OtherSide view (already past the PIN) starts on that side
    private val _otherSideMode = otherSideEntries.modeIn(
        scope = viewModelScope,
        initial = OtherSideBrowseState.enabled.value && !RepressManager.isRepressed,
    )

    /** Whether the OtherSide sources are searched instead of the normal ones. */
    val otherSideMode = _otherSideMode.asStateFlow()

    private val selectedSourcesPref
        get() = if (_otherSideMode.value) {
            preferences.globalSearchSelectedOtherSideSources
        } else {
            preferences.globalSearchSelectedSources
        }

    init {
        extensionFilter = initialExtensionFilter
        // Fill the "Sources · N" picker even before the first search.
        loadSources()
        if (initialQuery.isNotBlank() || !initialExtensionFilter.isNullOrBlank()) {
            search()
        }
        // Also when a repression sends it back to the normal side
        _otherSideMode.drop(1).onEach { reloadSources() }.launchIn(viewModelScope)
    }

    fun toggleOtherSide() {
        _otherSideMode.update { !it && !RepressManager.isRepressed }
    }

    override suspend fun getEnabledSources(): List<Source> {
        val sources = super.getEnabledSources()
        // A search limited to one extension (e.g. from a link) searches it whichever side it's on
        if (!extensionFilter.isNullOrEmpty()) return sources

        val otherSideIds = preferences.otherSideSourceIds.get()
        val otherSide = _otherSideMode.value
        return sources.filter { (it.id.toString() in otherSideIds) == otherSide }
    }

    override fun getInitialSelectedSourceIds(enabledSources: List<Source>): Set<Long> {
        val saved = selectedSourcesPref.get()
        val ids = enabledSources.map { it.id }.filter { it.toString() in saved }.toSet()
        return when {
            ids.isNotEmpty() -> ids
            // Nothing ticked yet: every OtherSide source, or the pinned normal ones, so the picker isn't empty
            _otherSideMode.value -> enabledSources.map { it.id }.toSet()
            else -> enabledSources.map { it.id }.filter { it.toString() in pinnedSources }.toSet()
        }
    }

    override fun persistSelection(ids: Set<Long>) {
        selectedSourcesPref.set(ids.map { it.toString() }.toSet())
    }
}
