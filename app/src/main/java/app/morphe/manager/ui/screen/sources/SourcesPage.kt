/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.sources

import app.morphe.manager.domain.apk.exportFileName

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.morphe.manager.R
import app.morphe.manager.domain.bundles.*
import app.morphe.manager.domain.bundles.PatchBundleSource.Extensions.hasPrereleaseChannel
import app.morphe.manager.domain.bundles.PatchBundleSource.Extensions.isDefault
import app.morphe.manager.domain.bundles.PatchBundleSource.Extensions.usesPrerelease
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.manager.SourceBundleSortMode
import app.morphe.manager.domain.manager.SourceCategoryStore
import app.morphe.manager.domain.manager.SourceGrouping
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.domain.repository.SourceMuteRepository
import app.morphe.manager.domain.repository.appsBrought
import app.morphe.manager.notification.UserMessages
import app.morphe.manager.ui.model.SourceFilterMode
import app.morphe.manager.ui.screen.home.*
import app.morphe.manager.ui.screen.shared.*
import app.morphe.manager.ui.viewmodel.CategoryActions
import app.morphe.manager.ui.viewmodel.HomeViewModel
import app.morphe.manager.ui.viewmodel.SourceListState
import app.morphe.manager.util.*
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*
import com.composables.icons.materialsymbols.roundedfilled.*
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import sh.calvin.reorderable.ReorderableItem
import java.util.Locale

/** Enough placeholder rows to fill the page on open without implying a count. */
private val SourceShimmerRows = (0 until 4).toList()

/**
 * The sources page of the main screen: every patch source as a card folding out its details and
 * actions, searched from the page's header, sorted, filtered and grouped from a panel docked under
 * the list, and long-pressed into a selection acted on at once or dragged into order.
 *
 * @param bottomBarHeight Height of the navigation floating over the page, which the list ends clear of.
 * @param state The panels docked under the list, held by the screen, whose navigation gives way to them.
 * @param onboardingState Set while the tour runs, which points into the first source.
 * @param alertsHeight How far down the alerts reach under the header, which the list starts below.
 * @param onHeaderHeightChange Told the header's height, for the alerts floating over the page below it.
 * @param onSourceAdded Called once sources are submitted from the add source panel.
 */
@Composable
fun SourcesPage(
    homeViewModel: HomeViewModel,
    bottomBarHeight: Dp,
    state: SourcesPageState,
    onboardingState: GlobalOnboardingState? = null,
    alertsHeight: () -> Dp = { 0.dp },
    onHeaderHeightChange: (Dp) -> Unit = {},
    onSourceAdded: () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val repository = homeViewModel.patchBundleRepository

    // Replacing the file of a local source keeps its uid, so the patch selection and options
    // stay attached instead of being stranded on a freshly added second source
    val openLocalBundleUpdatePicker = rememberAdaptiveFilePicker(
        mimeTypes = MPP_FILE_MIME_TYPES,
        onResult = { uri ->
            val uid = homeViewModel.localBundleUpdateUid
            homeViewModel.localBundleUpdateUid = null
            if (uri != null && uid != null) homeViewModel.updateLocalSource(uid, uri)
        }
    )

    val openBundlePicker = rememberAdaptiveMultiFilePicker(
        mimeTypes = MPP_FILE_MIME_TYPES,
        onResult = homeViewModel::pickBundles
    )

    // The files picked are held outside for the picker's round trip, so they go once the panel does
    LaunchedEffect(state.isAddingSource) {
        if (!state.isAddingSource) homeViewModel.clearPickedBundles()
    }

    SourcesPageContent(
        bottomBarHeight = bottomBarHeight,
        state = state,
        onboardingState = onboardingState,
        alertsHeight = alertsHeight,
        onHeaderHeightChange = onHeaderHeightChange,
        addSourcePanel = {
            AddSourcePanel(
                visible = state.isAddingSource,
                onClose = state::closeAddSource,
                onSubmit = { urls, options ->
                    homeViewModel.addSources(urls, options)
                    state.closeAddSource()
                    onSourceAdded()
                },
                onPickFiles = { openBundlePicker() },
                onRemoveFile = homeViewModel::unpickBundle,
                localFiles = homeViewModel.pickedBundleImports,
                onCheckUrl = repository::checkRemoteUrl,
                modifier = Modifier.fillMaxWidth()
            )
        },
        onDelete = { bundles -> scope.launch { repository.remove(*bundles.toTypedArray()) } },
        onToggleEnabled = { bundles -> scope.launch { repository.disable(*bundles.toTypedArray()) } },
        onUpdate = { bundles ->
            // A local source has nothing to fetch from, so it asks for a replacement file instead,
            // which can only be picked for one at a time
            val local = bundles.singleOrNull()?.takeUnless { it is RemotePatchBundle }
            if (local != null) {
                homeViewModel.localBundleUpdateUid = local.uid
                openLocalBundleUpdatePicker()
            } else {
                scope.launch {
                    repository.updateOrRepair(bundles.filterIsInstance<RemotePatchBundle>(), showMessage = true)
                }
            }
        },
        onRename = { bundle ->
            homeViewModel.bundleToRename = bundle
            homeViewModel.showRenameBundleDialog = true
        },
        onReorder = { orderedUids -> scope.launch { repository.reorderBundles(orderedUids) } }
    )
}

@Composable
private fun SourcesPageContent(
    bottomBarHeight: Dp,
    state: SourcesPageState,
    onboardingState: GlobalOnboardingState?,
    alertsHeight: () -> Dp,
    onHeaderHeightChange: (Dp) -> Unit,
    addSourcePanel: @Composable () -> Unit,
    onDelete: (List<PatchBundleSource>) -> Unit,
    // Flips each source, on or off
    onToggleEnabled: (List<PatchBundleSource>) -> Unit,
    onUpdate: (List<PatchBundleSource>) -> Unit,
    onRename: (PatchBundleSource) -> Unit,
    onReorder: (List<Int>) -> Unit
) {
    val patchBundleRepository: PatchBundleRepository = koinInject()
    val prefs: PreferencesManager = koinInject()
    val sourceMuteRepository: SourceMuteRepository = koinInject()
    val categoryStore: SourceCategoryStore = koinInject()
    val messages: UserMessages = koinInject()
    val scope = rememberCoroutineScope()

    val sources by patchBundleRepository.visibleSources.collectAsStateWithLifecycle()
    val bundleState by patchBundleRepository.bundleState.collectAsStateWithLifecycle()
    val isLoadingSources = bundleState is PatchBundleRepository.BundleState.Loading
    val patchCounts by patchBundleRepository.patchCountsFlow.collectAsStateWithLifecycle(emptyMap())
    val activeUpdateUids by patchBundleRepository.activeUpdateUidsFlow.collectAsStateWithLifecycle(emptySet())
    val metadataFetchErrors by patchBundleRepository.metadataFetchErrors.collectAsStateWithLifecycle(emptyMap())
    val manualUpdateInfo by patchBundleRepository.manualUpdateInfo.collectAsStateWithLifecycle(emptyMap())
    val experimentalVersionsEnabled by prefs.bundleExperimentalVersionsEnabled.getAsState()
    // Every source, not only the enabled ones: a disabled source still answers a patch search
    // and still declares whether it carries experimental targets
    val bundleInfo by patchBundleRepository.allBundlesInfoFlow.collectAsStateWithLifecycle(emptyMap())
    val appMetadata by patchBundleRepository.allAppMetadata.collectAsStateWithLifecycle()
    // Walked by the app counts and by every keystroke of a search, so read off the patches once
    val listedAppsBySource = remember(bundleInfo) { bundleInfo.mapValues { [_, info] -> info.listedApps } }
    val withExperimentalVersions = remember(bundleInfo) {
        bundleInfo.filterValues { it.hasExperimentalVersions() }.keys
    }
    val blockedSources by patchBundleRepository.blockedSources.collectAsStateWithLifecycle(emptyMap())
    val keptFrom by sourceMuteRepository.mutedSources.collectAsStateWithLifecycle(emptyMap())
    val unseenNewApps by sourceMuteRepository.unseenNewApps.collectAsStateWithLifecycle(emptyMap())
    val appCounts = remember(bundleInfo, listedAppsBySource, keptFrom, unseenNewApps) {
        bundleInfo.mapValues { [uid, info] ->
            val listed = listedAppsBySource[uid].orEmpty()
            SourceAppCount(
                brought = info.appsBrought(keptFrom).size,
                listed = listed.size,
                // An app the source has since dropped is nothing left to look at
                unseen = unseenNewApps[uid].orEmpty().count { it in listed }
            )
        }
    }

    // The tour points into the first source, so it stays open while the tour runs
    val isTourRunning = onboardingState?.sheetOnboardingActive == true

    val dialogs = remember { SourcesDialogsState() }
    // Search, sorting and filtering are offered from two sources up
    val isSearchable = sources.size >= 2
    val search = rememberSearchFieldState(searchable = isSearchable)
    var pickedFilter by rememberSaveable { mutableStateOf(SourceFilterMode.ALL) }
    LaunchedEffect(isSearchable) {
        if (!isSearchable) {
            state.isListOptionsOpen = false
            pickedFilter = SourceFilterMode.ALL
        }
    }
    // Expanded state lifted out of LazyColumn so it survives scroll-off-screen recomposition
    var expandedBundleUids by remember { mutableStateOf<Set<Int>>(emptySet()) }

    // Drag-and-drop state
    val listState = rememberLazyListState()
    // The rows the tour points at are on the first card, which has to be in the list for them to
    // bring themselves into view
    LaunchedEffect(onboardingState, sources) {
        onboardingState?.onScrollToFirstSource = {
            expandedBundleUids = sources.firstOrNull()?.uid?.let(::setOf).orEmpty()
            scope.launch { listState.scrollToItem(0) }
        }
        onboardingState?.onScrollToPrerelease = {
            scope.launch { listState.scrollToItem(0) }
        }
    }
    var localOrder by remember { mutableStateOf(sources.map { it.uid }) }
    var isDragging by remember { mutableStateOf(false) }
    LaunchedEffect(sources) {
        val sourceUids = sources.map { it.uid }
        // A source deleted or gone from under the selection is nothing left to act on
        state.selection.retain { it in sourceUids }
        if (isDragging) return@LaunchedEffect
        localOrder = localOrder.reconciledWith(sourceUids)
    }
    val sortModePreference by prefs.sourceBundleSortMode.getAsState()
    val sourceSortMode = SourceBundleSortMode.fromPreference(sortModePreference)
    val grouping by prefs.sourceGrouping.getAsState()
    val categoryState by categoryStore.state.collectAsStateWithLifecycle()
    val categories = remember(categoryStore) { CategoryActions<Int>(categoryStore, Int::toString) }
    val list = remember(sources, grouping, categoryState, blockedSources, metadataFetchErrors) {
        SourceListState(
            sources = sources,
            grouping = grouping,
            categoryState = categoryState,
            blocked = blockedSources,
            metadataFetchErrors = metadataFetchErrors
        )
    }
    // The tour points into the first source, which a collapsed category would hide
    val isGrouped = grouping == SourceGrouping.CATEGORIES && isSearchable && !isTourRunning
    val isManualSort = sourceSortMode == SourceBundleSortMode.MANUAL
    // The list otherwise holds on to whichever source led it, which a new order leaves somewhere
    // in the middle, so a new order starts the list over from its top. A search ranks its results,
    // so every new query is a new order too, and so is a new grouping. Requested in the pass that
    // brings the order, so the list is laid out from the top at once rather than a frame later
    OnValueChange(Triple(sourceSortMode, isGrouped, search.terms)) { listState.requestScrollToItem(0) }
    val orderedSources = remember(localOrder, sources, sourceSortMode) {
        sources.sortedForSourceSort(sourceSortMode, localOrder)
    }
    // Apps and patches are searched alongside source names, so one query answers which source
    // carries them. Apps kept from a source still count, as this is how they are found again.
    // Blocked sources stay out, since nothing they hold is reachable anyway
    val searchMatches: Map<Int, SourceSearchMatches> = remember(
        bundleInfo, listedAppsBySource, appMetadata, blockedSources, search.terms
    ) {
        val query = search.terms.takeIf { it.isNotEmpty() } ?: return@remember emptyMap()
        buildMap {
            bundleInfo.forEach { [uid, info] ->
                if (uid in blockedSources) return@forEach
                val matches = SourceSearchMatches(
                    apps = listedAppsBySource[uid].orEmpty().count { packageName ->
                        (packageName.contains(query, ignoreCase = true) || appMetadata[packageName]?.displayName?.contains(query, ignoreCase = true) == true)
                    },
                    patches = info.patches.count { it.matchesQuery(query) }
                )
                if (matches.apps > 0 || matches.patches > 0) put(uid, matches)
            }
        }
    }
    // A home alert opens the page on the sources that need attention, while any still does
    val sourceFilter = if (state.isShowingIssues && list.hasIssues) SourceFilterMode.ISSUES else pickedFilter
    val filteredSources = remember(orderedSources, sourceFilter, list) {
        orderedSources.filter { source -> list.matches(source, sourceFilter) }
    }
    val visibleSources = remember(filteredSources, searchMatches, search.terms) {
        val query = search.terms
        if (query.isEmpty()) return@remember filteredSources
        filteredSources
            .filter { source -> source.matchesQuery(query) || source.uid in searchMatches }
            // A source the query names comes first, then the ones patching an app it names, then
            // the rest by matching patches. The sort is stable, so ties keep the order the sort
            // mode gave them, and clearing the query drops back to that order untouched
            .sortedWith(
                compareByDescending<PatchBundleSource> { it.matchesQuery(query) }
                    .thenByDescending { searchMatches[it.uid]?.apps ?: 0 }
                    .thenByDescending { searchMatches[it.uid]?.patches ?: 0 }
            )
    }
    // What a search or a filter finds is shown whichever category it is in
    val isExpandingAll = search.isFiltering || sourceFilter.isActive
    val rows = remember(list, visibleSources, isGrouped, isExpandingAll, state.reorder) {
        list.rows(visibleSources, isGrouped, isExpandingAll, state.reorder)
    }
    val reorderedCategory = (state.reorder as? SourceReorder.Sources)?.category
    // The list holds on to the card that led the reorder, which leaves the header of its category
    // above the screen, so the list goes on from that header instead
    ScopedReorderEnd(reorderedCategory) { left ->
        val header = rows.indexOfFirst { it is SourceRow.Header && it.group.category?.id == left.category?.id }
        if (header >= 0) listState.requestScrollToItem(header)
    }
    // The alphabet rail reads positions off a list that is in name order, which a search ranking
    // results by relevance no longer is
    val alphabetScrollMode = !search.isFiltering &&
            (sourceSortMode == SourceBundleSortMode.NAME_ASC ||
                    sourceSortMode == SourceBundleSortMode.NAME_DESC)
    val sourceScrollTargets = remember(alphabetScrollMode, rows) {
        if (!alphabetScrollMode) {
            emptyList()
        } else {
            buildScrollTargets { emit ->
                rows.forEachIndexed { index, row ->
                    if (row is SourceRow.Card) emit(index, row.source.displayTitle)
                }
            }
        }
    }
    val haptic = LocalHapticFeedback.current

    fun moveRow(from: Int, to: Int) {
        when (val reorder = state.reorder) {
            is SourceReorder.Categories -> state.startCategoryReorder(reorder.order.moved(from, to))
            is SourceReorder.Sources -> localOrder = localOrder.movedWithin(reorder.uids, from, to)
            null -> Unit
        }
    }

    // Switching branches invalidates whatever the changelog dialog is holding, so an open dialog
    // closes rather than keeping entries from the branch that was just left
    fun applyPrerelease(bundles: List<PatchBundleSource>, usePrerelease: Boolean) {
        if (bundles.any { it.uid == dialogs.changelogUid }) {
            dialogs.changelogUid = null
        }
        scope.launch {
            patchBundleRepository.setUsePrerelease(bundles.uids(), usePrerelease)
        }
    }

    fun setPrerelease(bundles: List<PatchBundleSource>, usePrerelease: Boolean) {
        if (usePrerelease) dialogs.toConfirmPrerelease = bundles else applyPrerelease(bundles, false)
    }

    fun setExperimentalVersions(bundles: List<PatchBundleSource>, useExperimental: Boolean) {
        scope.launch {
            patchBundleRepository.setUseExperimentalVersions(bundles.uids(), useExperimental)
        }
    }

    // Check if only default bundle exists
    val isSingleDefaultBundle = sources.size == 1

    // Auto-enable the default bundle if it's the only one and disabled. Keyed by that condition
    // rather than the list: the call toggles, so a second emission before it lands would undo it
    val lonelyDisabledDefault = sources.singleOrNull()?.takeIf { it.isDefault && !it.enabled }
    LaunchedEffect(lonelyDisabledDefault != null) {
        lonelyDisabledDefault?.let { onToggleEnabled(listOf(it)) }
    }

    val context = LocalContext.current
    val openUrl = rememberOpenUrl()

    fun shareText(text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = TEXT_MIMETYPE
            putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(intent, null))
    }

    val patchesExporter = rememberFileExporter(
        mimeType = MPP_MIMETYPE,
        successMessage = R.string.sources_management_export_patches_success,
        failureMessage = R.string.sources_management_export_patches_failed
    )

    fun cardActions(bundle: PatchBundleSource) = SourceCardActions(
        onPatchesClick = { dialogs.patchesOf = bundle },
        onAppsClick = { dialogs.appsOf = bundle },
        onVersionClick = {
            if (bundle is RemotePatchBundle) {
                dialogs.changelogUid = bundle.uid
            }
        },
        onOutdatedManagerClick = { dialogs.needingManagerUpdate = bundle },
        onReviewSigningKey = { (bundle as? RemotePatchBundle)?.let { dialogs.toTrustKey = it } },
        // Only while nothing was downloaded, see PatchBundleRepository.changeRemoteLink
        onChangeLink = (bundle as? RemotePatchBundle)
            ?.takeIf { !it.isDefault && it.state is PatchBundleSource.State.Missing }
            ?.let { remote -> { dialogs.toChangeLink = remote } },
        onOpenInBrowser = {
            openUrl((bundle as? RemotePatchBundle)?.browsePageUrl ?: SOURCE_REPO_URL)
        },
        onReportIssue = {
            openUrl((bundle as? RemotePatchBundle)?.issuesPageUrl ?: SOURCE_REPO_URL)
        },
        onShare = (bundle as? RemotePatchBundle)?.addSourceLink?.let { link ->
            { shareText(link) }
        },
        onExport = bundle.installedPatchesFile?.let { file ->
            { patchesExporter.export(file, bundle.exportFileName) }
        },
        onPrereleasesToggle = if (bundle.hasPrereleaseChannel) {
            { usePrerelease -> setPrerelease(listOf(bundle), usePrerelease) }
        } else null,
        onExperimentalVersionsToggle = if (bundle.offersExperimentalVersions(withExperimentalVersions)) {
            { useExperimental -> setExperimentalVersions(listOf(bundle), useExperimental) }
        } else null,
        onDisable = { onToggleEnabled(listOf(bundle)) },
        onUpdate = { onUpdate(listOf(bundle)) },
        onRename = { onRename(bundle) },
        onDelete = { dialogs.toDelete = listOf(bundle) }
    )

    // Registered inside the page so it outranks the main screen's own back handling
    SearchFieldBackHandler(search)
    val searchLabel = stringResource(R.string.sources_search)
    val manualSortHint = stringResource(R.string.sources_sort_manual_hint)
    val groupHint = stringResource(R.string.sources_group_categories_hint)

    // What the options panel offers
    val listOptions = listOf(
        listOptionSection(
            R.string.sort, MaterialSymbols.Rounded.Sort.autoMirrored, sourceSortMode, SourceBundleSortMode.MANUAL
        ) { mode ->
            if (mode == SourceBundleSortMode.MANUAL) messages.show(manualSortHint)
            scope.launch { prefs.sourceBundleSortMode.update(mode.name) }
        },
        listOptionSection(
            R.string.filter, MaterialSymbols.Rounded.Filter_list, sourceFilter, SourceFilterMode.ALL
        ) {
            state.stopShowingIssues()
            pickedFilter = it
        },
        listOptionSection(
            R.string.group, MaterialSymbols.Rounded.Category, list.grouping, SourceGrouping.NONE
        ) { grouping ->
            // Nothing on the page offers a first category until a source is selected
            if (grouping == SourceGrouping.CATEGORIES && list.categoryState.categories.isEmpty()) {
                messages.show(groupHint)
            }
            scope.launch { prefs.sourceGrouping.update(grouping) }
        }
    )

    val uncategorizedTitle = stringResource(R.string.home_category_uncategorized)
    val listReorder = state.reorder?.let { reorder ->
        ListReorder(
            onDone = {
                when (reorder) {
                    is SourceReorder.Categories -> categories.saveOrder(reorder.order)
                    is SourceReorder.Sources -> onReorder(localOrder)
                }
                state.exitReorder()
            },
            onCancel = {
                localOrder = sources.map { it.uid }
                state.exitReorder()
            },
            groupTitle = reorderedCategory?.let { it.category?.name ?: uncategorizedTitle }
        )
    }

    // Each category orders its sources on its own, so a selection spread over several has no order to edit
    val selectedCategory = if (isGrouped) list.categoryHolding(state.selection.keys.toSet()) else null

    // Every source an update reaches, the same as selecting them all and updating
    val refresh = { onUpdate(sources.filter { it is RemotePatchBundle && it.uid !in blockedSources }) }
    // Selecting, reordering and the tour each hold the list still
    val canRefresh = !isLoadingSources && !state.isSelecting && !state.isReordering && !isTourRunning

    PinnedHeaderPage(
        header = {
            PageHeader(
                title = stringResource(R.string.sources),
                subtitle = listReorder?.subtitle
                    ?: pluralStringResource(R.plurals.sources_management_subtitle, sources.size, sources.size.toString()),
                // A query would narrow the list the order is being dragged on
                search = search.takeIf { listReorder == null },
                searchLabel = searchLabel,
                searchEnabled = isSearchable
            ) {
                if (listReorder != null) {
                    ReorderHeaderActions(listReorder)
                    return@PageHeader
                }
                RefreshAction(onRefresh = refresh, enabled = canRefresh)
                AnimatedVisibility(visible = isSearchable) {
                    ListOptionsButton(
                        sortRes = sourceSortMode.labelRes,
                        filterRes = sourceFilter.labelRes.takeIf { sourceFilter.isActive },
                        open = state.isListOptionsOpen,
                        onClick = state::toggleListOptions
                    )
                }
                TitleAction(
                    icon = MaterialSymbols.RoundedFilled.Add,
                    contentDescription = stringResource(R.string.add),
                    onClick = state::openAddSource,
                    style = TitleActionStyle.Accent,
                    modifier = Modifier
                )
            }
        },
        scrollState = listState,
        bottomBar = {
            addSourcePanel()
            ListOptionsPanel(
                visible = state.isListOptionsOpen,
                sections = listOptions,
                onClose = { state.isListOptionsOpen = false },
                modifier = Modifier.fillMaxWidth()
            )
            SourcesSelectionBar(
                state = state,
                sources = sources,
                listed = rows.filterIsInstance<SourceRow.Card>().map { it.source },
                blocked = blockedSources.keys,
                withExperimentalVersions = withExperimentalVersions,
                experimentalVersionsEnabled = experimentalVersionsEnabled,
                onUpdate = onUpdate,
                onToggleEnabled = onToggleEnabled,
                onSetPrerelease = ::setPrerelease,
                onSetExperimentalVersions = ::setExperimentalVersions,
                onDelete = { dialogs.toDelete = it },
                onMoveToCategory = { state.categoryDialogs.isMovingSelection = true }.takeIf { isGrouped },
                // Reorder maps list positions onto the full order, so a filtered list would move
                // the wrong sources. A search is only put away, being typed again in a moment
                onStartReorder = if (
                    isManualSort && !sourceFilter.isActive && (!isGrouped || selectedCategory != null)
                ) {
                    {
                        search.collapse()
                        state.startReorder(selectedCategory)
                    }
                } else null,
                modifier = Modifier.fillMaxWidth()
            )
            CategoryActionBar(
                activeCategoryTitle = state.activeCategory?.name,
                visible = state.activeCategory != null,
                onRename = {
                    state.categoryDialogs.renaming = state.activeCategory
                    state.closeCategory()
                },
                onDelete = {
                    state.categoryDialogs.deleting = state.activeCategory
                    state.closeCategory()
                },
                onEnterReorder = {
                    search.collapse()
                    state.startCategoryReorder(list.categoryState.categories.map { it.id })
                },
                onClose = state::closeCategory,
                modifier = Modifier.fillMaxWidth()
            )
        },
        onHeaderHeightChange = onHeaderHeightChange
    ) { insets ->
        // Clear of whichever floats over the list's lower edge, the navigation or the options
        val listBottom = maxOf(bottomBarHeight, insets.bottom)
        val reorderableState = rememberPageReorderState(listState, insets.top, listBottom) { from, to ->
            moveRow(from.index, to.index)
        }
        // Bundle cards, running on under the header and the navigation floating over the page
        val listRowResizing = remember { ListRowResizing() }
        CompositionLocalProvider(LocalListRowResizing provides listRowResizing) {
            // A row the tour turns to comes out from under the header, the alerts and the navigation
            ProvideBringIntoViewInsets(top = insets.top, bottom = listBottom, extraTop = alertsHeight) {
                AppPullToRefreshBox(
                    // The cards show which sources are being updated, and the update says how it went
                    isRefreshing = false,
                    onRefresh = refresh,
                    enabled = canRefresh,
                    modifier = Modifier.fillMaxSize(),
                    // Drawn out from under the header and the alerts rather than the status bar, as the list is
                    indicatorTop = { insets.top + alertsHeight() }
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScrollFade(listState),
                        verticalArrangement = Arrangement.spacedBy(Defaults.SpaceMedium),
                        contentPadding = remember(insets, listBottom, alertsHeight) {
                            ListContentPadding(
                                horizontal = insets.horizontal,
                                top = insets.top + Defaults.SpaceMedium,
                                bottom = listBottom + Defaults.SpaceLarge,
                                extraTop = alertsHeight
                            )
                        }
                    ) {
                        if (isLoadingSources) {
                            items(SourceShimmerRows, key = { index -> "shimmer_$index" }) {
                                ShimmerBundleRow()
                            }
                        }

                        if ((search.isFiltering || sourceFilter.isActive) && visibleSources.isEmpty()) {
                            item(key = "search_empty") {
                                EmptyState(
                                    message = stringResource(R.string.search_no_results),
                                    icon = MaterialSymbols.Rounded.Search_off
                                )
                            }
                        }

                        items(rows, key = { it.key }, contentType = { it::class }) { row ->
                            if (row is SourceRow.Header) {
                                val category = row.group.category
                                SourceCategoryRow(
                                    reorderableState = reorderableState,
                                    row = row,
                                    list = list,
                                    state = state,
                                    onToggle = { categories.toggleCollapsed(category?.id) }
                                        .takeUnless { isExpandingAll }
                                )
                                return@items
                            }
                            val bundle = (row as SourceRow.Card).source
                            val useExperimentalVersions = bundle.uid.toString() in experimentalVersionsEnabled

                            val isFirstCard = bundle.uid == visibleSources.firstOrNull()?.uid
                            val toggleSelected = { state.selection.toggle(bundle.uid) }
                            val toggleExpanded = {
                                expandedBundleUids = if (bundle.uid in expandedBundleUids) {
                                    expandedBundleUids - bundle.uid
                                } else {
                                    expandedBundleUids + bundle.uid
                                }
                            }
                            val selectOnLongPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                if (state.isSelecting) toggleSelected() else state.startSelection(bundle.uid)
                            }
                            ReorderableItem(
                                reorderableState,
                                key = bundle.uid,
                                animateItemModifier = Modifier.animatedListItem(this)
                            ) { itemIsDragging ->
                                BundleManagementCard(
                                    bundle = bundle,
                                    info = SourceCardInfo(
                                        updateInfo = manualUpdateInfo[bundle.uid],
                                        patchCount = patchCounts[bundle.uid] ?: 0,
                                        searchMatches = searchMatches[bundle.uid],
                                        appCount = appCounts[bundle.uid] ?: SourceAppCount.NONE,
                                        isUpdating = bundle.uid in activeUpdateUids,
                                        metadataFetchError = metadataFetchErrors[bundle.uid],
                                        blockedInfo = blockedSources[bundle.uid],
                                        useExperimentalVersions = useExperimentalVersions
                                    ),
                                    actions = cardActions(bundle),
                                    // Folded while reordering, so a card is dragged by its header alone
                                    expanded = !state.isReordering && (isSingleDefaultBundle ||
                                        bundle.uid in expandedBundleUids || (isTourRunning && isFirstCard)),
                                    onHeaderClick = when {
                                        state.isReordering -> null
                                        state.isSelecting -> toggleSelected
                                        isSingleDefaultBundle -> null
                                        else -> toggleExpanded
                                    },
                                    // The tour holds the first card open for its own steps, and a lone
                                    // source has its own card for everything a selection would offer
                                    onLongClick = selectOnLongPress.takeUnless {
                                        isTourRunning || state.isReordering || isSingleDefaultBundle
                                    },
                                    isSelectionMode = state.isSelecting,
                                    isSelected = state.selection.contains(bundle.uid),
                                    forceExpanded = isSingleDefaultBundle,
                                    isDragging = itemIsDragging,
                                    dragHandleModifier = if (state.isReordering) {
                                        Modifier.draggableHandle(
                                            onDragStarted = {
                                                isDragging = true
                                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            },
                                            onDragStopped = { isDragging = false }
                                        )
                                    } else null,
                                    onMove = if (state.isReordering) {
                                        // A step without the drag, which a screen reader moves a source by instead
                                        { by -> rows.indexOf(row).let { moveRow(it, it + by) } }
                                    } else null,
                                    tour = onboardingState?.takeIf { isFirstCard },
                                    modifier = Modifier.zIndex(if (itemIsDragging) 1f else 0f)
                                )
                            }
                        }
                    }
                }
            }
        }

        ListScrollbar(
            listState = listState,
            modifier = Modifier.padding(insets.scrollbarPadding(bottom = listBottom)),
            alphabetTargets = sourceScrollTargets,
            alphabetMode = alphabetScrollMode
        )

        ScrollToTopButton(
            listState = listState,
            enabled = !state.isReordering,
            extraBottomPadding = listBottom
        )
    }

    SourcesPageDialogs(
        dialogs = dialogs,
        sources = sources,
        metadataFetchErrors = metadataFetchErrors,
        query = search.query,
        onDelete = { bundles ->
            onDelete(bundles)
            state.exitSelection()
        },
        onEnablePrerelease = { bundles ->
            applyPrerelease(bundles, true)
            state.exitSelection()
        }
    )

    CategoryDialogs(
        state = state.categoryDialogs,
        actions = categories,
        categories = list.categoryState.categories,
        nameDescription = R.string.sources_category_name_description,
        deleteMessage = R.string.sources_category_delete_moves_sources,
        selection = { state.selection.keys.toSet() },
        onSelectionMoved = state::exitSelection
    )
}

private fun List<PatchBundleSource>.sortedForSourceSort(
    sortMode: SourceBundleSortMode,
    manualOrder: List<Int>
): List<PatchBundleSource> = when (sortMode) {
    SourceBundleSortMode.MANUAL -> {
        val byUid = associateBy { it.uid }
        val ordered = manualOrder.mapNotNull { uid -> byUid[uid] }
        val orderedUids = ordered.map { it.uid }.toSet()
        ordered + filter { it.uid !in orderedUids }
    }

    SourceBundleSortMode.LAST_UPDATED -> sortedWith(
        compareByDescending<PatchBundleSource> { it.releasedAt ?: 0L }
            .thenBy { it.sourceSortTitle() }
            .thenBy { it.uid }
    )

    SourceBundleSortMode.NAME_ASC -> sortedWith(
        compareBy<PatchBundleSource> { it.sourceSortTitle() }
            .thenBy { it.uid }
    )

    SourceBundleSortMode.NAME_DESC -> sortedWith(
        compareByDescending<PatchBundleSource> { it.sourceSortTitle() }
            .thenBy { it.uid }
    )

    SourceBundleSortMode.ENABLED_FIRST -> sortedWith(
        compareByDescending<PatchBundleSource> { it.enabled }
            .thenBy { it.sourceSortTitle() }
            .thenBy { it.uid }
    )
}

private fun PatchBundleSource.sourceSortTitle(): String =
    displayTitle.lowercase(Locale.ROOT)

/** Whether the source's own name answers to a search query, before its patches are consulted. */
private fun PatchBundleSource.matchesQuery(query: String): Boolean =
    displayTitle.contains(query, ignoreCase = true) || name.contains(query, ignoreCase = true)

private fun List<PatchBundleSource>.uids() = mapTo(mutableSetOf()) { it.uid }

/**
 * Whether the experimental app versions switch is offered for the source, given the uids of the
 * sources [withExperimentalVersions] declaring any. One with a pre-release channel offers it only
 * while on that channel.
 */
internal fun PatchBundleSource.offersExperimentalVersions(withExperimentalVersions: Set<Int>) =
    uid in withExperimentalVersions && (!hasPrereleaseChannel || usesPrerelease)
