package eu.kanade.presentation.security

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.security.RepressManager

/**
 * The yin-yang that crosses a screen between its normal and OtherSide view, with the [reveal] ripple.
 * Crossing over is PIN-gated and inert while repressed; going back never is.
 */
@Composable
fun OtherSideCrossoverButton(
    active: Boolean,
    reveal: OtherSideReveal,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val gate = rememberOtherSideGate()
    val crossover: () -> Unit = { reveal.crossover(onToggle) }
    IconButton(
        onClick = { if (active) crossover() else gate(crossover) },
        modifier = modifier
            .onGloballyPositioned { reveal.origin = it.boundsInWindow().center }
            .alpha(if (RepressManager.isRepressed) 0.38f else 1f),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_otherside),
            contentDescription = "Cross to OtherSide",
            tint = if (active) MaterialTheme.colorScheme.primary else LocalContentColor.current,
        )
    }
}
