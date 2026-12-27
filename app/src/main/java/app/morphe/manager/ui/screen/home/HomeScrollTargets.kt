/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.home

import app.morphe.manager.ui.model.HomeAppItem
import app.morphe.manager.ui.screen.shared.ScrollTarget
import app.morphe.manager.ui.screen.shared.buildIndexedScrollTargets
import app.morphe.manager.ui.screen.shared.buildScrollTargets

internal fun buildFlatHomeScrollTargets(items: List<HomeAppItem>, columns: Int = 1, sectioned: Boolean = false): List<ScrollTarget> =
    buildScrollTargets { emit ->
        homeTileRows(items, columns, sectioned).forEachIndexed { index, row ->
            row.items.forEach { emit(index, it.scrollLabelSource()) }
        }
    }

/** Counts the category header rows so the targets line up with the rendered list. */
internal fun buildGroupedHomeScrollTargets(groups: List<HomeCategoryGroup>, columns: Int = 1): List<ScrollTarget> =
    buildScrollTargets { emit ->
        var listIndex = 0
        groups.forEach { group ->
            listIndex += 1 // Header row
            if (group.collapsed) return@forEach
            homeTileRows(group.items, columns, false).forEach { row ->
                row.items.forEach { emit(listIndex, it.scrollLabelSource()) }
                listIndex += 1
            }
        }
    }

/** Rows after a header that share a screen with it, a low one included. */
private const val ROWS_NEAR_HEADER = 3

/**
 * The list row that brings the first of the apps [ids] in the group [groupKey] into view, together
 * with the group's header when that is near, or null when the group is not listed.
 */
internal fun List<HomeCategoryGroup>.rowOf(groupKey: String, ids: Set<String>, columns: Int = 1): Int? {
    var header = 0
    forEach { group ->
        val rows = if (group.collapsed) emptyList() else homeTileRows(group.items, columns, false)
        if (group.selectionKey() == groupKey) {
            val row = rows.indexOfFirst { row -> row.items.any { it.id in ids } }
            return if (row < ROWS_NEAR_HEADER) header else header + 1 + row
        }
        header += 1 + rows.size
    }
    return null
}

private fun HomeAppItem.scrollLabelSource(): String = displayName.ifBlank { packageName }
