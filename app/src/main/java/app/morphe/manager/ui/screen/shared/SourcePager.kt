/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.shared

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * The sources a dialog has a page for, turned to by a [SourceTabRow] or a swipe across the
 * [SourcePager]. Each source keeps its own scroll, whichever page a search leaves it on.
 */
@Stable
class SourcePagerState internal constructor(
    internal val pager: PagerState,
    private val listStates: MutableMap<String, LazyListState>,
    private val scope: CoroutineScope,
    keys: State<List<String>>
) {
    internal val keys by keys

    /**
     * The page in view, or -1 without any. The pager settles its own page as the count changes, so
     * a frame can arrive holding an index past the last one.
     */
    val openIndex: Int get() = pager.currentPage.coerceAtMost(keys.lastIndex)

    internal fun listStateOf(key: String) = listStates.getOrPut(key) { LazyListState() }

    fun open(index: Int) {
        scope.launch { pager.animateScrollToPage(index) }
    }
}

/**
 * Pages for the sources [keys], which a search may narrow. The open page is held to its source
 * rather than to its index, and gives way to the first page when a search drops that source.
 */
@Composable
fun rememberSourcePagerState(keys: List<String>): SourcePagerState {
    val currentKeys = rememberUpdatedState(keys)
    val pager = rememberPagerState { currentKeys.value.size }
    val scope = rememberCoroutineScope()
    val listStates = rememberSaveable(saver = ListStatesSaver) { mutableMapOf() }

    // One collector outlives every change: an effect keyed on the search would be torn down by the
    // next keystroke, leaving the pager halfway between two sources
    LaunchedEffect(pager) {
        // Only the settled page counts, so pages a swipe passes over are not a choice
        var openKey: String? = null
        launch {
            snapshotFlow { pager.settledPage }.collect { page ->
                currentKeys.value.getOrNull(page)?.let { openKey = it }
            }
        }
        snapshotFlow { currentKeys.value }.collect { shown ->
            val target = shown.indexOf(openKey ?: return@collect)
            if (target == pager.currentPage) return@collect
            if (target >= 0) {
                // The same source at a new index, so it must not appear to move
                pager.scrollToPage(target)
            } else if (shown.isNotEmpty()) {
                // The open source lost every row: follow to one that kept some
                pager.animateScrollToPage(0)
            }
        }
    }

    return remember(pager, listStates, scope) { SourcePagerState(pager, listStates, scope, currentKeys) }
}

private val ListStatesSaver = listSaver<MutableMap<String, LazyListState>, Any>(
    save = { states ->
        states.flatMap { [key, state] ->
            listOf(key, state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
        }
    },
    restore = { saved ->
        saved.chunked(3).associateTo(mutableMapOf()) { [key, index, offset] ->
            key as String to LazyListState(index as Int, offset as Int)
        }
    }
)

/**
 * The pages of [state], each a lazy list scrolled by the state it is handed, such as a
 * [DialogLazyList] without its indicators. The pager clips a page to its own bounds, so one set of
 * indicators is drawn over all of them, out at the dialog's edge.
 */
@Composable
fun SourcePager(
    state: SourcePagerState,
    modifier: Modifier = Modifier,
    page: @Composable (index: Int, listState: LazyListState, modifier: Modifier) -> Unit
) {
    // A remote stays on its source's page, the tabs being the way to the others
    val pageFocus = rememberPagerPageFocus()
    Box(modifier = modifier) {
        HorizontalPager(state = state.pager, modifier = Modifier.fillMaxSize()) { index ->
            val key = state.keys.getOrNull(index) ?: return@HorizontalPager
            page(index, state.listStateOf(key), pageFocus.fillMaxSize())
        }
        state.keys.getOrNull(state.openIndex)?.let { DialogScrollIndicators(listState = state.listStateOf(it)) }
    }
}
