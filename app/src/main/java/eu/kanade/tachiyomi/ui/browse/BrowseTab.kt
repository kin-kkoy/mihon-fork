package eu.kanade.tachiyomi.ui.browse

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.TabbedScreen
import eu.kanade.presentation.security.RepressDurationDialog
import eu.kanade.presentation.security.rememberOtherSideGate
import eu.kanade.presentation.util.Tab
import eu.kanade.presentation.util.rememberAnimatedVectorPainter
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsViewModel
import eu.kanade.tachiyomi.ui.browse.extension.extensionsTab
import eu.kanade.tachiyomi.ui.browse.migration.sources.migrateSourceTab
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.sourcesTab
import eu.kanade.tachiyomi.ui.library.OtherSideColorScheme
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.security.RepressManager
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

data object BrowseTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val enter = AnimatedImageVector.animatedVectorResource(R.drawable.animated_browse_enter)
            val exit = AnimatedImageVector.animatedVectorResource(R.drawable.animated_browse_exit)
            return TabOptions(
                index = 3u,
                title = stringResource(MR.strings.browse),
                icon = rememberAnimatedVectorPainter(enter, exit, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        navigator.push(GlobalSearchScreen())
    }

    private val switchToExtensionTabChannel = Channel<Unit>(1, BufferOverflow.DROP_OLDEST)

    fun showExtension() {
        switchToExtensionTabChannel.trySend(Unit)
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()

        // Hoisted for extensions tab's search bar
        val extensionsViewModel = metroViewModel<ExtensionsViewModel>()
        val extensionsSearchQuery by extensionsViewModel.searchQuery.collectAsStateWithLifecycle()

        val tabs = listOf(
            sourcesTab(),
            extensionsTab(extensionsViewModel),
            migrateSourceTab(),
        )

        val state = rememberPagerState { tabs.size }

        // OtherSide: reveal NSFW sources/extensions with a distinct dark-purple theme and a
        // circular-reveal wipe expanding from the toggle button beside the "Browse" title.
        val otherSideEnabled by OtherSideBrowseState.enabled.collectAsState()
        val graphicsLayer = rememberGraphicsLayer()
        var revealOrigin by remember { mutableStateOf<Offset?>(null) }
        var revealing by remember { mutableStateOf(false) }
        var oldSnapshot by remember { mutableStateOf<ImageBitmap?>(null) }
        val revealProgress = remember { Animatable(0f) }

        // Gate entering OtherSide behind the Suppress PIN (no-op when Suppress is off).
        val gate = rememberOtherSideGate()
        val doToggleOtherSide: () -> Unit = {
            scope.launch {
                // Capture the OLD-themed frame, THEN flip the mode, then wipe a growing circle
                // that reveals the NEW theme underneath the old snapshot. Icon + ripple are one.
                val old = runCatching { graphicsLayer.toImageBitmap() }.getOrNull()
                OtherSideBrowseState.enabled.update { !it && !RepressManager.isRepressed }
                oldSnapshot = old
                revealing = old != null
                if (old != null) {
                    revealProgress.snapTo(0f)
                    revealProgress.animateTo(1f, animationSpec = tween(durationMillis = 550))
                }
                revealing = false
                oldSnapshot = null
            }
        }
        val onToggleOtherSide: () -> Unit = {
            // Only entering OtherSide (normal -> other) requires the PIN; leaving is ungated.
            if (!otherSideEnabled) gate(doToggleOtherSide) else doToggleOtherSide()
        }

        // In-OtherSide repress shortcut: shake the scaffold + ripple back to Normal on confirm.
        var showRepressDialog by remember { mutableStateOf(false) }
        val shakeX = remember { Animatable(0f) }
        var shakeTrigger by remember { mutableIntStateOf(0) }
        LaunchedEffect(shakeTrigger) {
            if (shakeTrigger > 0) {
                shakeX.snapTo(0f)
                for (target in listOf(-16f, 14f, -10f, 7f, -3f, 0f)) {
                    shakeX.animateTo(target, animationSpec = tween(durationMillis = 75))
                }
            }
        }

        // The crossover toggle beside the "Browse" title belongs to the Sources sub-tab only
        // (page 0). Hide it on Extensions and Migrate, and leave OtherSide mode when switching away.
        val onSourcesPage = state.currentPage == 0
        LaunchedEffect(onSourcesPage) {
            if (!onSourcesPage && OtherSideBrowseState.enabled.value) {
                OtherSideBrowseState.enabled.value = false
            }
        }

        val browseContent = @Composable {
            TabbedScreen(
                titleRes = MR.strings.browse,
                tabs = tabs,
                state = state,
                searchQuery = extensionsSearchQuery,
                onChangeSearchQuery = extensionsViewModel::search,
                otherSideEnabled = otherSideEnabled,
                onClickOtherSide = if (onSourcesPage) onToggleOtherSide else null,
                onOtherSideOriginChanged = { revealOrigin = it },
                onRepressShortcut = if (onSourcesPage) {
                    { showRepressDialog = true }
                } else {
                    null
                },
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { translationX = shakeX.value.dp.toPx() },
        ) {
            // Continuously record the live (already-themed) Browse frame into a graphics layer
            // so we can snapshot the OLD theme the instant the toggle is tapped.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        graphicsLayer.record { this@drawWithContent.drawContent() }
                        drawLayer(graphicsLayer)
                    },
            ) {
                if (otherSideEnabled && onSourcesPage) {
                    MaterialTheme(colorScheme = OtherSideColorScheme) { browseContent() }
                } else {
                    browseContent()
                }
            }

            val snapshot = oldSnapshot
            if (revealing && snapshot != null) {
                // Draw the OLD-theme snapshot everywhere EXCEPT inside the growing circle, so the
                // NEW theme underneath is revealed element-by-element as the edge sweeps past.
                Canvas(modifier = Modifier.fillMaxSize()) {
                    if (size.minDimension <= 0f) return@Canvas
                    val origin = revealOrigin ?: Offset(size.width, 0f)
                    val maxRadius = listOf(
                        Offset(0f, 0f),
                        Offset(size.width, 0f),
                        Offset(0f, size.height),
                        Offset(size.width, size.height),
                    ).maxOf { (it - origin).getDistance() }
                    val radius = revealProgress.value * maxRadius
                    val path = Path().apply {
                        addRect(Rect(Offset.Zero, size))
                        addOval(Rect(center = origin, radius = radius))
                        fillType = PathFillType.EvenOdd
                    }
                    clipPath(path) {
                        drawImage(image = snapshot)
                    }
                    // Leading-edge ripple: a faded-white ring at the wavefront.
                    val ringAlpha = (0.35f * (1f - revealProgress.value)).coerceAtLeast(0f)
                    if (ringAlpha > 0f && radius > 0f) {
                        drawCircle(
                            color = Color.White.copy(alpha = ringAlpha),
                            radius = radius,
                            center = origin,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                    }
                }
            }
        }

        if (showRepressDialog) {
            RepressDurationDialog(
                title = "Repress OtherSide",
                warning = "This locks OtherSide for the whole time you pick. " +
                    "You cannot cancel it, shorten it, or undo it once it starts.",
                confirmLabel = "Repress",
                onConfirm = { millis ->
                    showRepressDialog = false
                    RepressManager.repress(millis)
                    // Ripple back to Normal (same path the crossover uses) and shake together.
                    if (OtherSideBrowseState.enabled.value) doToggleOtherSide()
                    shakeTrigger++
                },
                onDismiss = { showRepressDialog = false },
            )
        }

        LaunchedEffect(Unit) {
            switchToExtensionTabChannel.receiveAsFlow()
                .collectLatest { state.scrollToPage(1) }
        }

        LaunchedEffect(Unit) {
            (context as? MainActivity)?.ready = true
        }
    }
}
