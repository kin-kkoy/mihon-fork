package eu.kanade.domain.otherside

import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga

/**
 * Decides which entries belong to the OtherSide:
 * - an entry in the library goes by its categories: it's OtherSide when any of them is marked OtherSide
 * - any other entry goes by its source
 */
@Inject
class OtherSideEntries(
    private val getLibraryManga: GetLibraryManga,
    private val getManga: GetManga,
    private val getCategories: GetCategories,
    private val libraryPreferences: LibraryPreferences,
    private val sourcePreferences: SourcePreferences,
    private val securityPreferences: SecurityPreferences,
) {

    /** A snapshot of the rule, cheap to ask about many entries. */
    class Classifier internal constructor(
        private val libraryIds: Set<Long>,
        private val otherSideLibraryIds: Set<Long>,
        private val otherSideSourceIds: Set<String>,
    ) {
        fun isOtherSide(mangaId: Long, sourceId: Long): Boolean =
            if (mangaId in libraryIds) mangaId in otherSideLibraryIds else sourceId.toString() in otherSideSourceIds

        fun isOtherSide(manga: Manga): Boolean = isOtherSide(manga.id, manga.source)

        override fun equals(other: Any?) = other is Classifier &&
            libraryIds == other.libraryIds &&
            otherSideLibraryIds == other.otherSideLibraryIds &&
            otherSideSourceIds == other.otherSideSourceIds

        override fun hashCode() = 31 * otherSideLibraryIds.hashCode() + otherSideSourceIds.hashCode()
    }

    fun subscribe(): Flow<Classifier> = combine(
        getLibraryManga.subscribe()
            .map { library -> library.associate { it.id to it.categories } }
            .distinctUntilChanged(),
        libraryPreferences.otherSideCategoryIds.changes(),
        sourcePreferences.otherSideSourceIds.changes(),
    ) { categoriesByManga, categoryIds, sourceIds ->
        Classifier(
            libraryIds = categoriesByManga.keys,
            otherSideLibraryIds = categoriesByManga
                .filterValues { categories -> categories.any { it.toString() in categoryIds } }
                .keys,
            otherSideSourceIds = sourceIds,
        )
    }
        .distinctUntilChanged()

    suspend fun await(): Classifier = subscribe().first()

    suspend fun isOtherSide(manga: Manga): Boolean {
        if (!manga.favorite) return manga.source.toString() in sourcePreferences.otherSideSourceIds.get()
        val categoryIds = libraryPreferences.otherSideCategoryIds.get()
        return categoryIds.isNotEmpty() && getCategories.await(manga.id).any { it.id.toString() in categoryIds }
    }

    /** Whether the entry can't be opened right now, because it's OtherSide and OtherSide is repressed. */
    fun isBlockedAsFlow(mangaId: Long): Flow<Boolean> = combine(
        getManga.subscribe(mangaId),
        getCategories.subscribe(mangaId),
        libraryPreferences.otherSideCategoryIds.changes(),
        sourcePreferences.otherSideSourceIds.changes(),
        securityPreferences.otherSideRepressedUntil.changes(),
    ) { manga, categories, categoryIds, sourceIds, repressedUntil ->
        when {
            repressedUntil <= 0 -> false
            manga.favorite -> categories.any { it.id.toString() in categoryIds }
            else -> manga.source.toString() in sourceIds
        }
    }
        .distinctUntilChanged()

    /** A screen's normal/OtherSide switch. Starts on the normal side and returns to it once OtherSide is repressed. */
    fun modeIn(scope: CoroutineScope, initial: Boolean = false): MutableStateFlow<Boolean> {
        val mode = MutableStateFlow(initial)
        securityPreferences.otherSideRepressedUntil.changes()
            .filter { it > 0 }
            .onEach { mode.value = false }
            .launchIn(scope)
        return mode
    }
}
