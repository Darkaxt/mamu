/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.home

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.ui.model.HomeAppItem
import app.morphe.manager.ui.model.LeftOutApp
import app.morphe.manager.ui.screen.shared.AppDialogTextField
import app.morphe.manager.ui.screen.shared.Defaults
import app.morphe.manager.ui.screen.shared.GlassCategoryRow
import app.morphe.manager.ui.screen.shared.LocalDialogTextColor
import app.morphe.manager.ui.theme.gradientColors

/**
 * Wraps [AppDialogTextField] with [LocalDialogTextColor] set to onSurface
 * so it renders correctly outside a dialog context.
 */
@Composable
internal fun HomeSearchTextField(
    modifier: Modifier = Modifier,
    value: String,
    onValueChange: (String) -> Unit,
    label: String = stringResource(R.string.home_search_apps),
    requestFocus: Boolean = false
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            focusRequester.requestFocus()
            keyboardController?.show()
        }
    }

    AppDialogTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        leadingIcon = {
            // The label already announces the field, so the icon stays decorative
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null
            )
        },
        showClearButton = true,
        modifier = modifier.focusRequester(focusRequester)
    )
}

/**
 * Category-style row that opens the hidden-apps dialog.
 */
@Composable
private fun ShowHiddenAppsButton(
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val mutedContentColor = MaterialTheme.colorScheme.onSurfaceVariant
    GlassCategoryRow(
        title = stringResource(R.string.hidden),
        count = pluralStringResource(R.plurals.home_category_app_count, count, count.toString()),
        onClick = onClick,
        leading = {
            Icon(
                imageVector = Icons.Outlined.Visibility,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = mutedContentColor
            )
        },
        trailing = {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = mutedContentColor
            )
        },
        modifier = modifier
    )
}

/** How far a search result that is not on the home screen is faded, to tell it from one that is. */
private const val OFF_HOME_CARD_ALPHA = 0.6f

/** Heads a run of search results that are not on the home screen as it is. */
@Composable
private fun SearchSectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 8.dp, bottom = 4.dp)
    )
}

/**
 * A search result for an app the sources left out: its name over the sources that have patches
 * for it, and a button bringing it to the home screen, which a tap on the card does as well.
 *
 * Dimmed as a hidden app is, as neither is on the home screen until it is brought back.
 */
@Composable
private fun LeftOutSearchAppCard(
    app: LeftOutApp,
    onBring: () -> Unit,
    modifier: Modifier = Modifier
) {
    val label = stringResource(R.string.add)
    AppCardLayout(
        gradientColors = app.gradientColors,
        onClick = onBring,
        modifier = modifier.graphicsLayer { alpha = OFF_HOME_CARD_ALPHA }
    ) {
        AppCardContent(
            packageName = app.packageName,
            packageInfo = null,
            displayName = app.displayName,
            subtitle = app.sourceTitles.joinToString(", "),
            gradientColors = app.gradientColors,
            actions = {
                FilledTonalIconButton(onClick = onBring) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = "$label ${app.displayName}"
                    )
                }
            }
        )
    }
}

/**
 * What ends the list: the hidden apps a search finds and the ones the sources left out, the way on
 * when it finds nothing, and the row opening the hidden apps.
 */
internal fun LazyListScope.hiddenSearchAndShowHiddenItems(
    hiddenAppItems: List<HomeAppItem>,
    filteredHiddenItems: List<HomeAppItem>,
    filteredLeftOutApps: List<LeftOutApp>,
    searchQuery: String,
    isSearchEmpty: Boolean,
    appActions: HomeAppActions,
    onShowHiddenApps: () -> Unit,
    keyPrefix: String = ""
) {
    if (filteredHiddenItems.isNotEmpty()) {
        item(key = "${keyPrefix}search_hidden_header") {
            SearchSectionHeader(stringResource(R.string.hidden), Modifier.animateItem())
        }
        itemsIndexed(
            items = filteredHiddenItems,
            key = { _, item -> "${keyPrefix}hidden_${item.id}" }
        ) { _, item ->
            HiddenSearchAppCard(
                item = item,
                onUnhide = { appActions.onUnhideApp(item.id) },
                onAppClick = { appActions.onAppClick(item) },
                onShowPatches = { appActions.onShowPatches(item) },
                modifier = Modifier.animateItem()
            )
        }
    }

    if (filteredLeftOutApps.isNotEmpty()) {
        item(key = "${keyPrefix}search_left_out_header") {
            SearchSectionHeader(stringResource(R.string.home_search_left_out), Modifier.animateItem())
        }
        itemsIndexed(
            items = filteredLeftOutApps,
            key = { _, app -> "${keyPrefix}left_out_${app.packageName}" }
        ) { _, app ->
            LeftOutSearchAppCard(
                app = app,
                onBring = { appActions.onBringLeftOutApp(app) },
                modifier = Modifier.animateItem()
            )
        }
    }

    if (isSearchEmpty) {
        item(key = "${keyPrefix}search_empty") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 32.dp)
                    .animateItem(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.SearchOff,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                )
                Text(
                    text = stringResource(R.string.search_no_results),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
                Text(
                    text = stringResource(R.string.home_no_apps_search_subtitle, searchQuery),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                    textAlign = TextAlign.Center
                )
            }
        }
    }

    if (hiddenAppItems.isNotEmpty() && searchQuery.isBlank()) {
        item(key = "${keyPrefix}show_hidden") {
            ShowHiddenAppsButton(
                count = hiddenAppItems.size,
                onClick = onShowHiddenApps,
                modifier = Modifier.animateItem(
                    fadeInSpec = tween(Defaults.ANIMATION_DURATION),
                    fadeOutSpec = tween(Defaults.ANIMATION_DURATION),
                    placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                )
            )
        }
    }
}
