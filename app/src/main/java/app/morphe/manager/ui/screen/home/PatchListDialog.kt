/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.domain.bundles.PatchBundleSource
import app.morphe.manager.patcher.patch.CompatiblePackage
import app.morphe.manager.patcher.patch.PatchInfo
import app.morphe.manager.ui.screen.shared.*

/**
 * One block of a patch list dialog: the patches of one app, of one source, or the universal ones.
 *
 * @param packageName App the block lists its patches for, so their cards leave out what the block
 *   already says. Null for universal patches, which target no app.
 * @param accentColor Tints the block's header and cards, so blocks side by side tell apart.
 */
@Stable
internal class PatchListSection(
    val key: String,
    val title: String,
    val patches: List<PatchInfo>,
    val packageName: String?,
    val accentColor: Color? = null,
    val icon: @Composable (Modifier) -> Unit
)

/**
 * A patch list dialog: a header naming the app or source the list belongs to, a search, a filter
 * over [sections] when there are several, and the patches block by block.
 *
 * @param subtitle What the header sums the list up as.
 * @param accentColor Brand color of the app the list belongs to, when its source declares one.
 * @param notice Shown above the list, for what the user should know before reading it.
 * @param onExpertBadgeClick Marks the patches left out by default, and explains the mark.
 * @param sources The source each block stands for by its key, in a list with a block for each
 *   source. Each then has a tab and a page to swipe to, beside one holding them all, in place of
 *   the filter button, and a search leaves out the ones it found nothing in.
 * @param headerActions What the list's owner offers in the header, ahead of the filter.
 */
@Composable
internal fun PatchListDialog(
    icon: @Composable (Modifier) -> Unit,
    title: String,
    subtitle: String,
    sections: List<PatchListSection>,
    isLoading: Boolean,
    saveStateKey: String,
    onDismiss: () -> Unit,
    initialQuery: String = "",
    accentColor: Color? = null,
    notice: (@Composable () -> Unit)? = null,
    onExpertBadgeClick: (() -> Unit)? = null,
    sources: Map<String, PatchBundleSource?>? = null,
    headerActions: @Composable RowScope.() -> Unit = {}
) {
    val search = rememberSearchFieldState()
    LaunchedEffect(Unit) {
        if (initialQuery.isNotBlank()) {
            search.toggle()
            search.query = initialQuery
        }
    }

    var selectedKey by remember { mutableStateOf<String?>(null) }
    var showFilterSheet by remember { mutableStateOf(false) }
    // A block the list no longer holds cannot stay picked, or the filter would hide everything
    val filterKey = selectedKey?.takeIf { key -> sections.any { it.key == key } }

    val allPatches = remember(sections) { sections.flatMap { it.patches }.distinct() }
    val matchesPatch = rememberPatchMatcher(search.terms, allPatches)
    val groupingOptions = rememberPatchGroupingOptions()

    // Each block with what the search leaves of it, grouped the way the bundle asks.
    // A bundle may declare several patches under one name and compatibility, so rows are keyed by
    // their place in the block rather than by anything derived from the patch
    val matchedSections = remember(sections, matchesPatch, groupingOptions) {
        sections.mapNotNull { section ->
            val kept = section.patches.withIndex().filter { [_, patch] -> matchesPatch(patch) }
            when {
                kept.isEmpty() -> null
                // A block of universal patches already is the universal tail, which grouping would
                // only fold away behind a second header of the same name
                section.packageName == null ->
                    section to listOf(PatchGroup(key = section.key, title = null, items = kept))
                else -> section to buildPatchGroups(kept, groupingOptions, infoOf = { it.value })
            }
        }
    }
    // Read from the whole block, so a search does not change the versions it names
    val commonTargets = remember(sections) {
        sections.associate { it.key to commonTargetOf(it.patches, it.packageName) }
    }
    // A list about one app whose blocks all target the same versions names them once, in its header
    val headerTarget = remember(sections, commonTargets) {
        if (sections.map { it.packageName }.distinct().singleOrNull() == null) return@remember null
        sections.mapNotNull { commonTargets[it.key] }.distinctBy { it.versions }.singleOrNull()
    }
    val searchLabel = stringResource(R.string.expert_mode_search)
    val hasSections = sections.size > 1
    val hasTabs = sources != null && hasSections
    // The page of every source leads, so it is also where a search that empties the open one lands
    val pagerState = rememberSourcePagerState(listOf(ALL_SOURCES) + matchedSections.map { [section, _] -> section.key })
    val rows = remember(saveStateKey) { PatchListRowState(saveStateKey) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = null,
        accentColor = accentColor,
        footer = { PatchListFooter(onClose = onDismiss) },
        padding = DialogPadding.Compact,
        scrollable = false,
        contentArrangement = Arrangement.Top,
        fillContentHeight = true,
        hideFooterWhileTyping = true
    ) {
        // Back closes the search, then the filter, before the dialog itself. The last handler
        // registered is the first one asked, so they go in reverse
        BackHandler(enabled = filterKey != null) { selectedKey = null }
        BackHandler(enabled = hasTabs && pagerState.openIndex > 0) { pagerState.open(0) }
        SearchFieldBackHandler(search)

        Column(modifier = Modifier.fillMaxSize()) {
            ListDialogHeader(
                icon = icon,
                title = title,
                subtitle = subtitle,
                subtitleLoading = isLoading,
                search = search,
                searchLabel = searchLabel,
                badges = if (headerTarget == null || isLoading) null else {
                    {
                        var expanded by rememberSaveable(saveStateKey, "header_versions") {
                            mutableStateOf(false)
                        }
                        VersionBadges(
                            versions = headerTarget.versions.orEmpty().toList(),
                            experimental = headerTarget.experimentalVersions.orEmpty(),
                            expanded = expanded,
                            onToggle = { expanded = !expanded }
                        )
                    }
                }
            ) {
                headerActions()
                // A source can patch dozens of apps, more than a row of chips could hold
                if (hasSections && sources == null) {
                    TitleAction(
                        icon = Icons.Outlined.FilterList,
                        contentDescription = stringResource(R.string.filter),
                        onClick = { showFilterSheet = true },
                        style = TitleActionStyle.Toggle,
                        active = filterKey != null
                    )
                }
            }

            if (sources != null && hasTabs && !isLoading) {
                // Above the pages rather than in one, so it keeps its focus as they change
                AppDialogSearchHeader(
                    visible = search.visible,
                    value = search.query,
                    onValueChange = { search.query = it },
                    label = searchLabel,
                    modifier = Modifier.padding(top = Defaults.ItemSpacing)
                )
                PatchListTabs(
                    pagerState = pagerState,
                    matchedSections = matchedSections,
                    sources = sources,
                    modifier = Modifier.padding(top = Defaults.SpaceSmall)
                )
            }

            // A list read from the database arrives a frame or two late, and an empty list reads
            // as "nothing to patch" until it does
            AnimatedContent(
                targetState = isLoading,
                transitionSpec = Animations.fadeCrossfade(),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                label = "patchListLoading"
            ) { loading ->
                if (loading) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        PulsingLogoIndicator(delayed = true)
                    }
                    return@AnimatedContent
                }

                if (hasTabs) {
                    SourcePager(state = pagerState, modifier = Modifier.fillMaxSize()) { index, listState, modifier ->
                        PatchListRows(
                            state = rows,
                            listState = listState,
                            shownSections = if (index == 0) matchedSections
                            else listOfNotNull(matchedSections.getOrNull(index - 1)),
                            commonTargets = commonTargets,
                            isFiltering = search.isFiltering || index > 0,
                            showSectionHeaders = true,
                            showSectionVersions = headerTarget == null,
                            onExpertBadgeClick = onExpertBadgeClick,
                            showIndicators = false,
                            modifier = modifier
                        ) {
                            // Its share of the spacing makes the gap under the tabs
                            item(key = "top") { notice?.invoke() }
                        }
                    }
                    return@AnimatedContent
                }

                val listState = rememberLazyListState()
                // The list otherwise holds on to whichever row led it, which another block leaves
                // somewhere in the middle, so picking one starts the list over from its top
                LaunchedEffect(filterKey) {
                    listState.scrollToItem(0)
                }
                PatchListRows(
                    state = rows,
                    listState = listState,
                    shownSections = matchedSections.filter { [section, _] -> filterKey == null || section.key == filterKey },
                    commonTargets = commonTargets,
                    isFiltering = search.isFiltering || filterKey != null,
                    showSectionHeaders = hasSections,
                    showSectionVersions = headerTarget == null,
                    onExpertBadgeClick = onExpertBadgeClick,
                    pinnedFirstRow = true,
                    modifier = Modifier.fillMaxSize()
                ) {
                    // A row of the list rather than a field above it, so the rows below ease into
                    // place as it comes and goes. The row stays while the field is closed, and its
                    // share of the spacing makes the gap under the header
                    stickyHeader(key = "search") {
                        AppDialogSearchHeader(
                            visible = search.visible,
                            value = search.query,
                            onValueChange = { search.query = it },
                            label = searchLabel,
                            // Opaque, so rows scrolled under the gap stay hidden
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.background)
                                .padding(top = Defaults.ItemSpacing)
                        )
                    }

                    if (notice != null) item(key = "notice") { notice() }
                }
            }
        }
    }

    if (showFilterSheet) {
        SectionFilterSheet(
            sections = sections,
            selectedKey = filterKey,
            onSelect = { key ->
                selectedKey = key
                showFilterSheet = false
            },
            onDismiss = { showFilterSheet = false }
        )
    }
}

/** Key of the page holding the patches of every source, which no source's own can collide with. */
private const val ALL_SOURCES = "all"

/** A block with what a search leaves of its patches. */
private typealias MatchedSection = Pair<PatchListSection, List<PatchGroup<IndexedValue<PatchInfo>>>>

/** What is folded in a patch list, kept together across the pages that show the same blocks. */
@Stable
private class PatchListRowState(val saveStateKey: String) {
    var foldedKeys by mutableStateOf(emptySet<String>())
        private set
    val groups = PatchSectionState()

    fun toggle(sectionKey: String) {
        foldedKeys = if (sectionKey in foldedKeys) foldedKeys - sectionKey else foldedKeys + sectionKey
    }
}

/** A tab for every source together and one for each the search left patches in, with how many. */
@Composable
private fun PatchListTabs(
    pagerState: SourcePagerState,
    matchedSections: List<MatchedSection>,
    sources: Map<String, PatchBundleSource?>,
    modifier: Modifier = Modifier
) {
    val counts = remember(matchedSections) {
        matchedSections.map { [_, groups] -> groups.sumOf { it.items.size } }
    }
    val openIndex = pagerState.openIndex
    SourceTabRow(selectedTabIndex = openIndex, modifier = modifier) {
        SourceTab(
            source = null,
            name = stringResource(R.string.all),
            detail = counts.sum().let { pluralStringResource(R.plurals.patch_count, it, it.toString()) },
            selected = openIndex == 0,
            onClick = { pagerState.open(0) }
        )
        matchedSections.forEachIndexed { index, [section, _] ->
            SourceTab(
                source = sources[section.key],
                name = section.title,
                detail = pluralStringResource(R.plurals.patch_count, counts[index], counts[index].toString()),
                selected = openIndex == index + 1,
                onClick = { pagerState.open(index + 1) },
                universalOnly = section.patches.all { it.isUniversal }
            )
        }
    }
}

/**
 * The patches of [shownSections], block by block under what [header] puts at the top.
 *
 * @param isFiltering Whether the list is narrowed far enough that a fold would only hide results.
 * @param showSectionVersions Whether each block names its app's versions, where the dialog does not.
 */
@Composable
private fun PatchListRows(
    state: PatchListRowState,
    listState: LazyListState,
    shownSections: List<MatchedSection>,
    commonTargets: Map<String, CompatiblePackage?>,
    isFiltering: Boolean,
    showSectionHeaders: Boolean,
    showSectionVersions: Boolean,
    onExpertBadgeClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    pinnedFirstRow: Boolean = false,
    showIndicators: Boolean = true,
    header: LazyListScope.() -> Unit
) {
    val folds = state.groups.folds
    DialogLazyList(
        modifier = modifier,
        state = listState,
        verticalArrangement = Arrangement.spacedBy(Defaults.ItemSpacing),
        pinnedFirstRow = pinnedFirstRow,
        showIndicators = showIndicators
    ) {
        header()

        if (shownSections.isEmpty()) {
            item(key = "empty_state") {
                PatchesListEmptyState(modifier = Modifier.animatedListItem(this))
            }
        }

        shownSections.forEach { [section, groups] ->
            val isFolded = !isFiltering && section.key in state.foldedKeys
            val target = commonTargets[section.key]
            val targetVersions = target?.versions.orEmpty().toList()

            if (showSectionHeaders) {
                item(key = "section_${section.key}") {
                    var versionsExpanded by rememberSaveable(state.saveStateKey, section.key) {
                        mutableStateOf(false)
                    }
                    PatchGroupHeader(
                        title = section.title,
                        count = groups.sumOf { it.items.size },
                        isExpanded = !isFolded,
                        onToggle = if (isFiltering) null else ({ state.toggle(section.key) }),
                        leading = { section.icon(Modifier.size(24.dp)) },
                        accentColor = section.accentColor,
                        badges = if (showSectionVersions && targetVersions.isNotEmpty()) {
                            {
                                VersionBadges(
                                    versions = targetVersions,
                                    experimental = target?.experimentalVersions.orEmpty(),
                                    expanded = versionsExpanded,
                                    onToggle = { versionsExpanded = !versionsExpanded }
                                )
                            }
                        } else null,
                        modifier = Modifier.animatedListItem(this)
                    )
                }
            }

            if (!isFolded) {
                patchGroupRows(
                    sectionKey = section.key,
                    groups = groups,
                    key = { [index, _]: IndexedValue<PatchInfo> -> "${section.key}:$index" },
                    isFiltering = isFiltering,
                    folds = folds,
                    onToggle = { group -> state.groups.toggle(section.key, group) },
                    accentColor = section.accentColor
                ) { [_, patch] ->
                    PatchItemCard(
                        patch = patch,
                        saveStateKey = "${state.saveStateKey}:${section.key}",
                        packageName = section.packageName,
                        commonVersions = target?.versions,
                        onExpertBadgeClick = onExpertBadgeClick,
                        accentColor = section.accentColor,
                        modifier = Modifier.animatedListItem(this)
                    )
                }
            }
        }
    }
}

/**
 * Footer of a patch list dialog: translating the descriptions beside the close button, where the
 * app language has a translation to offer.
 */
@Composable
private fun PatchListFooter(onClose: () -> Unit) {
    AppDialogActions(
        // A row lays its actions out from the right, so the close button ends up there
        actions = listOfNotNull(
            DialogAction(
                text = stringResource(R.string.close),
                onClick = onClose,
                emphasis = DialogActionEmphasis.Outlined
            ),
            translateAction()
        )
    )
}

/** Sheet picking one block of the list to show alone, in the order the list has them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SectionFilterSheet(
    sections: List<PatchListSection>,
    selectedKey: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    AppBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            PanelHeader(title = { PanelTitle(text = stringResource(R.string.filter)) })
            val scrollState = rememberScrollState()
            Box(Modifier.fillMaxWidth()) {
                FlowRow(
                    modifier = Modifier
                        .verticalScrollFade(scrollState)
                        .verticalScroll(scrollState)
                        .padding(start = Defaults.ContentPadding, end = Defaults.ContentPadding, bottom = Defaults.ContentPadding),
                    horizontalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall)
                ) {
                    AppFilterChip(
                        selected = selectedKey == null,
                        onClick = { onSelect(null) },
                        label = stringResource(R.string.all),
                        selectedIcon = Icons.Outlined.DoneAll
                    )
                    sections.forEach { section ->
                        val isSelected = section.key == selectedKey
                        AppFilterChip(
                            selected = isSelected,
                            onClick = { onSelect(if (isSelected) null else section.key) },
                            label = section.title
                        )
                    }
                }

                ListScrollbar(scrollState = scrollState)
            }
        }
    }
}

/**
 * One patch of a patch list: its name, description and what sets it apart from the rest of its
 * block. Versions show only where they differ from [commonVersions], which the block states once,
 * and the options fold out from a badge naming how many there are.
 *
 * @param packageName App the block lists the patch under, whose versions the card compares.
 */
@Composable
internal fun PatchItemCard(
    patch: PatchInfo,
    saveStateKey: String,
    packageName: String?,
    commonVersions: Set<String>?,
    modifier: Modifier = Modifier,
    onExpertBadgeClick: (() -> Unit)? = null,
    accentColor: Color? = null
) {
    var expandVersions by rememberSaveable(saveStateKey, patch.name, "versions") {
        mutableStateOf(false)
    }
    var expandOptions by rememberSaveable(saveStateKey, patch.name, "options") {
        mutableStateOf(false)
    }

    val options = patch.options.orEmpty()
    val compatible = patch.compatiblePackages?.firstOrNull { it.packageName == packageName }
    // A universal patch has none, and most others share the versions their block names above them
    val versions = compatible?.versions.orEmpty().takeIf { it != commonVersions }.orEmpty().toList()
    val isExpertOnly = !patch.include && onExpertBadgeClick != null

    val cardColor = cardFill()
    // A card without a color of its own still wears the dialog's on its badges
    val badgeAccent = accentColor ?: LocalAccent.current

    SettingsItemCard(
        onClick = if (options.isNotEmpty()) {
            { expandOptions = !expandOptions }
        } else null,
        foldsOnClick = true,
        modifier = modifier,
        showBorder = true,
        borderColor = appAccentBorder(accentColor),
        color = cardColor
    ) {
        // The badges on the card take the app's color, as its edge does
        ProvideCardAccent(badgeAccent, cardColor) {
            Column(
                modifier = Modifier.padding(Defaults.ContentPadding),
                verticalArrangement = Arrangement.spacedBy(Defaults.ItemSpacing)
            ) {
                PatchCardText(name = patch.displayName, description = patch.description)

                if (versions.isNotEmpty() || options.isNotEmpty() || isExpertOnly) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall),
                        verticalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall)
                    ) {
                        VersionBadges(
                            versions = versions,
                            experimental = compatible?.experimentalVersions.orEmpty(),
                            expanded = expandVersions,
                            onToggle = { expandVersions = !expandVersions }
                        )

                        if (options.isNotEmpty()) {
                            AppAccentBadge(
                                text = pluralStringResource(R.plurals.option_count, options.size, options.size.toString()),
                                icon = if (expandOptions) Icons.Outlined.ExpandLess else Icons.Outlined.Tune,
                                onClick = { expandOptions = !expandOptions }
                            )
                        }

                        // Shown only for patches that are disabled by default
                        if (isExpertOnly) {
                            StatusBadge(
                                text = stringResource(R.string.sources_patch_expert_badge),
                                icon = Icons.Outlined.Lock,
                                tone = SemanticTone.Warning,
                                onClick = onExpertBadgeClick
                            )
                        }
                    }
                }

                if (options.isNotEmpty()) {
                    AnimatedVisibility(
                        visible = expandOptions,
                        enter = Animations.expandFadeEnter,
                        exit = Animations.shrinkFadeExit
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall)) {
                            options.forEach { option ->
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(Defaults.CompactCornerRadius),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                ) {
                                    Column(
                                        modifier = Modifier.padding(Defaults.ItemSpacing),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = option.title,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = dialogTextColor()
                                        )
                                        Text(
                                            text = rememberTranslated(option.description),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = dialogSecondaryTextColor()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The versions an app is patched at: the first, then the rest behind a badge that folds them out,
 * one after another. Emitted into the caller's row, so a card keeps its other badges beside them.
 * They wear the color of the header, block or card they belong to, see [LocalAccent].
 */
@Composable
private fun VersionBadges(
    versions: List<String>,
    experimental: Set<String>,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val accentColor = LocalAccent.current
    versions.forEachIndexed { index, version ->
        // The first version stands from the start, and only the ones folding out animate
        FoldingBadge(visible = index == 0 || expanded, order = index - 1) {
            PatchVersionBadge(version = version, isExperimental = version in experimental, accentColor = accentColor)
        }
    }
    if (versions.size > 1) {
        AppAccentBadge(
            text = if (expanded) stringResource(R.string.less) else "+${versions.size - 1}",
            accentColor = accentColor,
            onClick = onToggle
        )
    }
}

/**
 * A badge that folds out [order] steps after the first of a run. Shown as it stands on first
 * composition, so opening a list plays nothing.
 */
@Composable
private fun FoldingBadge(
    visible: Boolean,
    order: Int,
    content: @Composable () -> Unit
) {
    val state = remember { MutableTransitionState(visible) }
    state.targetState = visible

    val enter = remember(order) { Animations.chipEnterStaggered(order) }
    // Gone at once: a badge fading out would hold its place, and the toggle after the run would
    // sit at the end of the row until it let go, then jump back to the first one
    AnimatedVisibility(visibleState = state, enter = enter, exit = ExitTransition.None) {
        content()
    }
}

/**
 * One version a patch declares support for, tagged the way every version list tags it.
 *
 * @param accentColor Color of the header or block the badge belongs to, which a plain version takes
 *   on as the app details' chips do. An experimental one keeps its warning.
 */
@Composable
private fun PatchVersionBadge(
    version: String,
    isExperimental: Boolean,
    accentColor: Color? = null
) {
    AppAccentBadge(
        text = version,
        accentColor = accentColor.takeUnless { isExperimental },
        icon = if (isExperimental) VersionTag.Experimental.icon else Icons.Outlined.Code,
        tone = if (isExperimental) VersionTag.Experimental.tone else SemanticTone.Neutral
    )
}

/**
 * What most of [patches] target on [packageName]: the compatibility entry they share, or null
 * where they name no versions, as universal patches do.
 */
private fun commonTargetOf(patches: List<PatchInfo>, packageName: String?): CompatiblePackage? {
    if (packageName == null) return null
    return patches
        .mapNotNull { patch -> patch.compatiblePackages?.firstOrNull { it.packageName == packageName } }
        .filter { !it.versions.isNullOrEmpty() }
        .groupBy { it.versions }
        .maxByOrNull { [_, entries] -> entries.size }
        ?.value
        ?.first()
}
