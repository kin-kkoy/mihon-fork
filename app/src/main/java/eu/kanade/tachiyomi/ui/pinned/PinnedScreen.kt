package eu.kanade.tachiyomi.ui.pinned

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.domain.chapter.service.ChapterPinStore
import eu.kanade.domain.chapter.service.PinSection
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.manga.components.EntryRef
import eu.kanade.presentation.manga.components.ManageSectionsDialog
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.manga.components.PinSectionHeader
import eu.kanade.presentation.manga.components.SplitBookmarkIcon
import eu.kanade.presentation.manga.components.pinnedGlow
import eu.kanade.presentation.security.OtherSideRevealBox
import eu.kanade.presentation.security.rememberOtherSideGate
import eu.kanade.presentation.security.rememberOtherSideReveal
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.security.RepressManager
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.OpenInNew
import mihon.icons.materialsymbols.rounded.Edit
import mihon.icons.materialsymbols.rounded.KeyboardArrowDown
import mihon.icons.materialsymbols.rounded.KeyboardArrowRight
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen

/**
 * Every pinned chapter and note across the library, as one card per entry; tapping a card shows
 * that entry's pins grouped by section. Has its own OtherSide crossover (yin-yang + ripple,
 * PIN-gated, inert while repressed): each side only lists its own manga, and sections used only
 * on the other side are hidden.
 */
class PinnedScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val viewModel = metroViewModel<PinnedViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()

        val reveal = rememberOtherSideReveal()
        val gate = rememberOtherSideGate()
        val crossover: () -> Unit = { reveal.crossover(viewModel::toggleOtherSide) }
        val onYinYang: () -> Unit = { if (!state.otherSideMode) gate(crossover) else crossover() }

        var manageSections by remember { mutableStateOf(false) }
        // Hoisted so the card list keeps its scroll position while an entry is open
        val cardListState = rememberLazyListState()

        BackHandler(enabled = state.view != PinnedView.Cards) { viewModel.open(PinnedView.Cards) }

        val openReader: (PinnedEntry) -> Unit = {
            context.startActivity(ReaderActivity.newIntent(context, it.manga.id, it.chapter.id))
        }
        val openManga: (Manga) -> Unit = { navigator.push(MangaScreen(it.id)) }

        OtherSideRevealBox(reveal = reveal, otherSide = state.otherSideMode) {
            val view = state.view
            val card = state.openCard
            Scaffold(
                topBar = { scrollBehavior ->
                    AppBar(
                        title = if (view is PinnedView.Entry) card?.manga?.title ?: "Pinned" else "Pinned",
                        navigateUp = {
                            if (view != PinnedView.Cards) viewModel.open(PinnedView.Cards) else navigator.pop()
                        },
                        actions = {
                            if (view == PinnedView.Cards) {
                                IconButton(
                                    onClick = onYinYang,
                                    modifier = Modifier
                                        .onGloballyPositioned { reveal.origin = it.boundsInWindow().center }
                                        .alpha(if (RepressManager.isRepressed) 0.38f else 1f),
                                ) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_otherside),
                                        contentDescription = "OtherSide",
                                        tint = if (state.otherSideMode) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            LocalContentColor.current
                                        },
                                    )
                                }
                            } else if (card != null) {
                                IconButton(onClick = { openManga(card.manga) }) {
                                    Icon(
                                        imageVector = MaterialSymbols.AutoMirroredRounded.OpenInNew,
                                        contentDescription = "Open entry",
                                    )
                                }
                            }
                            IconButton(onClick = { manageSections = true }) {
                                Icon(MaterialSymbols.Rounded.Edit, contentDescription = "Manage sections")
                            }
                        },
                        scrollBehavior = scrollBehavior,
                    )
                },
            ) { paddingValues ->
                when {
                    state.loading -> LoadingScreen(Modifier.padding(paddingValues))
                    view == PinnedView.Cards -> PinnedCards(
                        state = state,
                        listState = cardListState,
                        contentPadding = paddingValues,
                        onOpen = { viewModel.open(PinnedView.Entry(it.manga.id)) },
                        onLongClick = { openManga(it.manga) },
                    )
                    // Every pin of the entry was removed (or it moved to the other side)
                    card == null -> EmptyScreen(
                        message = "No pins on this entry anymore",
                        modifier = Modifier.padding(paddingValues),
                    )
                    else -> EntryPins(
                        card = card,
                        contentPadding = paddingValues,
                        onOpenManga = { openManga(card.manga) },
                        onClick = openReader,
                        onLongClick = { openManga(it.manga) },
                    )
                }
            }
        }

        if (manageSections) {
            val entryKey = state.openCard?.manga?.let { ChapterPinStore.mangaKey(it) }
            ManageSectionsDialog(
                store = viewModel.store,
                sections = state.visibleSections,
                entries = state.sideManga.map { EntryRef(ChapterPinStore.mangaKey(it), it.title) },
                ownerTitle = state::ownerTitle,
                contextEntry = entryKey,
                subtitle = buildString {
                    append("Rename, recolor (tap the dot), change scope (tap the chip) or delete.")
                    if (state.otherSideMode) append(" OtherSide: only sections used here are listed.")
                },
                startAdding = false,
                onDismissRequest = { manageSections = false },
            )
        }
    }
}

private fun pinCountLabel(card: PinnedCard): String = buildString {
    val pins = card.pins.size
    append(if (pins == 1) "1 pin" else "$pins pins")
    when (card.noteCount) {
        0 -> Unit
        1 -> append(" · 1 note")
        else -> append(" · ${card.noteCount} notes")
    }
}

@Composable
private fun PinnedCards(
    state: PinnedViewModel.State,
    listState: LazyListState,
    contentPadding: PaddingValues,
    onOpen: (PinnedCard) -> Unit,
    onLongClick: (PinnedCard) -> Unit,
) {
    if (state.cards.isEmpty()) {
        EmptyScreen(
            message = if (state.otherSideMode) {
                "Nothing pinned on the OtherSide"
            } else {
                "Nothing pinned yet. Hold the bookmark button in the reader to pin a chapter."
            },
            modifier = Modifier.padding(contentPadding),
        )
        return
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(
            start = 14.dp,
            end = 14.dp,
            top = contentPadding.calculateTopPadding() + 8.dp,
            bottom = contentPadding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(state.cards, key = { it.manga.id }) { card ->
            EntryCard(card = card, onClick = { onOpen(card) }, onLongClick = { onLongClick(card) })
        }
    }
}

/** Thin strip split evenly between the section colors (outline when there are only notes). */
@Composable
private fun SectionStripe(sections: List<PinSection>) {
    val colors = sections.map { Color(it.color) }.ifEmpty { listOf(MaterialTheme.colorScheme.outline) }
    Row(Modifier.fillMaxWidth().height(6.dp)) {
        colors.forEach { Box(Modifier.weight(1f).fillMaxHeight().background(it)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryCard(card: PinnedCard, onClick: () -> Unit, onLongClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Column {
            SectionStripe(card.sections)
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MangaCover.Book(data = card.manga.asMangaCover(), modifier = Modifier.height(88.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = card.manga.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = pinCountLabel(card),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    // A single pin: show which chapter right on the card
                    card.pins.singleOrNull()?.let { only ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            SplitBookmarkIcon(
                                colors = only.pin.sections.map { Color(it.color) },
                                contentDescription = null,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = only.chapter.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (card.sections.isNotEmpty() || card.notesOnly.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(top = 2.dp),
                        ) {
                            card.sections.forEach { section -> SectionDot(Color(section.color), section.name) }
                            if (card.notesOnly.isNotEmpty()) {
                                SectionDot(MaterialTheme.colorScheme.outline, "Notes")
                            }
                        }
                    }
                }
                Icon(
                    imageVector = MaterialSymbols.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SectionDot(color: Color, name: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Text(
            text = name,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Key of the notes-only group in the collapsed set (section ids start at 1). */
private const val NOTES_GROUP = -1L

/** One entry's pins: a header with the cover, then a collapsible group per section, then notes. */
@Composable
private fun EntryPins(
    card: PinnedCard,
    contentPadding: PaddingValues,
    onOpenManga: () -> Unit,
    onClick: (PinnedEntry) -> Unit,
    onLongClick: (PinnedEntry) -> Unit,
) {
    // Group ids the user collapsed; reset when another entry is opened
    val collapsed = remember(card.manga.id) { mutableStateListOf<Long>() }
    val toggle: (Long) -> Unit = { id -> if (id in collapsed) collapsed.remove(id) else collapsed.add(id) }

    LazyColumn(contentPadding = contentPadding) {
        item(key = "header") { EntryHeader(card = card, onOpenManga = onOpenManga) }
        card.sections.forEach { section ->
            val pins = card.pinsIn(section)
            if (pins.isEmpty()) return@forEach
            val expanded = section.id !in collapsed
            item(key = "section-${section.id}") {
                PinSectionHeader(
                    section = section,
                    count = pins.size,
                    expanded = expanded,
                    onClick = { toggle(section.id) },
                )
            }
            if (expanded) {
                items(pins, key = { "section-${section.id}-${it.chapter.id}" }) { entry ->
                    PinnedRow(
                        entry = entry,
                        inSection = section,
                        onClick = { onClick(entry) },
                        onLongClick = { onLongClick(entry) },
                    )
                }
            }
        }
        val notes = card.notesOnly
        if (notes.isNotEmpty()) {
            val expanded = NOTES_GROUP !in collapsed
            item(key = "notes") {
                NotesGroupHeader(count = notes.size, expanded = expanded, onClick = { toggle(NOTES_GROUP) })
            }
            if (expanded) {
                items(notes, key = { "notes-${it.chapter.id}" }) { entry ->
                    PinnedRow(
                        entry = entry,
                        inSection = null,
                        onClick = { onClick(entry) },
                        onLongClick = { onLongClick(entry) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EntryHeader(card: PinnedCard, onOpenManga: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MangaCover.Book(
            data = card.manga.asMangaCover(),
            modifier = Modifier.height(104.dp),
            onClick = onOpenManga,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = card.manga.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = pinCountLabel(card),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(onClick = onOpenManga, modifier = Modifier.padding(top = 4.dp)) {
                Text("Open entry")
            }
        }
    }
}

/** Collapsible header of the notes-only group; same look as [PinSectionHeader]. */
@Composable
private fun NotesGroupHeader(count: Int, expanded: Boolean, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val rotation by animateFloatAsState(if (expanded) 0f else -90f, label = "caret")
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(painterResource(R.drawable.ic_chapter_note_24dp), null, Modifier.size(16.dp), tint = color)
        Text(
            text = "NOTES · $count",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.weight(1f),
        )
        Icon(
            imageVector = MaterialSymbols.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = color,
            modifier = Modifier.rotate(rotation),
        )
    }
}

/**
 * One pinned chapter inside an entry. [inSection] is the group it's listed under (null = notes);
 * its other sections show as "Also in".
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PinnedRow(
    entry: PinnedEntry,
    inSection: PinSection?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val section = inSection ?: entry.pin.primary
    val color = section?.let { Color(it.color) } ?: MaterialTheme.colorScheme.primary
    val others = entry.pin.sections.filter { it.id != section?.id }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .then(if (section != null) Modifier.pinnedGlow(listOf(color)) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SplitBookmarkIcon(
            colors = (listOfNotNull(section) + others).map { Color(it.color) },
            contentDescription = null,
            modifier = Modifier.padding(top = 1.dp).size(18.dp),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.chapter.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.pin.note.isNotBlank()) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 3.dp)) {
                    Icon(painterResource(R.drawable.ic_chapter_note_24dp), null, tint = color, modifier = Modifier.size(13.dp))
                    Text(
                        text = entry.pin.note,
                        style = MaterialTheme.typography.bodySmall,
                        color = color,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (others.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(top = 3.dp),
                ) {
                    Text(
                        text = "Also in",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    others.forEach { other -> SectionDot(Color(other.color), other.name) }
                }
            }
        }
    }
}
