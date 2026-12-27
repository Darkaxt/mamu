/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.sources

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import app.morphe.manager.R
import app.morphe.manager.domain.bundles.*
import app.morphe.manager.notification.UserMessages
import app.morphe.manager.ui.model.CategoryGroup
import app.morphe.manager.ui.model.SourceFilterMode
import app.morphe.manager.ui.screen.home.*
import app.morphe.manager.ui.screen.shared.*
import app.morphe.manager.ui.viewmodel.SourceListState
import app.morphe.manager.util.*
import com.composables.icons.materialsymbols.rounded.*
import com.composables.icons.materialsymbols.roundedfilled.*
import org.koin.compose.koinInject
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableLazyListState
import androidx.compose.foundation.lazy.LazyItemScope

/** The header of a category as a row of the list, dragged by its handle while the categories are reordered. */
@Composable
internal fun LazyItemScope.SourceCategoryRow(
    reorderableState: ReorderableLazyListState,
    row: SourceRow.Header,
    list: SourceListState,
    state: SourcesPageState,
    onToggle: (() -> Unit)?
) {
    val messages: UserMessages = koinInject()
    val haptic = LocalHapticFeedback.current
    val category = row.group.category
    val actionsUnavailable = stringResource(R.string.home_category_actions_unavailable)

    ReorderableItem(
        reorderableState,
        key = row.key,
        animateItemModifier = Modifier.animatedListItem(this)
    ) {
        SourceCategoryHeader(
            group = row.group,
            hasIssues = row.group.items.any { list.matches(it, SourceFilterMode.ISSUES) },
            onToggle = onToggle,
            onLongPress = {
                if (category != null) state.openCategory(category)
                else messages.show(actionsUnavailable)
            },
            isSelecting = state.isSelecting,
            dragHandle = if (state.isReordering) {
                {
                    DragHandle(
                        modifier = Modifier.draggableHandle(
                            onDragStarted = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                        )
                    )
                }
            } else null
        )
    }
}

/**
 * The header of a category, or of the uncategorized sources.
 *
 * @param hasIssues Whether a source in it needs attention, which a collapsed category still tells.
 * @param onToggle Folds or unfolds it, or null while every category is kept open.
 * @param dragHandle Set while the categories are being reordered, which nothing else is offered in.
 */
@Composable
private fun SourceCategoryHeader(
    group: CategoryGroup<PatchBundleSource>,
    hasIssues: Boolean,
    onToggle: (() -> Unit)?,
    onLongPress: () -> Unit,
    isSelecting: Boolean,
    dragHandle: (@Composable () -> Unit)?
) {
    CategoryHeader(
        title = group.category?.name ?: stringResource(R.string.home_category_uncategorized),
        count = pluralStringResource(R.plurals.source_count, group.items.size, group.items.size.toString()),
        collapsed = group.collapsed,
        onToggle = onToggle.takeIf { dragHandle == null },
        onLongPress = onLongPress.takeIf { dragHandle == null && !isSelecting },
        folderTint = if (hasIssues) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        dragHandle = dragHandle
    )
}
