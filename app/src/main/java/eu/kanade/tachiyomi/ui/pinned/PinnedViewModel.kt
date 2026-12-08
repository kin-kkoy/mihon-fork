package eu.kanade.tachiyomi.ui.pinned

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.domain.chapter.service.ChapterPin
import eu.kanade.domain.chapter.service.ChapterPinStore
import eu.kanade.domain.chapter.service.PinSection
import eu.kanade.domain.chapter.service.ResolvedPin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.Manga

/** One pinned chapter (or note) across the whole library. */
@Immutable
data class PinnedEntry(
    val manga: Manga,
    val chapter: Chapter,
    val pin: ResolvedPin,
    val otherSide: Boolean,
)

/** The entry an entry section belongs to (null manga = no longer in the database). */
@Immutable
data class SectionOwner(val manga: Manga?, val otherSide: Boolean)

/**
 * One card on the main view: an entry and all of its pins (and notes) on the current side.
 * [sections] are the sections its pins use, entry sections first, in the order they were made.
 */
@Immutable
data class PinnedCard(val manga: Manga, val pins: List<PinnedEntry>, val sections: List<PinSection>) {
    val noteCount: Int get() = pins.count { it.pin.note.isNotBlank() }

    /** Chapters in [section], by chapter number. */
    fun pinsIn(section: PinSection) = pins.filter { e -> e.pin.sections.any { it.id == section.id } }

    /** Pins that are only a note (no section). */
    val notesOnly: List<PinnedEntry> get() = pins.filter { it.pin.sections.isEmpty() }
}

/** What the screen shows: the entry cards, or the pins of one entry. */
sealed interface PinnedView {
    data object Cards : PinnedView
    data class Entry(val mangaId: Long) : PinnedView
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class PinnedViewModel(
    val store: ChapterPinStore,
    private val libraryPreferences: LibraryPreferences,
    private val getMangaByUrlAndSourceId: GetMangaByUrlAndSourceId,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getCategories: GetCategories,
) : ViewModel() {

    private val mutableState = MutableStateFlow(State())
    val state: StateFlow<State> = mutableState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            combine(
                store.sections,
                store.pins,
                libraryPreferences.otherSideCategoryIds.changes(),
            ) { sections, pins, otherSideIds -> Triple(sections, pins, otherSideIds) }
                .collectLatest { (sections, pins, otherSideIds) ->
                    val entries = loadEntries(sections, pins, otherSideIds)
                    val owners = loadSectionOwners(sections, entries, otherSideIds)
                    mutableState.update {
                        it.copy(loading = false, sections = sections, entries = entries, sectionOwners = owners)
                    }
                }
        }
    }

    private suspend fun loadEntries(
        sections: List<PinSection>,
        pins: Map<String, ChapterPin>,
        otherSideIds: Set<String>,
    ): List<PinnedEntry> {
        // Keys are "source|mangaUrl|chapterUrl"; look each manga up once.
        val byManga = pins.entries.mapNotNull { (key, pin) ->
            val parts = key.split('|', limit = 3)
            val source = parts.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            if (parts.size < 3) return@mapNotNull null
            Triple(source to parts[1], parts[2], pin)
        }.groupBy({ it.first }, { it.second to it.third })

        return byManga.flatMap { (mangaKey, chapterPins) ->
            val manga = getMangaByUrlAndSourceId.await(mangaKey.second, mangaKey.first) ?: return@flatMap emptyList()
            val chaptersByUrl = getChaptersByMangaId.await(manga.id).associateBy { it.url }
            val otherSide = getCategories.await(manga.id).any { it.id.toString() in otherSideIds }
            chapterPins.mapNotNull { (chapterUrl, pin) ->
                val chapter = chaptersByUrl[chapterUrl] ?: return@mapNotNull null
                val resolved = ChapterPinStore.resolve(pin, sections) ?: return@mapNotNull null
                PinnedEntry(manga, chapter, resolved, otherSide)
            }
        }.sortedWith(compareBy({ it.manga.title.lowercase() }, { it.chapter.chapterNumber }))
    }

    /** The manga each entry section belongs to, and whether it's on the OtherSide. */
    private suspend fun loadSectionOwners(
        sections: List<PinSection>,
        entries: List<PinnedEntry>,
        otherSideIds: Set<String>,
    ): Map<String, SectionOwner> {
        val known = entries.associate { ChapterPinStore.mangaKey(it.manga) to SectionOwner(it.manga, it.otherSide) }
        return sections.mapNotNull { it.manga }.distinct().associateWith { key ->
            known[key] ?: run {
                val parts = key.split('|', limit = 2)
                val manga = parts.getOrNull(0)?.toLongOrNull()?.let { source ->
                    parts.getOrNull(1)?.let { url -> getMangaByUrlAndSourceId.await(url, source) }
                }
                val otherSide = manga != null && getCategories.await(manga.id).any { it.id.toString() in otherSideIds }
                SectionOwner(manga, otherSide)
            }
        }
    }

    fun toggleOtherSide() {
        mutableState.update { it.copy(otherSideMode = !it.otherSideMode, view = PinnedView.Cards) }
    }

    fun open(view: PinnedView) {
        mutableState.update { it.copy(view = view) }
    }

    @Immutable
    data class State(
        val loading: Boolean = true,
        val sections: List<PinSection> = emptyList(),
        val entries: List<PinnedEntry> = emptyList(),
        val otherSideMode: Boolean = false,
        val view: PinnedView = PinnedView.Cards,
        val sectionOwners: Map<String, SectionOwner> = emptyMap(),
    ) {
        /** Everything on the current side (normal or OtherSide). */
        val sideEntries: List<PinnedEntry> by lazy { entries.filter { it.otherSide == otherSideMode } }

        /** Manga with pins on this side (new entry sections can belong to these). */
        val sideManga: List<Manga> by lazy { sideEntries.map { it.manga }.distinctBy { it.id } }

        /** One card per entry with pins on this side, by title ([entries] is already sorted that way). */
        val cards: List<PinnedCard> by lazy {
            val ordered = sections.filterNot { it.isShared } + sections.filter { it.isShared }
            sideEntries.groupBy { it.manga.id }.values.map { pins ->
                val used = pins.flatMap { e -> e.pin.sections.map { it.id } }.toSet()
                PinnedCard(pins.first().manga, pins, ordered.filter { it.id in used })
            }
        }

        /** The card of the entry being viewed, if it still has pins on this side. */
        val openCard: PinnedCard? by lazy {
            (view as? PinnedView.Entry)?.let { v -> cards.find { it.manga.id == v.mangaId } }
        }

        /**
         * Sections shown on this side: the ones used here, plus brand-new empty ones. A section
         * used only on the other side stays hidden, so OtherSide section names never leak.
         */
        val visibleSections: List<PinSection> by lazy {
            sections.filter { section ->
                val owner = section.manga
                if (owner != null) {
                    // Entry sections follow their manga's side
                    (sectionOwners[owner]?.otherSide ?: false) == otherSideMode
                } else {
                    val uses = entries.filter { e -> e.pin.sections.any { it.id == section.id } }
                    uses.isEmpty() || uses.any { it.otherSide == otherSideMode }
                }
            }
        }

        /** Title of the entry an entry section belongs to. */
        fun ownerTitle(section: PinSection): String? = section.manga?.let { sectionOwners[it]?.manga?.title }
    }
}
