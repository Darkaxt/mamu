/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.shared

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.domain.bundles.PatchBundleSource

/**
 * The row of [SourceTab]s a dialog moves between its sources by. The open tab is marked by a fill
 * of its own rather than a line under it, and the row fades out at an end it runs past, so there
 * is plainly more to scroll to. A navigation aid only: the order is the caller's, so Mamu's
 * newest-first source order carries over, and opening a tab changes no selection.
 *
 * @param hiddenSourceCount Sources the dialog is keeping out, offered back by a button that closes
 *   the row outside its scroll, so it stays in reach however many tabs there are.
 */
@Composable
fun SourceTabRow(
    selectedTabIndex: Int,
    modifier: Modifier = Modifier,
    hiddenSourceCount: Int = 0,
    onShowHiddenSources: () -> Unit = {},
    tabs: @Composable () -> Unit
) {
    val scroll = rememberScrollState()
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        SecondaryScrollableTabRow(
            selectedTabIndex = selectedTabIndex,
            modifier = Modifier
                .weight(1f)
                .horizontalScrollFade(scroll),
            scrollState = scroll,
            edgePadding = 0.dp,
            indicator = {},
            divider = {},
            containerColor = Color.Transparent,
            tabs = tabs
        )
        if (hiddenSourceCount > 0) HiddenSourcesButton(hiddenSourceCount, onShowHiddenSources)
    }
}

/**
 * One source's tab: the icon the source wears everywhere else, beside its name over [detail], what
 * the dialog tells its sources apart by. Stacked rather than in a line, so the row fits more
 * sources before it scrolls. Each sits on a pill, the open one filled with the accent.
 *
 * @param source The source, or null for a tab that stands for every source at once.
 * @param universalOnly Whether the source has nothing for the app beyond its universal patches,
 *   marked next to the detail so such tabs need not be opened to tell.
 * @param accentColor Color of the app the dialog is about, which the open tab fills with as the
 *   header's actions do. The dialog's own by default, or null for the theme's palette.
 */
@Composable
fun SourceTab(
    source: PatchBundleSource?,
    name: String,
    detail: String?,
    selected: Boolean,
    onClick: () -> Unit,
    universalOnly: Boolean = false,
    accentColor: Color? = LocalAccent.current
) {
    val accent = usableAppAccent(accentColor)
    val selectedFill = accent?.copy(alpha = AccentAlpha.LEAD) ?: MaterialTheme.colorScheme.primaryContainer
    val fill by animateColorAsState(
        // A faint pill of its own while closed, so every tab reads as the button it is
        targetValue = if (selected) selectedFill else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
        animationSpec = tween(Defaults.ANIMATION_DURATION),
        label = "source_tab_fill"
    )
    val borderColor by animateColorAsState(
        // Neutral while closed, as the faint fill alone blends into a black background
        targetValue = appAccentBorder(accent.takeIf { selected }),
        animationSpec = tween(Defaults.ANIMATION_DURATION),
        label = "source_tab_border"
    )

    val contentColor by animateColorAsState(
        targetValue = when {
            !selected -> MaterialTheme.colorScheme.onSurfaceVariant
            accent != null -> appAccentContent(selectedFill)
            else -> MaterialTheme.colorScheme.onPrimaryContainer
        },
        animationSpec = tween(Defaults.ANIMATION_DURATION),
        label = "source_tab_content"
    )

    // The row lays tabs edge to edge, so the gap between the pills comes from each one's end,
    // which leaves the first flush with the list below
    Row(
        modifier = Modifier
            .padding(end = Defaults.SpaceSmall)
            .background(fill, Defaults.PillShape)
            .cardBorder(CardBorder.of(borderColor), Defaults.PillShape)
            .shapedSelectable(Defaults.PillShape, selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = Defaults.SpaceMedium, vertical = Defaults.SpaceSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Defaults.SpaceSmall)
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) {
            if (source != null) {
                BundleIcon(bundle = source, modifier = Modifier.size(24.dp), enabled = source.enabled)
            }
            Column {
                Text(
                    text = name,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (detail != null) Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Defaults.SpaceExtraSmall)
                ) {
                    val detailColor = LocalContentColor.current.copy(alpha = 0.7f)
                    Text(text = detail, style = MaterialTheme.typography.labelSmall, color = detailColor)
                    if (universalOnly) {
                        Icon(
                            imageVector = Icons.Outlined.Public,
                            contentDescription = stringResource(R.string.expert_mode_universal_patches),
                            modifier = Modifier.size(12.dp),
                            tint = detailColor
                        )
                    }
                }
            }
        }
    }
}

/**
 * Closes the tab row with how many sources the app is kept from, which a tap offers back. Bare of
 * a fill, so it reads as an action on the row rather than as one more source in it.
 */
@Composable
private fun HiddenSourcesButton(count: Int, onClick: () -> Unit) {
    val description = pluralStringResource(R.plurals.expert_mode_hidden_sources_notice, count, count.toString())
    IconTooltip(text = description, modifier = Modifier.padding(start = Defaults.SpaceSmall)) {
        Column(
            modifier = Modifier
                .shapedClickable(Defaults.PillShape, role = Role.Button, onClick = onClick)
                // Read as the one sentence rather than as a bare number
                .clearAndSetSemantics { contentDescription = description }
                .padding(Defaults.SpaceSmall),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                Icon(imageVector = Icons.Outlined.VisibilityOff, contentDescription = null, modifier = Modifier.size(20.dp))
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = LocalContentColor.current.copy(alpha = 0.7f),
                    maxLines = 1
                )
            }
        }
    }
}
