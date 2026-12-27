/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.home

import androidx.compose.material3.TextButton

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.morphe.manager.R
import app.morphe.manager.domain.bundles.BundleSourceType
import app.morphe.manager.domain.bundles.PatchBundleSource
import app.morphe.manager.domain.bundles.PatchBundleSource.Extensions.sourceType
import app.morphe.manager.domain.bundles.PatchBundleSource.Extensions.usesPrerelease
import app.morphe.manager.domain.bundles.RemotePatchBundle
import app.morphe.manager.domain.bundles.recommended
import app.morphe.manager.domain.bundles.offered
import app.morphe.manager.domain.bundles.installableOnDevice
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.patcher.patch.PatchInfo
import app.morphe.manager.patcher.patch.customPatchCount as countCustomPatches
import app.morphe.manager.ui.model.HomeAppItem
import app.morphe.manager.ui.screen.patcher.UnusableOptionPathsDialog
import app.morphe.manager.ui.screen.shared.*
import app.morphe.manager.ui.theme.AppCardColorDefaults
import app.morphe.manager.ui.theme.downloadColor
import app.morphe.manager.ui.viewmodel.HomeViewModel
import app.morphe.manager.ui.viewmodel.InstalledAppInfoViewModel
import app.morphe.manager.util.*
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.net.URI

/**
 * Container for all home screen dialogs.
 */
@Composable
fun HomeDialogs(
    homeViewModel: HomeViewModel,
    storagePickerLauncher: () -> Unit,
    openBundlePicker: () -> Unit,
    patchesItem: MutableState<HomeAppItem?>,
    globalOnboardingState: GlobalOnboardingState? = null
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Kept outside the dialog so the picker state survives the download dialog's exit animation
    val openApkDownloadHelper = rememberApkDownloadHelperAction(
        host = homeViewModel.patchFlow,
        enabled = homeViewModel.patchFlow.showDownloadInstructionsDialog
    )

    // APK selection processing overlay - blocks interaction while APK is loaded/validated in background
    Overlay(visible = homeViewModel.patchFlow.processingApkSelection) {
        PulsingLogoWithCaption(caption = stringResource(R.string.processing_apk))
    }

    if (homeViewModel.patchFlow.showDownloadVersionDialog) {
        homeViewModel.patchFlow.pendingPackageName?.let { packageName ->
            val targets = homeViewModel.patchFlow.pendingCompatibleVersions.offered()
                .filter { it.installableOnDevice() && it.target.version != null }
                .filter { homeViewModel.patchFlow.pendingSelectedBundleUid == null || it.bundleUid == homeViewModel.patchFlow.pendingSelectedBundleUid }
            val patches = homeViewModel.getPatchesForPackage(packageName)
                .filterKeys { homeViewModel.patchFlow.pendingSelectedBundleUid == null || it == homeViewModel.patchFlow.pendingSelectedBundleUid }
            OriginalApkVersionDialog(
                packageName = packageName,
                appName = homeViewModel.patchFlow.pendingAppName ?: packageName,
                targets = targets,
                patches = patches,
                sourceName = { homeViewModel.getBundleDisplayName(it) },
                initial = homeViewModel.patchFlow.pendingSelectedDownloadVersion,
                onSelect = homeViewModel.patchFlow::confirmDownloadVersion,
                onDismiss = homeViewModel.patchFlow::dismissDownloadVersionDialog
            )
        }
    }

    // Dialog 1: APK availability
    AnimatedVisibility(
        visible = homeViewModel.patchFlow.showApkAvailabilityDialog &&
                homeViewModel.patchFlow.pendingPackageName != null &&
                homeViewModel.patchFlow.pendingAppName != null,
        enter = Animations.fadeIn,
        exit = Animations.fadeOut(if (homeViewModel.patchFlow.showDownloadInstructionsDialog) 0 else Defaults.ANIMATION_DURATION)
    ) {
        val appName = homeViewModel.patchFlow.pendingAppName ?: return@AnimatedVisibility
        // Remembered so the color holds through the exit animation, as the download dialog's does
        val packageName = remember { homeViewModel.patchFlow.pendingPackageName }
        val recommendedVersion = homeViewModel.patchFlow.pendingRecommendedVersion
        val compatibleVersions = homeViewModel.patchFlow.pendingCompatibleVersions
        val selectedDownloadVersion = homeViewModel.patchFlow.pendingSelectedDownloadVersion
        val usingMountInstall = homeViewModel.patchFlow.usingMountInstall
        val isExpertMode = homeViewModel.prefs.useExpertMode.getBlocking()
        val savedApkInfo = homeViewModel.patchFlow.pendingSavedApkInfo
        val installedApkInfo = homeViewModel.patchFlow.pendingInstalledApkInfo
        val installedAppVersion = homeViewModel.patchFlow.pendingInstalledAppVersion
        val stockAppInstalled = homeViewModel.patchFlow.pendingStockAppInstalled == true

        ApkAvailabilityDialog(
            appName = appName,
            packageName = packageName,
            recommendedVersion = recommendedVersion,
            compatibleVersions = compatibleVersions,
            selectedDownloadVersion = selectedDownloadVersion,
            onVersionSelect = homeViewModel.patchFlow::selectDownloadVersion,
            selectedSourceUid = homeViewModel.patchFlow.selectedDownloadSourceUid,
            usingMountInstall = usingMountInstall,
            stockAppInstalled = stockAppInstalled,
            isExpertMode = isExpertMode,
            savedApkInfo = savedApkInfo,
            installedApkInfo = installedApkInfo,
            installedAppVersion = installedAppVersion,
            onDismiss = {
                homeViewModel.patchFlow.showApkAvailabilityDialog = false
                homeViewModel.patchFlow.cleanupPendingData()
            },
            onHaveApk = {
                homeViewModel.patchFlow.showApkAvailabilityDialog = false
                storagePickerLauncher()
            },
            onNeedApk = homeViewModel.patchFlow::beginNativeApkDownload,
            onUseSaved = {
                homeViewModel.patchFlow.handleSavedApkSelection()
            },
            onUseInstalled = {
                homeViewModel.patchFlow.handleInstalledApkSelection()
            }
        )
    }

    // Dialog 2: Download instructions
    AnimatedVisibility(
        visible = homeViewModel.patchFlow.showDownloadInstructionsDialog &&
                homeViewModel.patchFlow.pendingPackageName != null &&
                homeViewModel.patchFlow.pendingAppName != null,
        enter = Animations.overlayEnter,
        exit = Animations.fadeOut(if (homeViewModel.patchFlow.showFilePickerPromptDialog) 0 else Defaults.ANIMATION_DURATION)
    ) {
        val usingMountInstall = homeViewModel.patchFlow.usingMountInstall
        // Remember packageName to prevent color flickering during exit animation
        val packageName = remember { homeViewModel.patchFlow.pendingPackageName }
        // Remembered for the same reason, since the pending data is cleared as the dialog leaves
        val appName = remember { homeViewModel.patchFlow.pendingAppName.orEmpty() }
        // Settled in dialog 1 and remembered for the same reason, so the steps stay put on the way out
        val requestedVersion = remember {
            (homeViewModel.patchFlow.pendingSelectedDownloadVersion ?: homeViewModel.patchFlow.pendingRecommendedVersion)?.version
        }
        val requestedBuildCodes = remember {
            app.morphe.manager.downloaders.downloadBuildCodes(
                homeViewModel.patchFlow.pendingCompatibleVersions.offered().filter { it.installableOnDevice() },
                requestedVersion, homeViewModel.patchFlow.selectedDownloadSourceUid)
        }

        // Resolve download button color: bundle declared → default
        val bundleMetadata by homeViewModel.bundleAppMetadataFlow.collectAsStateWithLifecycle()
        val downloadColor = remember(packageName, bundleMetadata) {
            bundleMetadata[packageName ?: ""]?.downloadColor
                ?: AppCardColorDefaults.defaultDownloadColor
        }
        // True when the patch bundle explicitly requires a split archive (APKM/APKS/XAPK).
        // In that case the APKMirror button label becomes "DOWNLOAD APK BUNDLE" to match the site.
        val isApkBundle = remember(packageName, bundleMetadata) {
            bundleMetadata[packageName ?: ""]?.apkFileType?.isApk == false
        }

        DownloadInstructionsDialog(
            appName = appName,
            packageName = packageName,
            downloadUrl = homeViewModel.patchFlow.resolvedDownloadUrl,
            requestedVersion = requestedVersion,
            requestedBuildCodes = requestedBuildCodes,
            usingMountInstall = usingMountInstall,
            stockAppInstalled = homeViewModel.patchFlow.pendingStockAppInstalled == true,
            downloadColor = downloadColor,
            isApkBundle = isApkBundle,
            onDismiss = {
                homeViewModel.patchFlow.showDownloadInstructionsDialog = false
                homeViewModel.patchFlow.cleanupPendingData()
            },
            onOpenApkDownloadHelper = openApkDownloadHelper,
            onApkReceived = homeViewModel.patchFlow::onHelperApkReceived,
            onChooseApk = homeViewModel.patchFlow::chooseOriginalApkManually,
            onContinue = homeViewModel.patchFlow::handleDownloadInstructionsContinue
        )
    }

    // Dialog 3: File picker prompt
    AnimatedVisibility(
        visible = homeViewModel.patchFlow.showFilePickerPromptDialog && homeViewModel.patchFlow.pendingAppName != null,
        enter = Animations.overlayEnter,
        exit = Animations.overlayExit
    ) {
        val appName = homeViewModel.patchFlow.pendingAppName ?: return@AnimatedVisibility
        val packageName = remember { homeViewModel.patchFlow.pendingPackageName }
        val isOtherApps = packageName == null

        FilePickerPromptDialog(
            appName = appName,
            packageName = packageName,
            isOtherApps = isOtherApps,
            isLoadingInstalledApps = homeViewModel.patchFlow.loadingInstalledApps,
            onDismiss = {
                homeViewModel.patchFlow.showFilePickerPromptDialog = false
                homeViewModel.patchFlow.cleanupPendingData()
            },
            onOpenFilePicker = {
                homeViewModel.patchFlow.showFilePickerPromptDialog = false
                storagePickerLauncher()
            },
            onUseInstalledApp = if (isOtherApps) {
                { homeViewModel.patchFlow.loadInstalledAppsForPicker() }
            } else null
        )
    }

    // Dialog 3.5: Installed app picker (universal patches)
    AnimatedVisibility(
        visible = homeViewModel.patchFlow.showInstalledAppPickerDialog,
        enter = Animations.overlayEnter,
        exit = Animations.overlayExit
    ) {
        InstalledAppPickerDialog(
            items = homeViewModel.patchFlow.installedAppsForPicker,
            isLoading = homeViewModel.patchFlow.loadingInstalledApps,
            onDismiss = {
                homeViewModel.patchFlow.showInstalledAppPickerDialog = false
                homeViewModel.patchFlow.cleanupPendingData()
            },
            onSelect = { homeViewModel.patchFlow.handleInstalledAppPickerSelection(it) }
        )
    }

    // Unsupported version dialog
    AnimatedVisibility(
        visible = homeViewModel.patchFlow.showUnsupportedVersionDialog != null,
        enter = Animations.overlayEnter,
        exit = Animations.overlayExit
    ) {
        val dialogState = homeViewModel.patchFlow.showUnsupportedVersionDialog ?: return@AnimatedVisibility
        val isExpertMode = homeViewModel.prefs.useExpertMode.getBlocking()

        UnsupportedVersionWarningDialog(
            packageName = dialogState.packageName,
            version = dialogState.version,
            versionCode = dialogState.versionCode,
            recommendedVersion = dialogState.recommendedVersion?.version,
            allCompatibleVersions = dialogState.compatibleVersionNames,
            versionDescriptions = dialogState.compatibleVersionDescriptions,
            compatibleVersionCodes = dialogState.compatibleVersionCodes,
            experimentalVersions = homeViewModel.getExperimentalVersionsForPackage(dialogState.packageName),
            isExperimental = dialogState.isExperimental,
            isExpertMode = isExpertMode,
            onDismiss = { homeViewModel.patchFlow.dismissUnsupportedVersionDialog() },
            onProceed = { homeViewModel.patchFlow.proceedWithUnsupportedVersion() }
        )
    }

    // Experimental version warning dialog
    AnimatedVisibility(
        visible = homeViewModel.patchFlow.showExperimentalVersionDialog != null,
        enter = Animations.overlayEnter,
        exit = Animations.overlayExit
    ) {
        val dialogState = homeViewModel.patchFlow.showExperimentalVersionDialog ?: return@AnimatedVisibility

        ExperimentalVersionWarningDialog(
            appName = homeViewModel.patchFlow.appNameFor(dialogState.packageName),
            packageName = dialogState.packageName,
            onDismiss = { homeViewModel.patchFlow.dismissExperimentalVersionDialog() },
            onProceed = { homeViewModel.patchFlow.proceedWithExperimentalVersion() }
        )
    }

    // Wrong package dialog
    AnimatedVisibility(
        visible = homeViewModel.patchFlow.showWrongPackageDialog != null,
        enter = Animations.overlayEnter,
        exit = Animations.overlayExit
    ) {
        val dialogState = homeViewModel.patchFlow.showWrongPackageDialog ?: return@AnimatedVisibility

        WrongPackageDialog(
            expectedPackage = dialogState.expectedPackage,
            actualPackage = dialogState.actualPackage,
            onDismiss = { homeViewModel.patchFlow.dismissWrongPackageDialog() }
        )
    }

    // No compatible versions dialog - shown when every declared version requires a higher SDK
    AnimatedVisibility(
        visible = homeViewModel.patchFlow.showNoCompatibleVersionsDialog != null,
        enter = Animations.overlayEnter,
        exit = Animations.overlayExit
    ) {
        val packageName = homeViewModel.patchFlow.showNoCompatibleVersionsDialog ?: return@AnimatedVisibility
        val appName = homeViewModel.patchFlow.appNameFor(packageName)
        NoCompatibleVersionsDialog(
            appName = appName,
            packageName = packageName,
            onDismiss = { homeViewModel.patchFlow.showNoCompatibleVersionsDialog = null }
        )
    }

    // Split APK Warning Dialog - shown when user picks a split APK for an app that prefers full APK
    if (homeViewModel.patchFlow.showSplitApkWarningDialog) {
        ApkFileWarningDialog(
            packageName = homeViewModel.patchFlow.pendingPackageName,
            title = stringResource(R.string.home_split_apk_warning_title),
            message = stringResource(R.string.home_split_apk_warning_message),
            onProceed = { homeViewModel.patchFlow.proceedWithSplitApk() },
            onPickAnother = {
                homeViewModel.patchFlow.prepareReplacementApk()
                storagePickerLauncher()
            },
            onDismiss = { homeViewModel.patchFlow.dismissSplitApkWarning() }
        )
    }

    // Shown when the APK carries native code only for ABIs the device cannot run
    homeViewModel.patchFlow.foreignAbiWarning?.let { warning ->
        ApkFileWarningDialog(
            packageName = warning.packageName,
            title = stringResource(R.string.home_foreign_abi_warning_title),
            message = stringResource(
                R.string.home_foreign_abi_warning_message,
                warning.apkAbis.joinToString(),
                warning.deviceAbis.joinToString()
            ),
            onProceed = { homeViewModel.patchFlow.proceedWithForeignAbi() },
            onPickAnother = {
                homeViewModel.patchFlow.prepareReplacementApk()
                storagePickerLauncher()
            },
            onDismiss = { homeViewModel.patchFlow.dismissForeignAbiWarning() }
        )
    }

    // Invalid Signature Dialog - shown when the APK is not signed by the expected certificate
    homeViewModel.patchFlow.showInvalidSignatureDialog?.let { dialogState ->
        InvalidSignatureDialog(
            appName = dialogState.appName,
            packageName = homeViewModel.patchFlow.pendingPackageName,
            onPickAnother = {
                homeViewModel.patchFlow.prepareReplacementApk()
                storagePickerLauncher()
            },
            onProceed = { homeViewModel.patchFlow.proceedIgnoringSignature() },
            onDismiss = { homeViewModel.patchFlow.dismissInvalidSignatureDialog() }
        )
    }

    // Metered Data dialog
    if (homeViewModel.patchFlow.showMeteredPatchingDialog) {
        MeteredPatchingDialog(
            packageName = homeViewModel.patchFlow.pendingPackageName,
            onDismiss = { homeViewModel.patchFlow.dismissMeteredPatchingDialog() },
            onRefreshAndPatch = { homeViewModel.patchFlow.refreshBundlesAndContinuePatching() },
            onPatchAnyway = { homeViewModel.patchFlow.dismissMeteredPatchingDialogAndProceed() }
        )
    }

    // Low Disk Space warning dialog
    if (homeViewModel.patchFlow.showLowDiskSpaceDialog) {
        LowDiskSpaceDialog(
            packageName = homeViewModel.patchFlow.pendingPackageName,
            freeBytes = homeViewModel.patchFlow.lowDiskSpaceFreeBytes,
            thresholdBytes = homeViewModel.patchFlow.lowDiskSpaceThresholdBytes,
            onDismiss = { homeViewModel.patchFlow.dismissLowDiskSpaceDialog() },
            onPatchAnyway = { homeViewModel.patchFlow.dismissLowDiskSpaceDialogAndProceed() }
        )
    }

    // Installed App Info Dialog
    homeViewModel.showInstalledAppInfoDialog?.let { packageName ->
        key(packageName, homeViewModel.installedAppDialogToken) {
            val installedAppInfoViewModel: InstalledAppInfoViewModel = koinViewModel(
                key = "${packageName}_${homeViewModel.installedAppDialogToken}",
                parameters = { parametersOf(packageName) }
            )
            InstalledAppInfoDialog(
                packageName = packageName,
                onDismiss = homeViewModel::dismissInstalledAppInfo,
                onTriggerPatchFlow = { originalPackageName, repatchedPackageName ->
                    homeViewModel.patchFlow.showPatchDialog(
                        packageName = originalPackageName,
                        repatchedPackageName = repatchedPackageName
                    )
                },
                homeViewModel = homeViewModel,
                viewModel = installedAppInfoViewModel
            )
        }
    }

    // Simple mode bundle selection dialog - shown when 2+ bundles have patches for the same app
    if (homeViewModel.patchFlow.showSimpleBundleSelectDialog) {
        val candidates = homeViewModel.patchFlow.simpleBundleSelectCandidates
        val versionsBySource = homeViewModel.patchFlow.pendingPackageName
            ?.let { homeViewModel.patchFlow.compatibleVersions[it] }
            .orEmpty()
            .groupBy { it.bundleUid }
        SimpleBundleSelectDialog(
            packageName = homeViewModel.patchFlow.pendingPackageName,
            candidates = candidates.map { [bundle, patches] ->
                val source = homeViewModel.getPatchSource(bundle.uid)
                SimpleBundleCandidate(
                    uid = bundle.uid,
                    displayTitle = source?.displayTitle
                        ?: homeViewModel.getBundleDisplayName(bundle.uid)
                        ?: bundle.name,
                    patchCount = patches.size,
                    customPatchCount = countCustomPatches(bundle.patches,
                        homeViewModel.patchFlow.pendingPackageName.orEmpty(),
                        versionsBySource[bundle.uid].orEmpty().recommended()?.version),
                    recommendedVersion = versionsBySource[bundle.uid].orEmpty().recommended()?.version,
                    patchVersion = source?.version ?: bundle.version,
                    sourceType = source?.sourceType
                )
            },
            onSelect = { uid, rememberChoice ->
                homeViewModel.patchFlow.proceedWithSelectedBundle(uid, rememberChoice)
            },
            onDismiss = { homeViewModel.patchFlow.dismissSimpleBundleSelectDialog() },
            canRemember = true
        )
    }

    // Expert Mode Dialog
    if (homeViewModel.patchFlow.showExpertModeDialog) {
        // The dialogs raised over the selection wear the app's color, as the selection does
        ProvideAccent(rememberAppColor(homeViewModel.patchFlow.selection.app?.packageName)) {
            ExpertModeDialog(
                configurationKey = homeViewModel.patchFlow.selection.configurationKey,
                packageName = homeViewModel.patchFlow.selection.app?.packageName.orEmpty(),
                appName = homeViewModel.patchFlow.selection.app?.packageName?.let(homeViewModel.patchFlow::appNameFor),
                apkVersion = homeViewModel.patchFlow.selection.app?.version,
                apkVersionCode = homeViewModel.patchFlow.selection.app?.versionCode,
                hiddenSources = homeViewModel.patchFlow.selection.mutedSources,
                globalHiddenSources = homeViewModel.patchFlow.selection.globalHiddenSources,
                onSourceVisibilityChange = homeViewModel.patchFlow.selection::setSourceHidden,
                onAllowUnsupported = homeViewModel.patchFlow.selection::allowUnsupported,
                appIcon = homeViewModel.patchFlow.expertModeAppIcon,
                selection = ExpertPatchSelection(
                    allPatchesInfo = homeViewModel.patchFlow.selection.allPatchesInfo,
                    failureContext = homeViewModel.patchFlow.selection.failureContext,
                    defaultsReachOtherVersions = homeViewModel.patchFlow.selection.defaultsReachOtherVersions,
                    options = homeViewModel.patchFlow.selection.options,
                    totalSelectedCount = homeViewModel.patchFlow.selection.totalSelectedCount,
                    newPatches = homeViewModel.patchFlow.selection.newPatches,
                    savedPatches = homeViewModel.patchFlow.selection.savedPatches,
                    lockStateOf = homeViewModel.patchFlow.selection::lockState,
                    holdsUniversalPatches = homeViewModel.patchFlow.selection::selectAllHoldsUniversal,
                    removedPatches = homeViewModel.patchFlow.selection.removedPatches
                ),
                hasMultipleBundles = homeViewModel.patchFlow.selection.hasMultipleBundles,
                patchActions = ExpertPatchActions(
                    onPatchToggle = homeViewModel.patchFlow.selection::toggle,
                    onSelectAll = homeViewModel.patchFlow.selection::selectAll,
                    onDeselectAll = homeViewModel.patchFlow.selection::deselectAll,
                    onResetToDefault = homeViewModel.patchFlow.selection::resetToDefault,
                    onRestoreSaved = homeViewModel.patchFlow.selection::restoreSaved,
                    onCopyFromBundle = homeViewModel.patchFlow.selection::openCopy,
                    onOptionChange = homeViewModel.patchFlow.selection::updateOption,
                    onResetOptions = homeViewModel.patchFlow.selection::resetOptions,
                    onApplySet = homeViewModel.patchFlow.selection::applySet
                ),
                usesPrerelease = { homeViewModel.getPatchSource(it)?.usesPrerelease == true },
                onDismiss = homeViewModel.patchFlow::cleanupExpertModeData,
                onProceed = homeViewModel.patchFlow::proceedExpertMode
            )

            // Raised over the selection, so closing it puts the user back in the dialog with the
            // offending option still there rather than dropping them out of the flow entirely
            homeViewModel.patchFlow.selection.unreadablePaths.takeIf { it.isNotEmpty() }?.let { failures ->
                UnusableOptionPathsDialog(
                    failures = failures,
                    onRetryAfterPermission = { homeViewModel.patchFlow.proceedExpertMode() },
                    onClearPaths = { homeViewModel.patchFlow.clearExpertModeUnreadablePaths() },
                    onDismiss = { homeViewModel.patchFlow.selection.dismissUnreadablePaths() }
                )
            }

            homeViewModel.patchFlow.selection.copy.targetBundleUid?.let { targetUid ->
                val selectedApp = homeViewModel.patchFlow.selection.app ?: return@let
                val targetBundle = homeViewModel.patchFlow.selection.bundles.firstOrNull { it.uid == targetUid }
                    ?: return@let
                val appDisplayName = targetBundle.displayName ?: selectedApp.packageName
                CopySelectionFromBundleDialog(
                    target = CopySelectionTarget(
                        packageName = selectedApp.packageName,
                        bundleUid = targetUid,
                        bundleName = targetBundle.name,
                        appDisplayName = appDisplayName
                    ),
                    candidates = homeViewModel.patchFlow.selection.copy.candidates,
                    onConfirm = { homeViewModel.patchFlow.selection.applyCopy(it) },
                    onDismiss = { homeViewModel.patchFlow.selection.copy.close() }
                )
            }
        }
    }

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

    // The list an alert opened the sheet on lasts the one visit
    LaunchedEffect(homeViewModel.showBundleManagementSheet) {
        if (!homeViewModel.showBundleManagementSheet) homeViewModel.stopShowingSourceIssues()
    }

    // Bundle management sheet
    if (homeViewModel.showBundleManagementSheet) {
        androidx.compose.ui.window.Dialog(
            onDismissRequest = { homeViewModel.showBundleManagementSheet = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                MessageHost {
                Column {
                    TextButton(onClick = { homeViewModel.showBundleManagementSheet = false }) {
                        Text(stringResource(android.R.string.cancel))
                    }
                    val sourcesPageState = app.morphe.manager.ui.screen.sources.rememberSourcesPageState()
                    // A blocking home alert opens the sheet on the sources needing attention
                    LaunchedEffect(homeViewModel.showSourceIssues) {
                        if (homeViewModel.showSourceIssues) sourcesPageState.showIssues()
                        else sourcesPageState.stopShowingIssues()
                    }
                    app.morphe.manager.ui.screen.sources.SourcesPage(
                        homeViewModel = homeViewModel, bottomBarHeight = 0.dp,
                        state = sourcesPageState,
                        onboardingState = globalOnboardingState
                    )
                }
                }
            }
        }
    }

    // Add bundle dialog
    if (homeViewModel.showAddSourceDialog) {
        AddSourceDialog(
            onDismiss = {
                homeViewModel.showAddSourceDialog = false
                homeViewModel.clearPickedBundles()
            },
            onRemoteSubmit = { urls, chooseApps ->
                homeViewModel.showAddSourceDialog = false
                homeViewModel.showBundleManagementSheet = false
                homeViewModel.createRemoteSources(urls, chooseApps)
            },
            onLocalSubmit = { chooseApps ->
                homeViewModel.showAddSourceDialog = false
                homeViewModel.showBundleManagementSheet = false
                homeViewModel.importPickedBundles(chooseApps)
            },
            onLocalPick = openBundlePicker,
            onLocalRemove = homeViewModel::unpickBundle,
            localFiles = homeViewModel.pickedBundleImports,
            onCheckUrl = homeViewModel.patchBundleRepository::checkRemoteUrl
        )
    }

    // Deep link: Add bundle confirmation dialog
    homeViewModel.deepLinkPendingBundle?.let { bundle ->
        DeepLinkAddSourceDialog(
            url = bundle.url,
            name = bundle.name,
            onConfirm = { chooseApps -> homeViewModel.confirmDeepLinkBundle(chooseApps) },
            onDismiss = { homeViewModel.dismissDeepLinkBundle() }
        )
    }

    // .mpp file opened from file manager: Add bundle confirmation dialog
    homeViewModel.pendingMppUri?.let {
        MppImportDialog(
            manifest = homeViewModel.pendingMppManifest,
            fileName = homeViewModel.pendingMppFileName,
            check = homeViewModel.pendingMppCheck,
            onConfirm = { chooseApps -> homeViewModel.confirmMppImport(chooseApps) },
            onDismiss = { homeViewModel.dismissMppImport() }
        )
    }

    // App list of a source just added with "Choose apps" on
    homeViewModel.sourceAppsDialogUid?.let { uid ->
        val sources by homeViewModel.patchBundleRepository.sources.collectAsStateWithLifecycle()
        val source = sources.firstOrNull { it.uid == uid }
        if (source != null) {
            SourceAppsDialog(
                onDismissRequest = homeViewModel::dismissSourceApps,
                src = source
            )
        }
    }

    // Rename bundle dialog
    if (homeViewModel.showRenameBundleDialog && homeViewModel.bundleToRename != null) {
        val bundle = homeViewModel.bundleToRename!!
        val duplicateNameError = stringResource(R.string.sources_dialog_duplicate_name_error)
        val missingBundleError = stringResource(R.string.sources_dialog_missing_error)

        RenameBundleDialog(
            initialValue = bundle.displayTitle,
            onDismissRequest = {
                homeViewModel.showRenameBundleDialog = false
                homeViewModel.bundleToRename = null
            },
            onConfirm = { value ->
                scope.launch {
                    val result = homeViewModel.patchBundleRepository.setDisplayName(
                        bundle.uid,
                        value.trim().ifEmpty { null }
                    )
                    when (result) {
                        PatchBundleRepository.DisplayNameUpdateResult.SUCCESS,
                        PatchBundleRepository.DisplayNameUpdateResult.NO_CHANGE -> {
                            homeViewModel.showRenameBundleDialog = false
                            homeViewModel.bundleToRename = null
                        }
                        PatchBundleRepository.DisplayNameUpdateResult.DUPLICATE -> {
                            context.toast(duplicateNameError)
                        }
                        PatchBundleRepository.DisplayNameUpdateResult.NOT_FOUND -> {
                            context.toast(missingBundleError)
                        }
                    }
                }
            }
        )
    }

    // Patches preview dialog (swipe-right on home app card)
    patchesItem.value?.let { item ->
        // Cards without bundle metadata were patched via "Other apps" with universal patches -
        // show what was actually applied instead of an empty "available" list
        val isUniversalOnly = remember(item.packageName) {
            item.installedApp != null &&
                    item.packageName !in homeViewModel.bundleAppMetadataFlow.value
        }
        // Null until the applied patches are read back, which the dialog shows as loading
        // rather than as a list that happens to be empty
        val patchesByBundle: Map<Int, List<PatchInfo>>? = if (isUniversalOnly) {
            produceState<Map<Int, List<PatchInfo>>?>(initialValue = null, item.packageName) {
                value = homeViewModel.getAppliedPatchesForPackage(item.packageName)
            }.value
        } else {
            remember(item.packageName) {
                homeViewModel.getPatchesForPackage(item.packageName)
            }
        }
        val bundleNames = remember(patchesByBundle) {
            patchesByBundle.orEmpty().keys.associateWith { uid ->
                homeViewModel.getBundleDisplayName(uid) ?: uid.toString()
            }
        }
        AppPatchesDialog(
            item = item,
            patchesByBundle = patchesByBundle.orEmpty(),
            bundleNames = bundleNames,
            isLoading = patchesByBundle == null,
            onDismiss = { patchesItem.value = null }
        )
    }
    // Created after the selection dialog so restored confirmations stay above it.
    PatchReleaseAgeDialog(homeViewModel.patchFlow.patchReleaseAgeGate)
}

/**
 * Warning dialog shown before patching starts when the device has less free storage than
 * [thresholdBytes].
 */
@Composable
fun LowDiskSpaceDialog(
    packageName: String?,
    freeBytes: Long,
    thresholdBytes: Long,
    onDismiss: () -> Unit,
    onPatchAnyway: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismiss,
        accentColor = rememberAppColor(packageName),
        title = stringResource(R.string.home_low_disk_space_dialog_title),
        description = stringResource(
            R.string.home_low_disk_space_dialog_message,
            formatGigabytes(freeBytes),
            formatGigabytes(thresholdBytes)
        ),
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.home_dialog_unsupported_version_dialog_proceed),
                onPrimaryClick = onPatchAnyway,
                isPrimaryDestructive = true,
                secondaryText = stringResource(android.R.string.cancel),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPadding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Notice(
                text = stringResource(R.string.home_low_disk_space_dialog_warning),
                tone = SemanticTone.Warning,
                icon = Icons.Outlined.Warning
            )
        }
    }
}

/**
 * Dialog shown when the user tries to patch while there is a pending bundle update
 * that has not been downloaded yet because the device is on a metered (mobile data).
 */
@Composable
fun MeteredPatchingDialog(
    packageName: String?,
    onDismiss: () -> Unit,
    onRefreshAndPatch: () -> Unit,
    onPatchAnyway: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismiss,
        accentColor = rememberAppColor(packageName),
        title = stringResource(R.string.home_outdated_patches_dialog_title),
        description = stringResource(R.string.home_outdated_patches_dialog_message),
        footer = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AppDialogButton(
                    text = stringResource(R.string.home_outdated_patches_dialog_update_and_patch),
                    onClick = onRefreshAndPatch,
                    modifier = Modifier.fillMaxWidth(),
                    icon = Icons.Outlined.SystemUpdateAlt
                )
                AppDialogButtonRow(
                    primaryText = stringResource(R.string.home_dialog_unsupported_version_dialog_proceed),
                    onPrimaryClick = onPatchAnyway,
                    isPrimaryDestructive = true,
                    secondaryText = stringResource(android.R.string.cancel),
                    onSecondaryClick = onDismiss
                )
            }
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPadding),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Notice(
                text = stringResource(R.string.home_outdated_patches_dialog_warning),
                tone = SemanticTone.Warning,
                icon = Icons.Outlined.Warning
            )
        }
    }
}

/**
 * Confirmation dialog shown when the app is opened via a deep link to add a patch bundle.
 * Displays the URL (and optional name) and asks the user to confirm before adding.
 */
@Composable
fun DeepLinkAddSourceDialog(
    url: String,
    name: String?,
    onConfirm: (chooseApps: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var chooseApps by rememberSaveable { mutableStateOf(false) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.deep_link_add_source_title),
        padding = DialogPadding.Compact,
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.add),
                onPrimaryClick = { onConfirm(chooseApps) },
                primaryIcon = Icons.Outlined.Extension,
                secondaryText = stringResource(android.R.string.cancel),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth()
        ) {
            val avatarUrl = remember(url) {
                runCatching {
                    val uri = URI(url)
                    val owner = uri.path.trim('/').split('/').firstOrNull()
                    val isGitLab = uri.host?.contains("gitlab.com", ignoreCase = true) == true
                    if (owner != null) {
                        if (isGitLab) "https://unavatar.io/gitlab/$owner"
                        else "https://github.com/$owner.png"
                    } else null
                }.getOrNull()
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(56.dp)
            ) {
                if (avatarUrl != null) {
                    RemoteAvatar(
                        url = avatarUrl,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        imageVector = Icons.Outlined.Extension,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(12.dp)
                    )
                }
            }

            Text(
                text = stringResource(R.string.deep_link_add_source_message),
                style = MaterialTheme.typography.bodyLarge,
                color = dialogSecondaryTextColor(),
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )

            // Bundle details card
            LabeledSection(title = name) {
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = dialogSecondaryTextColor(),
                    modifier = Modifier.padding(horizontal = Defaults.ContentPadding)
                )
            }

            Notice(
                text = stringResource(R.string.deep_link_add_source_warning),
                tone = SemanticTone.Warning,
                icon = Icons.Outlined.Warning
            )

            ChooseAppsToggle(
                checked = chooseApps,
                onCheckedChange = { chooseApps = it },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/**
 * Confirmation dialog shown when a .mpp file is opened from a file manager.
 */
@Composable
fun MppImportDialog(
    manifest: MppManifest?,
    fileName: String?,
    check: app.morphe.manager.domain.repository.PatchBundleRepository.LocalFileCheck?,
    onConfirm: (chooseApps: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var chooseApps by rememberSaveable { mutableStateOf(false) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.deep_link_add_source_title),
        description = stringResource(R.string.deep_link_add_source_message),
        padding = DialogPadding.Compact,
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(if (check is app.morphe.manager.domain.repository.PatchBundleRepository.LocalFileCheck.Update) R.string.update else R.string.add),
                primaryEnabled = check is app.morphe.manager.domain.repository.PatchBundleRepository.LocalFileCheck.New || check is app.morphe.manager.domain.repository.PatchBundleRepository.LocalFileCheck.Update,
                onPrimaryClick = { onConfirm(chooseApps) },
                primaryIcon = Icons.Outlined.Extension,
                secondaryText = stringResource(android.R.string.cancel),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPadding),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxWidth()
        ) {
            // Bundle details card, without a body when the name is all there is
            val displayName = manifest?.name ?: fileName
            val hasDetails = manifest?.description != null || manifest?.version != null ||
                    manifest?.author != null || manifest?.source != null ||
                    (fileName != null && manifest?.name != null)
            SectionCard(accentColor = LocalAccent.current) {
                Column {
                    if (displayName != null) CardHeader(title = displayName)
                    if (hasDetails) Column(
                        modifier = Modifier.padding(Defaults.ContentPadding),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // Description
                        manifest.description?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = dialogSecondaryTextColor(),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Metadata row: version, author
                        if (manifest.version != null || manifest.author != null) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                manifest.version?.let { version ->
                                    StatusBadge(
                                        text = "v$version",
                                        icon = Icons.Outlined.NewReleases,
                                        tone = SemanticTone.Primary
                                    )
                                }
                                manifest.author?.let { author ->
                                    StatusBadge(
                                        text = author,
                                        icon = Icons.Outlined.Person,
                                        tone = SemanticTone.Neutral
                                    )
                                }
                            }
                        }

                        // Source URL
                        manifest.source?.let { source ->
                            Text(
                                text = source,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = dialogSecondaryTextColor(),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        // Filename (always shown as secondary info)
                        if (fileName != null && manifest.name != null) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(12.dp)
                                )
                                Text(
                                    text = fileName,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = dialogSecondaryTextColor(),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            Notice(
                text = stringResource(R.string.deep_link_add_source_warning),
                tone = SemanticTone.Warning,
                icon = Icons.Outlined.Warning
            )

            ChooseAppsToggle(
                checked = chooseApps,
                onCheckedChange = { chooseApps = it },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** A single selectable bundle entry for [SimpleBundleSelectDialog]. */
data class SimpleBundleCandidate(
    val uid: Int,
    val displayTitle: String,
    val patchCount: Int,
    val recommendedVersion: String? = null,
    val patchVersion: String? = null,
    val sourceType: BundleSourceType? = null,
    val customPatchCount: Int? = null
)

/**
 * Dialog shown in Simple mode when 2+ patch sources have patches for the selected app.
 * Lets the user pick exactly one source to apply.
 *
 * [canRemember] offers to settle the question for this app rather than only for this run, which
 * the caller answers by keeping the app from the sources that were turned down. Callers picking a
 * source for one run of their own leave it off.
 */
@Composable
fun SimpleBundleSelectDialog(
    packageName: String?,
    candidates: List<SimpleBundleCandidate>,
    onSelect: (uid: Int, rememberChoice: Boolean) -> Unit,
    onDismiss: () -> Unit,
    canRemember: Boolean = false
) {
    val selected = remember { mutableStateOf(candidates.firstOrNull()?.uid) }
    val rememberChoice = remember { mutableStateOf(false) }
    val sourcesByUid = rememberSourcesByUid()

    AppDialog(
        onDismissRequest = onDismiss,
        accentColor = rememberAppColor(packageName),
        title = stringResource(R.string.home_simple_bundle_select_title),
        padding = DialogPadding.Compact,
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.continue_),
                onPrimaryClick = { selected.value?.let { onSelect(it, rememberChoice.value) } },
                primaryEnabled = selected.value != null,
                secondaryText = stringResource(android.R.string.cancel),
                onSecondaryClick = onDismiss
            )
        }
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall),
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
        ) {
            val preInstalledLabel = stringResource(R.string.sources_dialog_preinstalled)
            val remoteLabel = stringResource(R.string.sources_dialog_remote)
            val localLabel = stringResource(R.string.sources_dialog_local)
            val patchLabel = stringResource(R.string.patches)
            val recommendedVersionLabel = stringResource(R.string.home_recommended_version)
            candidates.forEach { candidate ->
                val isSelected = selected.value == candidate.uid
                // Drawn and colored the way the source list draws it, so the source is recognized
                // at a glance
                val source = sourcesByUid[candidate.uid]
                val accentColor = source?.let { rememberBundleAccent(it) }
                val patchCountText = candidate.customPatchCount?.let {
                    stringResource(R.string.extended_custom_patch_count, it)
                } ?: pluralStringResource(
                    R.plurals.patch_count,
                    candidate.patchCount,
                    candidate.patchCount.toString()
                )
                val patchVersionText = candidate.patchVersion
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "$patchLabel v${it.removePrefix("v")}" }
                val recommendedVersionText = candidate.recommendedVersion
                    ?.let { "$recommendedVersionLabel v$it" }
                val sourceTypeLabel = candidate.sourceType?.let { type ->
                    when (type) {
                        BundleSourceType.PreInstalled -> preInstalledLabel
                        BundleSourceType.Remote -> remoteLabel
                        BundleSourceType.Local -> localLabel
                    }
                }
                val cardContentDescription = buildString {
                    append(candidate.displayTitle)
                    sourceTypeLabel?.let { append(", $it") }
                    append(", $patchCountText")
                    patchVersionText?.let { append(", $it") }
                    recommendedVersionText?.let { append(", $it") }
                }

                RadioSelectionCard(
                    selected = isSelected,
                    onSelect = { selected.value = candidate.uid },
                    contentDescription = cardContentDescription,
                    accentColor = accentColor
                ) {
                    if (source != null) {
                        BundleIcon(bundle = source, modifier = Modifier.size(40.dp))
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = candidate.displayTitle,
                                style = MaterialTheme.typography.bodyLarge,
                                color = dialogTextColor(),
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            candidate.sourceType?.let { type ->
                                BundleTypeBadge(type)
                            }
                        }
                        Text(
                            text = patchCountText,
                            style = MaterialTheme.typography.bodySmall,
                            color = dialogSecondaryTextColor()
                        )
                        if (patchVersionText != null) {
                            Text(
                                text = patchVersionText,
                                style = MaterialTheme.typography.bodySmall,
                                color = dialogSecondaryTextColor()
                            )
                        }
                        if (recommendedVersionText != null) {
                            Text(
                                text = recommendedVersionText,
                                style = MaterialTheme.typography.bodySmall,
                                color = dialogSecondaryTextColor()
                            )
                        }
                    }
                }
            }
        }

        // Outside the group above, since this answers what to do with the sources that were not
        // picked rather than being one more of them
        if (canRemember) {
            // The cards above carry the same round indicator, so the two kinds of choice in
            // this dialog are told apart by their shape rather than by two styles of box
            SelectionCheckRow(
                text = stringResource(R.string.home_simple_bundle_select_remember),
                checked = rememberChoice.value,
                onCheckedChange = { rememberChoice.value = it },
                modifier = Modifier.padding(top = Defaults.ContentPaddingSmall)
            )
        }
    }
}

/**
 * Dialog shown on Android 11+ when install apps permission is needed.
 */
@Composable
fun Android11Dialog(
    onDismissRequest: () -> Unit,
    onContinue: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismissRequest,
        title = stringResource(R.string.android_11_bug_dialog_title),
        description = stringResource(R.string.android_11_bug_dialog_description),
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.continue_),
                onPrimaryClick = onContinue,
                secondaryText = stringResource(android.R.string.cancel),
                onSecondaryClick = onDismissRequest
            )
        }
    )
}
