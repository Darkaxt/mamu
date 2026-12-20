/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.home

import android.annotation.SuppressLint
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.domain.manager.HomeAppCategoryState
import app.morphe.manager.domain.manager.HomeAppCategoryViewMode
import app.morphe.manager.domain.manager.HomeAppSortMode
import app.morphe.manager.ui.model.HomeAppItem
import app.morphe.manager.ui.model.LeftOutApp
import app.morphe.manager.ui.screen.shared.*
import app.morphe.manager.ui.viewmodel.HomeAppSourceGroup
import app.morphe.manager.ui.viewmodel.HomeLibraryProjection
import app.morphe.manager.ui.viewmodel.HomeLibrarySelection
import app.morphe.manager.network.PlayStoreListing
import app.morphe.manager.util.KnownApps
import app.morphe.manager.util.isRtl
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.flow.first

/** Cards get more room where the layout splits into two columns and each holds only it's half. */
private val LandscapeMaxCardWidth = 700.dp

internal fun HomeCategoryGroup.selectionKey(): String =
    sourceUid?.let { "source_$it" } ?: id?.let { "category_$it" } ?: "uncategorized"

/** Visible and hidden app lists with their loading state. */
@Immutable
data class HomeAppListUi(
    val visible: List<HomeAppItem>,
    val hidden: List<HomeAppItem>,
    val installedAppsLoading: Boolean,
    val showGestureHint: Boolean,
    val sortMode: HomeAppSortMode,
    val filterMode: HomeAppFilterMode,
    val categoryState: HomeAppCategoryState,
    val categoryViewMode: HomeAppCategoryViewMode,
    val showCategoryViewSwitcher: Boolean,
    val sourceGroups: List<HomeAppSourceGroup>,
    val library: HomeLibraryProjection? = null,
    val librarySelection: HomeLibrarySelection = HomeLibrarySelection(),
    val storeListings: Map<String, PlayStoreListing> = emptyMap(),
    val playVersions: Map<String, app.morphe.manager.ui.viewmodel.HomePlayVersion> = emptyMap(),
    // Last, so positional callers keep their meaning
    /** What still loads behind cards already on screen, as a string resource, or null. */
    val backgroundLoading: Int? = null,
    /** Apps of the enabled sources that none of them brings here, which only a search shows. */
    val leftOut: List<LeftOutApp> = emptyList(),
)

/** Callbacks fired from an app card. */
@Stable
class HomeAppActions(
    val onAppClick: (HomeAppItem) -> Unit,
    val onHideApp: (String) -> Unit,
    val onHideMultiple: (Set<String>) -> Unit,
    val onUninstallMultiple: (List<HomeAppItem>) -> Unit,
    val onReinstallMultiple: (List<HomeAppItem>) -> Unit,
    val onPatchMultiple: (List<HomeAppItem>) -> Unit,
    val onUnhideApp: (String) -> Unit,
    val onShowPatches: (HomeAppItem) -> Unit,
    val onGestureHintShown: () -> Unit,
    val onSaveOrder: (List<String>) -> Unit,
    val onSaveSourceOrder: (Int, List<String>) -> Unit,
    val onResetOrder: () -> Unit,
    val onResetSourceOrder: (Int) -> Unit,
    val onSaveSourceGroupOrder: (List<Int>) -> Unit,
    val onSortModeChange: (HomeAppSortMode) -> Unit,
    val onFilterModeChange: (HomeAppFilterMode) -> Unit,
    val onCategoryViewModeChange: (HomeAppCategoryViewMode) -> Unit,
    val onCreateCategory: (String) -> String,
    val onRenameCategory: (String, String) -> Unit,
    val onDeleteCategory: (String) -> Unit,
    val onSaveCategoryOrder: (List<String>) -> Unit,
    val onToggleCategoryCollapsed: (String?) -> Unit,
    val onToggleSourceGroupCollapsed: (Int) -> Unit,
    val onAssignAppsToCategory: (Set<String>, String?) -> Unit,
    /** Brings an app the sources left out to the home screen, from a search that found it. */
    val onBringLeftOutApp: (LeftOutApp) -> Unit = {}
)

/** Callbacks for surrounding chrome elements. */
@Stable
class HomeChromeActions(
    val onOtherAppsClick: () -> Unit,
    val onBundlesClick: () -> Unit,
    val onSettingsClick: () -> Unit,
    val onRefreshGreeting: (() -> Unit)?,
    val onLibrarySelectionChange: (HomeLibrarySelection) -> Unit = {}
)

/** Flags that control which chrome elements are shown. */
@Immutable
data class HomeChromeFlags(
    val showSearchButton: Boolean,
    val showSortButton: Boolean,
    val showOtherAppsButton: Boolean,
    val isExpertModeEnabled: Boolean
)

/** Search bar visibility, query and mutation callbacks. */
@Stable
class HomeSearchState(
    val visible: Boolean,
    val query: String,
    val onQueryChange: (String) -> Unit,
    val onToggle: () -> Unit,
    val onClose: () -> Unit
)

/**
 * Home screen layout with dynamic app buttons:
 * 1. Notifications section
 * 2. Greeting message section
 * 3. Dynamic app buttons
 * 4. Other apps button
 * 5. Bottom action bar
 */
@Composable
fun SectionsLayout(
    notifications: HomeNotificationsUi,
    apps: HomeAppListUi,
    appActions: HomeAppActions,
    chromeActions: HomeChromeActions,
    chromeFlags: HomeChromeFlags,
    greetingMessage: String?,
    onboardingState: OnboardingState? = null
) {
    val windowSize = rememberWindowSize()
    var showListOptions by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showGrouping by remember { mutableStateOf(false) }
    var optionsTab by remember { mutableIntStateOf(0) }
    val filterMode = apps.filterMode
    val selection = apps.librarySelection
    val searchState = HomeSearchState(false, selection.query,
        { chromeActions.onLibrarySelectionChange(selection.copy(query = it)) }, {},
        { chromeActions.onLibrarySelectionChange(selection.copy(query = "")) })
    BackHandler(enabled = selection.query.isNotEmpty()) { searchState.onClose() }
    val sectionState = rememberHomeAppsSectionState(
        apps.visible.map { it.id }, apps.sourceGroups.map { it.uid },
        apps.categoryState.categories.map { it.id }, apps.visible.isNotEmpty() || apps.hidden.isNotEmpty())
    val footerBar = remember { HomeFooterBarHost() }
    if (showListOptions) HomeAppListOptionsDialog(apps.sortMode, filterMode,
        appActions.onSortModeChange, appActions.onFilterModeChange, { showListOptions = false }, initialTab = optionsTab)
    if (showQueue) OriginalDownloadQueueDialog(apps.visible + apps.hidden) { showQueue = false }
    if (showGrouping) AppDialog(onDismissRequest = { showGrouping = false },
        title = stringResource(R.string.library_grouping), footer = {
            AppDialogOutlinedButton(stringResource(R.string.close), { showGrouping = false }, Modifier.fillMaxWidth())
        }) {
        AppGroupingToolbar(apps.categoryViewMode, appActions.onCategoryViewModeChange)
    }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val availableWidth = minOf(maxWidth, 1600.dp)
        val tileColumns = homeTileColumns((availableWidth - windowSize.contentPadding * 2).value, LocalDensity.current.fontScale)
        HomeLibraryNotificationHost(notifications, wide = tileColumns > 1,
            bottomInset = with(LocalDensity.current) { footerBar.listOverlapPx.toDp() } +
                WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
            modifier = Modifier.fillMaxSize()) {
        Column(Modifier.widthIn(max = 1600.dp).fillMaxSize().navigationBarsPadding()) {
            HomeLibraryHeader(apps.library, chromeActions.onLibrarySelectionChange,
                chromeActions.onOtherAppsClick,
                onSort = { optionsTab = 0; showListOptions = true },
                onFilter = { optionsTab = 1; showListOptions = true },
                onSettings = chromeActions.onSettingsClick, onSources = chromeActions.onBundlesClick,
                onQueue = { showQueue = true }, onGrouping = { showGrouping = true },
                onboardingState = onboardingState, showSearch = chromeFlags.showSearchButton,
                showSort = chromeFlags.showSortButton, subtitle = greetingMessage, inputSelection = selection,
                onBatch = notifications.batchQueue.takeIf {
                    it.preparedCount > 0 || it.run?.isActive == true || it.run?.hasOutcome == true
                }?.onShow)
            HomeBackgroundLoadingBar(apps.backgroundLoading, Modifier.padding(horizontal = windowSize.contentPadding))
            CompositionLocalProvider(LocalStoreListings provides apps.storeListings,
                LocalHomePlayVersions provides apps.playVersions) {
                Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned {
                    footerBar.contentBottom = it.boundsInWindow().bottom
                }) {
                    MainAppsSection(apps, appActions, sectionState, searchState, filterMode,
                        onClearFilter = { appActions.onFilterModeChange(HomeAppFilterMode.ALL) },
                        onFilterClick = { showListOptions = true }, onBundlesClick = chromeActions.onBundlesClick,
                        footerBar = footerBar, itemSpacing = 10.dp, horizontalPadding = windowSize.contentPadding,
                        maxCardWidth = if (tileColumns > 1) availableWidth else if (isLandscape()) LandscapeMaxCardWidth else Defaults.ContentMaxWidth,
                        tileColumns = tileColumns,
                        onboardingState = onboardingState, fillHeight = true, modifier = Modifier.fillMaxSize())
                }
            }
        }
        HomeFooterBarDock(footerBar, Modifier.align(Alignment.BottomCenter)
            .widthIn(max = if (isLandscape()) LandscapeMaxCardWidth else Defaults.ContentMaxWidth).fillMaxWidth())
        }
    }
}

/**
 * Section 2: Greeting message.
 */
@Composable
fun GreetingSection(
    message: String?,
    modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null
) {
    if (message.isNullOrEmpty()) return
    val refreshLabel = stringResource(R.string.refresh)
    Box(
        modifier = modifier.then(
            if (onRefresh != null) Modifier.semantics {
                customActions = listOf(
                    CustomAccessibilityAction(refreshLabel) { onRefresh(); true }
                )
            } else Modifier
        ),
        contentAlignment = Alignment.Center
    ) {
        AnimatedContent(
            targetState = message,
            transitionSpec = Animations.slideUpContentTransitionSpec,
            label = "greeting_transition"
        ) { targetMessage ->
            Text(
                text = targetMessage,
                // Sized as a dialog title, so the home screen heads itself the way its dialogs do
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Section 3: Dynamic scrollable app buttons list.
 */
@SuppressLint("FrequentlyChangingValue")
@Composable
internal fun MainAppsSection(
    apps: HomeAppListUi,
    appActions: HomeAppActions,
    state: HomeAppsSectionState,
    searchState: HomeSearchState,
    filterMode: HomeAppFilterMode,
    onClearFilter: () -> Unit,
    onFilterClick: () -> Unit,
    onBundlesClick: () -> Unit,
    footerBar: HomeFooterBarHost,
    modifier: Modifier = Modifier,
    itemSpacing: Dp = 16.dp,
    horizontalPadding: Dp = 0.dp,
    maxCardWidth: Dp = 500.dp,
    tileColumns: Int = 1,
    onboardingState: OnboardingState? = null,
    showFadeOverlay: Boolean = true,
    // When false, the section wraps its content vertically so the parent can center it as a
    // single block together with the greeting; when true, it takes the full available height
    // so the footer keeps a stable position while groups expand or collapse.
    fillHeight: Boolean = true
) {
    // Aliases for values used many times in the body
    val homeAppItems = apps.visible
    val hiddenAppItems = apps.hidden
    val searchQuery = searchState.query
    val isFilterActive = filterMode.isActive
    val isFilteringList = searchQuery.isNotBlank() || isFilterActive ||
        apps.library?.selection?.let { it.type != app.morphe.manager.ui.viewmodel.StoreAppType.ALL || it.category != null } == true
    val appGrouping = apps.categoryViewMode
    val isGroupedAppView = appGrouping != HomeAppCategoryViewMode.ALL_APPS
    val isCustomCategoryView = appGrouping == HomeAppCategoryViewMode.CUSTOM

    val selectedPackages = state.selectedPackages
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val isSourceCategoryView = appGrouping == HomeAppCategoryViewMode.SOURCES

    // The footer slot stays reserved until the bar has finished sliding out. The bar is anchored
    // to the bottom of a column that wraps its content, so releasing the space the moment the
    // mode flips shortens that column and throws the still-sliding bar up over the last card
    val footerBarVisible = state.isFooterBarVisible
    var isFooterSlotReserved by remember { mutableStateOf(footerBarVisible) }
    LaunchedEffect(footerBarVisible) {
        if (footerBarVisible) {
            isFooterSlotReserved = true
        } else {
            delay(Animations.SLIDE_DOWN_EXIT_DURATION.milliseconds)
            isFooterSlotReserved = false
        }
    }
    // Only the part of the bar that reaches into the list's own area needs clearing, and it
    // follows the height the bar was last measured at, which its actions and font scale move
    val footerBarOverlap = with(LocalDensity.current) { footerBar.listOverlapPx.toDp() }

    // Retire stale header action state when switching grouping modes.
    LaunchedEffect(appGrouping) { state.closeCategoryBar() }
    LaunchedEffect(apps.categoryState.categories) {
        val currentIds = apps.categoryState.categories.mapTo(mutableSetOf()) { it.id }
        if (state.activeCategoryId != null && state.activeCategoryId !in currentIds) {
            state.activeCategoryId = null
        }
    }
    // Sync selection and local order with current item list
    LaunchedEffect(homeAppItems) {
        val currentPackages = homeAppItems.mapTo(mutableSetOf()) { it.id }
        selectedPackages.retain { it in currentPackages }
        if (selectedPackages.isEmpty) {
            state.isMultiSelectMode = false
            state.selectedGroupKey = null
        }

        if (!state.isReorderMode) {
            state.localOrder = homeAppItems.map { it.id }
        } else {
            val pkgSet = homeAppItems.mapTo(mutableSetOf()) { it.id }
            state.scopedSourceOrder = state.scopedSourceOrder?.filter { it in pkgSet }
            val kept = state.localOrder.filter { it in pkgSet }
            val keptSet = kept.toSet()
            val added = pkgSet.filter { it !in keptSet }
            state.localOrder = kept + added
        }
    }

    LaunchedEffect(apps.installedAppsLoading, homeAppItems.size, hiddenAppItems.size) {
        val hasItems = homeAppItems.isNotEmpty() || hiddenAppItems.isNotEmpty()
        if (hasItems) state.hasEverLoaded = true

        val shouldShowShimmer = !state.hasEverLoaded && apps.installedAppsLoading
        if (shouldShowShimmer) {
            state.isLoading = true
        } else {
            // Over once the cards are laid out in place of the placeholders, as animatedAppRow
            // tells the first rows by it
            if (state.isLoading && homeAppItems.isNotEmpty()) {
                snapshotFlow { state.listState.layoutInfo.visibleItemsInfo }
                    .first { rows -> rows.none { it.contentType == PLACEHOLDER_CONTENT_TYPE } }
            }
            state.isLoading = false
        }
    }

    // Placeholder gradients for cold-start shimmer
    val placeholderGradients = remember { KnownApps.defaultShimmerGradients }

    // Resolved outside the LazyColumn DSL scope since @Composable calls aren't allowed there
    val context = LocalContext.current
    val categoryActionsUnavailableToast = stringResource(R.string.home_category_actions_unavailable)

    HomeAppsSectionDialogs(
        state = state,
        apps = apps,
        appActions = appActions
    )

    fun HomeAppItem.matchesSearch(): Boolean =
        searchQuery.isBlank() ||
                displayName.contains(searchQuery, ignoreCase = true) ||
                packageName.contains(searchQuery, ignoreCase = true) ||
                id.contains(searchQuery, ignoreCase = true)

    // Filtered visible items based on selected status filter and search query
    val filteredItems = remember(homeAppItems, searchQuery, filterMode, apps.library) {
        apps.library?.visible ?: homeAppItems.filter { item ->
            filterMode.matches(item) && item.matchesSearch()
        }
    }

    // Hidden items surface only while searching, and still obey the status filter
    val filteredHiddenItems = remember(hiddenAppItems, searchQuery, filterMode, apps.library) {
        if (searchQuery.isBlank()) emptyList()
        else apps.library?.hidden ?: hiddenAppItems.filter { item ->
            filterMode.matches(item) && item.matchesSearch()
        }
    }

    // Apps the sources left out surface only while searching, and only with no status filter on,
    // as none of its statuses is theirs
    val filteredLeftOutApps = remember(apps.leftOut, searchQuery, filterMode) {
        if (searchQuery.isBlank() || filterMode.isActive) emptyList()
        else apps.leftOut.filter {
            it.displayName.contains(searchQuery, ignoreCase = true) ||
                    it.packageName.contains(searchQuery, ignoreCase = true)
        }
    }

    // Only the grouping on screen is built, since the query rebuilds it on every keystroke
    val uncategorizedTitle = stringResource(R.string.home_category_uncategorized)
    val categoryGroups = remember(
        isCustomCategoryView,
        filteredItems,
        apps.categoryState,
        isFilteringList,
        uncategorizedTitle
    ) {
        if (!isCustomCategoryView) return@remember emptyList()
        buildHomeCategoryGroups(
            items = filteredItems,
            categoryState = apps.categoryState,
            uncategorizedTitle = uncategorizedTitle,
            ignoreCollapsed = isFilteringList
        )
    }
    val sourceCategoryGroups = remember(
        isSourceCategoryView,
        filteredItems,
        apps.sourceGroups,
        apps.categoryState.uncategorizedCollapsed,
        isFilteringList,
        uncategorizedTitle
    ) {
        if (!isSourceCategoryView) return@remember emptyList()
        buildHomeSourceGroups(
            items = filteredItems,
            sourceGroups = apps.sourceGroups,
            uncategorizedTitle = uncategorizedTitle,
            uncategorizedCollapsed = apps.categoryState.uncategorizedCollapsed,
            ignoreCollapsed = isFilteringList
        )
    }
    LaunchedEffect(apps.sourceGroups, state.isCategoryReorderMode, isSourceCategoryView) {
        if (state.isCategoryReorderMode && isSourceCategoryView) return@LaunchedEffect
        val sourceUids = apps.sourceGroups.map { it.uid }
        val kept = state.localSourceGroupOrder.filter { it in sourceUids }
        val added = sourceUids.filter { it !in kept }
        state.localSourceGroupOrder = kept + added
    }
    val displayedSourceCategoryGroups = remember(
        sourceCategoryGroups,
        state.localSourceGroupOrder,
        state.isCategoryReorderMode,
        isSourceCategoryView
    ) {
        if (!state.isCategoryReorderMode || !isSourceCategoryView) {
            sourceCategoryGroups
        } else {
            val byUid = sourceCategoryGroups.mapNotNull { group ->
                group.sourceUid?.let { uid -> uid to group }
            }.toMap()
            val orderedGroups = state.localSourceGroupOrder.mapNotNull { byUid[it] }
            val orderedUids = orderedGroups.mapNotNullTo(mutableSetOf()) { it.sourceUid }
            orderedGroups + sourceCategoryGroups.filter { group ->
                val uid = group.sourceUid
                uid == null || uid !in orderedUids
            }
        }
    }
    LaunchedEffect(apps.categoryState.categories, state.isCategoryReorderMode, isSourceCategoryView) {
        if (state.isCategoryReorderMode && !isSourceCategoryView) return@LaunchedEffect
        val categoryIds = apps.categoryState.categories.map { it.id }
        val kept = state.localCategoryOrder.filter { it in categoryIds }
        val added = categoryIds.filter { it !in kept }
        state.localCategoryOrder = kept + added
    }
    val displayedCategoryGroups = remember(
        categoryGroups,
        state.localCategoryOrder,
        state.isCategoryReorderMode,
        isSourceCategoryView
    ) {
        if (!state.isCategoryReorderMode || isSourceCategoryView) {
            categoryGroups
        } else {
            val byId = categoryGroups.mapNotNull { group ->
                group.id?.let { id -> id to group }
            }.toMap()
            val orderedGroups = state.localCategoryOrder.mapNotNull { byId[it] }
            val orderedIds = orderedGroups.mapNotNullTo(mutableSetOf()) { it.id }
            orderedGroups + categoryGroups.filter { group ->
                val id = group.id
                id == null || id !in orderedIds
            }
        }
    }
    LaunchedEffect(sourceCategoryGroups) {
        val currentUids = sourceCategoryGroups.mapNotNullTo(mutableSetOf()) { it.sourceUid }
        if (state.activeSourceUid != null && state.activeSourceUid !in currentUids) {
            state.activeSourceUid = null
        }
    }
    // Cheap key - the block only reads firstSelectedPackage, so passing the full keys
    // list would allocate on every recomp
    val firstSelectedPackage = selectedPackages.keys.firstOrNull()
    val hasSelection = firstSelectedPackage != null
    // Unfiltered groups, read only to find the group a selection belongs to
    val groupedReorderGroups = remember(
        appGrouping,
        hasSelection,
        homeAppItems,
        apps.categoryState,
        apps.sourceGroups,
        uncategorizedTitle
    ) {
        if (!hasSelection) return@remember emptyList()
        when (appGrouping) {
            HomeAppCategoryViewMode.SOURCES -> buildHomeSourceGroups(
                items = homeAppItems,
                sourceGroups = apps.sourceGroups,
                uncategorizedTitle = uncategorizedTitle,
                uncategorizedCollapsed = false,
                ignoreCollapsed = true
            )

            HomeAppCategoryViewMode.CUSTOM -> buildHomeCategoryGroups(
                items = homeAppItems,
                categoryState = apps.categoryState.copy(uncategorizedCollapsed = false),
                uncategorizedTitle = uncategorizedTitle,
                ignoreCollapsed = true
            )

            HomeAppCategoryViewMode.ALL_APPS -> emptyList()
        }
    }
    val groupedSelectionGroup = remember(
        appGrouping,
        firstSelectedPackage,
        state.selectedGroupKey,
        groupedReorderGroups
    ) {
        if (appGrouping == HomeAppCategoryViewMode.ALL_APPS || firstSelectedPackage == null) {
            return@remember null
        }
        val hasSelected: (HomeCategoryGroup) -> Boolean = { group ->
            group.items.any { it.id == firstSelectedPackage }
        }
        val keyMatch = state.selectedGroupKey?.let { key ->
            groupedReorderGroups.firstOrNull { it.selectionKey() == key && hasSelected(it) }
        }
        keyMatch ?: groupedReorderGroups.firstOrNull(hasSelected)
    }
    val groupedSelectionPackages = remember(groupedSelectionGroup) {
        groupedSelectionGroup
            ?.items
            ?.mapTo(linkedSetOf()) { it.id }
    }

    val listState = rememberLazyListState()

    fun movePackagesInOrder(
        order: List<String>,
        fromIndex: Int,
        toIndex: Int
    ): List<String> {
        if (fromIndex !in order.indices || toIndex !in order.indices || fromIndex == toIndex) {
            return order
        }
        return order.toMutableList().apply {
            val moved = removeAt(fromIndex)
            add(toIndex.coerceIn(0, size), moved)
        }
    }

    fun moveAppOrder(fromIndex: Int, toIndex: Int): List<String> {
        val scopePackages = state.reorderScopePackages ?: return movePackagesInOrder(
            order = state.localOrder,
            fromIndex = fromIndex,
            toIndex = toIndex
        )

        val scopedOrder = state.localOrder.filter { it in scopePackages }
        val movedScopedOrder = movePackagesInOrder(
            order = scopedOrder,
            fromIndex = fromIndex,
            toIndex = toIndex
        )
        if (movedScopedOrder == scopedOrder) return state.localOrder

        val movedIterator = movedScopedOrder.iterator()
        return state.localOrder.map { packageName ->
            if (packageName in scopePackages) {
                movedIterator.next()
            } else {
                packageName
            }
        }
    }

    fun moveReorderOrder(fromIndex: Int, toIndex: Int) {
        val sourceOrder = state.scopedSourceOrder
        if (sourceOrder != null) {
            state.scopedSourceOrder = movePackagesInOrder(sourceOrder, fromIndex, toIndex)
        } else {
            state.localOrder = moveAppOrder(fromIndex, toIndex)
        }
    }

    // The list runs on under the footer bar, so a drag scrolls it once it nears the bar
    val reorderableState = rememberPageReorderState(listState, 0.dp, footerBarOverlap) { from, to ->
        moveReorderOrder(from.index, to.index)
    }
    fun headerGroupAtListIndex(index: Int): HomeCategoryGroup? {
        val groups = when (appGrouping) {
            HomeAppCategoryViewMode.SOURCES -> displayedSourceCategoryGroups
            HomeAppCategoryViewMode.CUSTOM -> displayedCategoryGroups
            HomeAppCategoryViewMode.ALL_APPS -> emptyList()
        }
        var currentIndex = 0
        groups.forEach { group ->
            if (currentIndex == index) {
                return when (appGrouping) {
                    HomeAppCategoryViewMode.SOURCES -> group.takeIf { it.sourceUid != null }
                    HomeAppCategoryViewMode.CUSTOM -> group.takeIf { it.editable }
                    HomeAppCategoryViewMode.ALL_APPS -> null
                }
            }
            currentIndex += 1
            if (!group.collapsed) currentIndex += group.items.size
        }
        return null
    }
    // Two reorder states share `listState`: app cards drag only in isReorderMode,
    // category headers drag only in CUSTOM view via editable headers. They are never
    // active at the same time, so the shared list state does not double-handle drags.
    val categoryReorderableState = rememberPageReorderState(listState, 0.dp, footerBarOverlap) { from, to ->
        val fromGroup = headerGroupAtListIndex(from.index) ?: return@rememberPageReorderState
        val toGroup = headerGroupAtListIndex(to.index) ?: return@rememberPageReorderState
        if (fromGroup.selectionKey() == toGroup.selectionKey()) return@rememberPageReorderState

        when (appGrouping) {
            HomeAppCategoryViewMode.SOURCES -> {
                val fromUid = fromGroup.sourceUid ?: return@rememberPageReorderState
                val toUid = toGroup.sourceUid ?: return@rememberPageReorderState
                val orderedUids = state.localSourceGroupOrder.toMutableList()
                val fromPosition = orderedUids.indexOf(fromUid)
                val toPosition = orderedUids.indexOf(toUid)
                if (fromPosition == -1 || toPosition == -1) return@rememberPageReorderState

                val moved = orderedUids.removeAt(fromPosition)
                orderedUids.add(toPosition.coerceIn(0, orderedUids.size), moved)
                state.localSourceGroupOrder = orderedUids
            }

            HomeAppCategoryViewMode.CUSTOM -> {
                val fromId = fromGroup.id ?: return@rememberPageReorderState
                val toId = toGroup.id ?: return@rememberPageReorderState
                val orderedIds = state.localCategoryOrder.toMutableList()
                val fromPosition = orderedIds.indexOf(fromId)
                val toPosition = orderedIds.indexOf(toId)
                if (fromPosition == -1 || toPosition == -1) return@rememberPageReorderState

                val moved = orderedIds.removeAt(fromPosition)
                orderedIds.add(toPosition.coerceIn(0, orderedIds.size), moved)
                state.localCategoryOrder = orderedIds
            }

            HomeAppCategoryViewMode.ALL_APPS -> Unit
        }
    }
    // Overscroll left over by the list reaches the pull-to-refresh wrapping the screen, which would
    // otherwise fire a source update while the user is only picking or rearranging cards
    val pullToRefreshGuard = remember(state) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource
            ): Offset = if (state.isMultiSelectMode || state.isReordering) {
                available
            } else {
                Offset.Zero
            }
        }
    }

    val homeItemsByPackage = remember(homeAppItems) {
        homeAppItems.associateBy { it.id }
    }
    val orderedItems = remember(state.localOrder, homeItemsByPackage) {
        state.localOrder.mapNotNull { homeItemsByPackage[it] }
    }
    val reorderItems = remember(orderedItems, state.reorderScopePackages, state.scopedSourceOrder, homeItemsByPackage) {
        state.scopedSourceOrder?.let { sourceOrder ->
            sourceOrder.mapNotNull { homeItemsByPackage[it] }
        } ?: state.reorderScopePackages?.let { scopePackages ->
            orderedItems.filter { it.id in scopePackages }
        } ?: orderedItems
    }
    val displayedAppGroups = remember(
        appGrouping,
        displayedSourceCategoryGroups,
        displayedCategoryGroups
    ) {
        when (appGrouping) {
            HomeAppCategoryViewMode.SOURCES -> displayedSourceCategoryGroups
            HomeAppCategoryViewMode.CUSTOM -> displayedCategoryGroups
            HomeAppCategoryViewMode.ALL_APPS -> emptyList()
        }
    }
    // Reordering and the Sources grouping have no alphabetical order to jump through
    val alphabetScrollMode = (apps.sortMode == HomeAppSortMode.NAME_ASC ||
            apps.sortMode == HomeAppSortMode.NAME_DESC) &&
            appGrouping != HomeAppCategoryViewMode.SOURCES &&
            !state.isReorderMode &&
            !state.isCategoryReorderMode
    val scrollTargets = remember(
        alphabetScrollMode,
        state.isLoading,
        homeAppItems.isEmpty(),
        isGroupedAppView,
        filteredItems,
        displayedAppGroups,
        tileColumns
    ) {
        when {
            !alphabetScrollMode -> emptyList()
            state.isLoading && homeAppItems.isEmpty() -> emptyList()
            isGroupedAppView -> buildGroupedHomeScrollTargets(displayedAppGroups, tileColumns)
            else -> buildFlatHomeScrollTargets(filteredItems, tileColumns,
                apps.sortMode == HomeAppSortMode.RECOMMENDED || apps.sortMode == HomeAppSortMode.UPDATES_FIRST)
        }
    }

    // Cards that arrive after the first frame can sort above the anchor, and LazyColumn keeps
    // the keyed first visible item in place, leaving the list scrolled past its top. Pin to the
    // top until a real drag, so programmatic scrolls and rotation keep the user's position.
    var userScrolledList by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) userScrolledList = true
        }
    }
    // Requested in the pass that brings the new order. An effect ran before the list was laid
    // out again, so it still read the top, did nothing, and the list then followed its old
    // first card down into the rest of the apps
    val listOrder = remember(filteredItems, displayedAppGroups) {
        filteredItems.map { it.id } to displayedAppGroups
    }
    val listedOrder = remember { arrayOfNulls<Any>(1) }
    if (listedOrder[0] != listOrder) {
        listedOrder[0] = listOrder
        if (!userScrolledList && !state.isReorderMode) listState.requestScrollToItem(0)
    }

    // Focus by app identity after either flat/grouped tiles swap to the drag list
    LaunchedEffect(state.isReorderMode) {
        if (state.isReorderMode) {
            val targets = state.reorderFocusPackages
            if (targets.isNotEmpty()) {
                val topIndex = reorderItems.indexOfFirst { it.id in targets }
                if (topIndex >= 0) listState.scrollToItem(topIndex)
            }
            state.reorderFocusPackages = emptySet()
        }
    }

    // Polite TalkBack announcement after a screen-reader-triggered Move action.
    // Empty until the first move; cleared by the next compose if needed
    var moveAnnouncement by remember { mutableStateOf("") }
    val moveAnnouncementFormat = stringResource(R.string.accessibility_app_moved_announcement)

    // True empty state: loaded, no apps from any bundle (no sources / all disabled)
    val isNoSourcesState = !state.isLoading && homeAppItems.isEmpty() && hiddenAppItems.isEmpty()
    // All-hidden state: apps exist but all are hidden
    val isAllHiddenState = !state.isLoading && homeAppItems.isEmpty() && hiddenAppItems.isNotEmpty()
    val isEmptyState = isNoSourcesState || isAllHiddenState
    // Nothing left to show: items exist but neither the filter nor the query matches any of them
    val isListEmpty = !state.isLoading && homeAppItems.isNotEmpty() &&
            filteredItems.isEmpty() && filteredHiddenItems.isEmpty() && filteredLeftOutApps.isEmpty()
    // An active filter takes the empty state, since clearing it is the way out the user needs
    val isFilterEmpty = isListEmpty && isFilterActive
    val isSearchEmpty = isListEmpty && !isFilterActive && searchQuery.isNotBlank()
    // Counted apart from the query, so the filter row tells what the filter alone keeps out of view
    val filterHiddenCount = remember(homeAppItems, filterMode) {
        if (filterMode.isActive) homeAppItems.count { !filterMode.matches(it) } else 0
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            // A wrapped list is centered, so its height eases with the cards rather than jumping
            .then(if (fillHeight) Modifier else Modifier.animateContentSize()),
        contentAlignment = Alignment.Center
    ) {
        // Hidden polite live region used to announce the result of TalkBack Move up/down actions
        Spacer(
            modifier = Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                contentDescription = moveAnnouncement
            }
        )

        AnimatedContent(
            targetState = isEmptyState,
            transitionSpec = Animations.fadeCrossfade(300),
            label = "home_empty_state"
        ) { empty ->
            if (empty) {
                if (isAllHiddenState) {
                    EmptyState(
                        message = stringResource(R.string.home_all_apps_hidden_title),
                        icon = Icons.Outlined.VisibilityOff,
                        subtitle = stringResource(R.string.home_all_apps_hidden_subtitle),
                        action = CardAction(
                            icon = Icons.Outlined.Visibility,
                            label = pluralStringResource(R.plurals.home_app_show_hidden_count, hiddenAppItems.size, hiddenAppItems.size.toString()),
                            onClick = { state.showHiddenAppsDialog = true }
                        ),
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    EmptyState(
                        message = stringResource(R.string.home_no_apps_title),
                        icon = Icons.Outlined.Inbox,
                        subtitle = stringResource(R.string.home_no_apps_subtitle, stringResource(R.string.sources_management_title)),
                        action = CardAction(
                            icon = Icons.Outlined.Source,
                            label = stringResource(R.string.sources_management_title),
                            onClick = onBundlesClick
                        ),
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .widthIn(max = maxCardWidth)
                        .then(if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                ) {
                    Column(
                        modifier = if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth()
                    ) {
                        // Search bar
                        AnimatedVisibility(
                            visible = searchState.visible,
                            enter = Animations.expandFadeEnter,
                            exit = Animations.shrinkFadeExit
                        ) {
                            HomeSearchTextField(
                                value = searchQuery,
                                onValueChange = searchState.onQueryChange,
                                requestFocus = searchState.visible,
                                modifier = Modifier
                                    .padding(horizontal = horizontalPadding)
                                    .padding(bottom = 8.dp)
                            )
                        }

                        // Active filter, kept above the list so a trimmed list never reads as the full one
                        AnimatedVisibility(
                            visible = isFilterActive && !isFilterEmpty && !state.isLoading,
                            enter = Animations.expandFadeEnter,
                            exit = Animations.shrinkFadeExit
                        ) {
                            HomeActiveFilterRow(
                                filterMode = filterMode,
                                hiddenCount = filterHiddenCount,
                                onClick = onFilterClick,
                                onClear = onClearFilter,
                                modifier = Modifier
                                    .padding(horizontal = horizontalPadding)
                                    .padding(bottom = 8.dp)
                            )
                        }

                        // Vertical fade overlay drawn on top of LazyColumn.
                        // The overlay is pointer-transparent so swipe gestures pass through
                        Box(
                            modifier = if (fillHeight) {
                                Modifier.weight(1f).fillMaxWidth()
                            } else {
                                Modifier.fillMaxWidth()
                            }
                        ) {
                            // Clears the action bar, plus itemSpacing for a consistent card gap.
                            // Eased rather than switched, since a centered list that wraps its
                            // content moves by half of it and would jump the cards
                            val footerClearance by animateDpAsState(
                                targetValue = if (isFooterSlotReserved) {
                                    footerBarOverlap + itemSpacing
                                } else {
                                    0.dp
                                },
                                animationSpec = tween(Defaults.ANIMATION_DURATION, easing = FastOutSlowInEasing),
                                label = "footerClearance"
                            )
                            // Cached so the LazyColumn doesn't allocate a new PaddingValues on
                            // every recomposition (which can be per-frame under scroll)
                            val listContentPadding = remember(horizontalPadding, footerClearance) {
                                PaddingValues(
                                    start = horizontalPadding,
                                    end = horizontalPadding,
                                    bottom = footerClearance
                                )
                            }
                            val listArrangement = remember(itemSpacing, isGroupedAppView) {
                                Arrangement.spacedBy(itemSpacing)
                            }
                            LazyColumn(
                                state = listState,
                                modifier = (if (fillHeight) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                                    .nestedScroll(pullToRefreshGuard),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                // Center items vertically in the flat All-apps view when the list
                                // is shorter than the viewport; grouped views stay top-aligned so
                                // headers keep a stable position when groups expand/collapse
                                verticalArrangement = listArrangement,
                                contentPadding = listContentPadding
                            ) {
                                // Cold start: homeAppItems still empty - show placeholder shimmer cards
                                if (state.isLoading && homeAppItems.isEmpty()) {
                                    items(
                                        count = 3,
                                        key = { "placeholder_$it" },
                                        contentType = { PLACEHOLDER_CONTENT_TYPE }
                                    ) { index ->
                                        // Goes at once, see animatedAppRow
                                        AppLoadingCard(gradientColors = placeholderGradients[index % placeholderGradients.size])
                                    }
                                } else if (state.isReorderMode) {
                                    reorderableAppCards(
                                        state = state,
                                        items = reorderItems,
                                        reorderableState = reorderableState,
                                        haptic = haptic
                                    )
                                } else if (isGroupedAppView) {
                                    groupedAppCards(
                                        state = state,
                                        groups = displayedAppGroups,
                                        appGrouping = appGrouping,
                                        firstFilteredPackage = filteredItems.firstOrNull()?.id,
                                        showGestureHint = apps.showGestureHint,
                                        appActions = appActions,
                                        categoryReorderableState = categoryReorderableState,
                                        haptic = haptic,
                                        context = context,
                                        categoryActionsUnavailableToast = categoryActionsUnavailableToast,
                                        tileColumns = tileColumns
                                    )

                                    filterEmptyState(
                                        isFilterEmpty = isFilterEmpty,
                                        filterMode = filterMode,
                                        onClearFilter = onClearFilter,
                                        keyPrefix = "category_"
                                    )

                                    hiddenSearchAndShowHiddenItems(
                                        hiddenAppItems = hiddenAppItems,
                                        filteredHiddenItems = filteredHiddenItems,
                                        filteredLeftOutApps = filteredLeftOutApps,
                                        searchQuery = searchQuery,
                                        isSearchEmpty = isSearchEmpty,
                                        appActions = appActions,
                                        onShowHiddenApps = { state.showHiddenAppsDialog = true },
                                        keyPrefix = "category_"
                                    )
                                } else {
                                    flatAppCards(
                                        state = state,
                                        items = filteredItems,
                                        showGestureHint = apps.showGestureHint,
                                        // Direct reorder a11y actions are exposed only when the list is
                                        // unfiltered and no multi-select is active, so the indices
                                        // match state.localOrder
                                        directReorderAllowed = !isFilteringList && !state.isMultiSelectMode,
                                        appActions = appActions,
                                        haptic = haptic,
                                        onboardingState = onboardingState,
                                        moveAnnouncementFormat = moveAnnouncementFormat,
                                        onMoveAnnouncement = { moveAnnouncement = it },
                                        tileColumns = tileColumns,
                                        sectioned = apps.sortMode == HomeAppSortMode.RECOMMENDED || apps.sortMode == HomeAppSortMode.UPDATES_FIRST
                                    )

                                    filterEmptyState(
                                        isFilterEmpty = isFilterEmpty,
                                        filterMode = filterMode,
                                        onClearFilter = onClearFilter
                                    )

                                    hiddenSearchAndShowHiddenItems(
                                        hiddenAppItems = hiddenAppItems,
                                        filteredHiddenItems = filteredHiddenItems,
                                        filteredLeftOutApps = filteredLeftOutApps,
                                        searchQuery = searchQuery,
                                        isSearchEmpty = isSearchEmpty,
                                        appActions = appActions,
                                        onShowHiddenApps = { state.showHiddenAppsDialog = true }
                                    )
                                }
                            }

                            // Vertical fade overlay drawn on top of LazyColumn.
                            // The overlay is pointer-transparent so swipe gestures pass through.
                            // Derived, so a scroll recomposes only when an edge starts or stops
                            // hiding rows rather than on every frame the offset moves
                            val canScrollUp by remember(listState) {
                                derivedStateOf {
                                    listState.firstVisibleItemIndex > 0 ||
                                            listState.firstVisibleItemScrollOffset > 0
                                }
                            }
                            val canScrollDown by remember(listState) {
                                derivedStateOf { listState.canScrollForward }
                            }
                            val topAlpha by animateFloatAsState(
                                targetValue = if (canScrollUp) 1f else 0f,
                                animationSpec = tween(150),
                                label = "fade_top_alpha"
                            )
                            val bottomAlpha by animateFloatAsState(
                                targetValue = if (canScrollDown) 1f else 0f,
                                animationSpec = tween(150),
                                label = "fade_bottom_alpha"
                            )
                            if (showFadeOverlay) {
                                val bgColor = MaterialTheme.colorScheme.background
                                val fadePx = with(LocalDensity.current) { 8.dp.toPx() } // Fade size
                                Box(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .drawWithContent {
                                            drawContent()
                                            // Each rect is bound to its own band. Left unbounded it
                                            // covers the whole list, and the clamped tail of the
                                            // gradient still costs a blend pass over every pixel
                                            if (topAlpha > 0f) {
                                                drawRect(
                                                    brush = Brush.verticalGradient(
                                                        colors = listOf(bgColor, Color.Transparent),
                                                        startY = 0f,
                                                        endY = fadePx
                                                    ),
                                                    size = Size(size.width, fadePx),
                                                    alpha = topAlpha
                                                )
                                            }
                                            if (bottomAlpha > 0f) {
                                                drawRect(
                                                    brush = Brush.verticalGradient(
                                                        colors = listOf(Color.Transparent, bgColor),
                                                        startY = size.height - fadePx,
                                                        endY = size.height
                                                    ),
                                                    topLeft = Offset(0f, size.height - fadePx),
                                                    size = Size(size.width, fadePx),
                                                    alpha = bottomAlpha
                                                )
                                            }
                                        }
                                )
                            }

                            val controlClearance = if (isFooterSlotReserved) {
                                footerBarOverlap
                            } else {
                                0.dp
                            }
                            ListScrollbar(
                                listState = listState,
                                alphabetTargets = scrollTargets,
                                alphabetMode = alphabetScrollMode,
                                extraBottomPadding = controlClearance
                            )

                            // Lift extra space for the MultiSelectBar when it's visible
                            ScrollToTopButton(
                                listState = listState,
                                enabled = !state.isReordering,
                                extraBottomPadding = controlClearance
                            )
                        }

                    }

                    val footerBarContent: @Composable (Modifier) -> Unit = { barModifier ->
                        HomeAppsFooterBars(
                            state = state,
                            apps = apps,
                            appActions = appActions,
                            searchState = searchState,
                            listedItems = filteredItems,
                            reorderItems = reorderItems,
                            orderedItems = orderedItems,
                            itemsByPackage = homeItemsByPackage,
                            groupedSelectionGroup = groupedSelectionGroup,
                            groupedSelectionPackages = groupedSelectionPackages,
                            sourceGroups = displayedSourceCategoryGroups,
                            isCustomCategoryView = isCustomCategoryView,
                            isSourceCategoryView = isSourceCategoryView,
                            listState = listState,
                            scope = scope,
                            modifier = barModifier
                        )
                    }
                    SideEffect { footerBar.bar = footerBarContent }
                    DisposableEffect(footerBar) { onDispose { footerBar.bar = null } }
                }
            }
        }
    }
}

/**
 * Fades out home chrome the docked footer bar stands in for while it is [covered], and keeps
 * taps and screen readers off it meanwhile. It keeps its place in the layout, so nothing above
 * it moves when the bar comes and goes.
 */
@Composable
private fun Modifier.coveredByFooterBar(covered: Boolean): Modifier {
    val alpha by animateFloatAsState(
        targetValue = if (covered) 0f else 1f,
        animationSpec = tween(Defaults.ANIMATION_DURATION_SHORT),
        label = "footer_chrome_alpha"
    )
    return graphicsLayer { this.alpha = alpha }.then(
        if (covered) {
            Modifier
                .clearAndSetSemantics {}
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                }
        } else {
            Modifier
        }
    )
}

/**
 * The filter in effect with how many apps it keeps out of view, in the glass of the home chrome.
 * Tinted as the highlighted sort button is, so both read as the same state. Tapping it reopens
 * the list options to change the filter; the close button beside it drops it.
 */
@Composable
private fun HomeActiveFilterRow(
    filterMode: HomeAppFilterMode,
    hiddenCount: Int,
    onClick: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Holds the last active filter through the exit animation, once the live one is back to ALL
    var shownMode by remember { mutableStateOf(filterMode) }
    var shownCount by remember { mutableIntStateOf(hiddenCount) }
    if (filterMode.isActive) {
        shownMode = filterMode
        shownCount = hiddenCount
    }

    val highlight = BottomActionTone.Highlight.colors()

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Defaults.ItemSpacing),
        verticalAlignment = Alignment.CenterVertically
    ) {
        GlassButton(
            label = pluralStringResource(
                R.plurals.home_app_filter_active,
                shownCount,
                stringResource(shownMode.labelRes),
                shownCount.toString()
            ),
            selected = true,
            onClick = onClick,
            modifier = Modifier.weight(1f),
            icon = Icons.Outlined.FilterList,
            containerColor = highlight.container,
            contentColor = highlight.content,
            borderColor = highlight.border,
            role = Role.Button,
            pressScale = true,
            hapticFeedback = true
        )
        GlassButton(
            label = stringResource(R.string.clear),
            selected = false,
            onClick = onClear,
            modifier = Modifier.width(48.dp),
            icon = Icons.Outlined.Close,
            role = Role.Button,
            pressScale = true,
            hapticFeedback = true
        )
    }
}

private fun LazyListScope.filterEmptyState(
    isFilterEmpty: Boolean,
    filterMode: HomeAppFilterMode,
    onClearFilter: () -> Unit,
    keyPrefix: String = ""
) {
    if (!isFilterEmpty) return

    item(key = "${keyPrefix}filter_empty") {
        EmptyState(
            message = stringResource(R.string.home_no_apps_filter_title),
            icon = Icons.Outlined.FilterListOff,
            subtitle = stringResource(
                R.string.home_no_apps_filter_subtitle,
                stringResource(filterMode.labelRes)
            ),
            action = CardAction(
                icon = Icons.Outlined.FilterList,
                label = stringResource(R.string.clear),
                onClick = onClearFilter
            ),
            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.animateItem()
        )
    }
}

/** A thin bar while sources load or installs are checked behind the cards already shown. */
@Composable
private fun HomeBackgroundLoadingBar(@androidx.annotation.StringRes label: Int?, modifier: Modifier = Modifier) {
    // Keeps the last label while the bar fades out
    var shown by remember { mutableStateOf(label) }
    if (label != null) shown = label
    AnimatedVisibility(visible = label != null, modifier = modifier) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            shown?.let {
                Text(stringResource(it), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
