package eu.kanade.presentation.security

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.ui.security.RepressManager
import mihon.app.di.appGraph
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.screens.EmptyScreen

/** Whether the entry is off limits because OtherSide is repressed; null while that's being looked up. */
@Composable
fun rememberIsEntryBlocked(mangaId: Long): Boolean? {
    val context = LocalContext.current
    val blocked by produceState(initialValue = if (RepressManager.isRepressed) null else false, mangaId) {
        context.appGraph.otherSideEntries.isBlockedAsFlow(mangaId).collect { value = it }
    }
    return blocked
}

/** Shown in place of an OtherSide entry or source while OtherSide is repressed. */
@Composable
fun OtherSideBlockedScreen(navigateUp: () -> Unit) {
    // The time may be up already, which only a trusted time check can tell
    LaunchedEffect(Unit) { RepressManager.refresh(force = true) }

    Scaffold(
        topBar = { AppBar(title = null, navigateUp = navigateUp, scrollBehavior = it) },
    ) { contentPadding ->
        EmptyScreen(
            message = "Blocked while OtherSide is repressed",
            modifier = Modifier.padding(contentPadding),
        )
    }
}
