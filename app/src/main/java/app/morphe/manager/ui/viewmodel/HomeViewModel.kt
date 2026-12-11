/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.viewmodel

import org.koin.core.component.inject

import android.annotation.SuppressLint
import android.app.Application
import android.content.*
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.morphe.manager.R
import app.morphe.manager.data.platform.Filesystem
import app.morphe.manager.data.platform.NetworkInfo
import app.morphe.manager.data.room.apps.installed.InstallType
import app.morphe.manager.data.room.apps.installed.InstalledApp
import app.morphe.manager.domain.apk.*
import app.morphe.manager.domain.batch.BatchPatchCoordinator
import app.morphe.manager.domain.batch.BatchRunState
import app.morphe.manager.domain.bundles.*
import app.morphe.manager.domain.installer.InstallerManager
import app.morphe.manager.domain.installer.RootInstaller
import app.morphe.manager.domain.installer.UninstallCancelledException
import app.morphe.manager.domain.manager.*
import app.morphe.manager.domain.repository.*
import app.morphe.manager.domain.repository.PatchBundleRepository.LocalFileCheck
import app.morphe.manager.network.dto.AppUpdateCheck
import app.morphe.manager.patcher.patch.*
import app.morphe.manager.ui.model.*
import app.morphe.manager.util.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** How long an added source is waited on before its app list is no longer opened for it. */

/** Bundle update status for snackbar display. */
enum class BundleUpdateStatus {
    Updating, // Update in progress
    Success,  // Update completed successfully
    Warning,  // Patches may be outdated (on metered network, updates disabled)
    Offline,  // Could not run without internet
    Error     // Error occurred
}

/**
 * Manages all dialogs, user interactions, APK processing, and bundle management.
 */
class HomeViewModel(
    private val app: Application,
    val patchBundleRepository: PatchBundleRepository,
    private val installedAppRepository: InstalledAppRepository,
    private val originalApkRepository: OriginalApkRepository,
    private val patchSelectionRepository: PatchSelectionRepository,
    private val sourceMuteRepository: SourceMuteRepository,
    private val optionsRepository: PatchOptionsRepository,
    private val managerUpdateRepository: ManagerUpdateRepository,
    private val networkInfo: NetworkInfo,
    val prefs: PreferencesManager,
    private val pm: PM,
    val rootInstaller: RootInstaller,
    private val installerManager: InstallerManager,
    private val filesystem: Filesystem,
    private val homeAppButtonPrefs: HomeAppButtonPreferences,
    private val appDataResolver: AppDataResolver,
    private val batchPatchCoordinator: BatchPatchCoordinator,
    private val downloadUrlResolver: DownloadUrlResolver,
    versionCatalog: AppVersionCatalog,
    private val localApkSources: LocalApkSources,
    private val playStoreIcons: app.morphe.manager.network.PlayStoreIcons,
    private val knownPatchFailures: KnownPatchFailures
) : ViewModel(), org.koin.core.component.KoinComponent {
    /** The app list on the home screen. */
    val apps = HomeApps(
        scope = viewModelScope,
        app = app,
        patchBundleRepository = patchBundleRepository,
        installedAppRepository = installedAppRepository,
        originalApkRepository = originalApkRepository,
        sourceMuteRepository = sourceMuteRepository,
        prefs = prefs,
        pm = pm,
        filesystem = filesystem,
        homeAppButtonPrefs = homeAppButtonPrefs,
        appDataResolver = appDataResolver,
        versionCatalog = versionCatalog,
        localApkSources = localApkSources,
        playStoreIcons = playStoreIcons
    )

    private val patchOptionsPrefs: PatchOptionsPreferencesManager by inject()

    val patchFlow = PatchFlow(viewModelScope, app, patchBundleRepository, installedAppRepository,
        originalApkRepository, patchSelectionRepository, sourceMuteRepository, optionsRepository, patchOptionsPrefs,
        networkInfo, prefs, pm, rootInstaller, installerManager, filesystem, appDataResolver,
        batchPatchCoordinator, downloadUrlResolver, versionCatalog, localApkSources,
        knownPatchFailures, ::dismissInstalledAppInfo, { !installedAppsLoading })

    val availablePatches = patchBundleRepository.bundleInfoFlow.map { it.values.sumOf { bundle -> bundle.patches.size } }
    val bundleUpdateProgress = patchBundleRepository.bundleUpdateProgress

    /** Whether a source download is held up by the device being offline. */
    val bundleDownloadWaiting: StateFlow<Boolean> = networkInfo
        .offlineWhile(bundleUpdateProgress.map { it?.phase == PatchBundleRepository.BundleUpdatePhase.Downloading })
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    private val contentResolver: ContentResolver = app.contentResolver

    /** Becomes true once the bundle repository has finished its initial DB load. */
    /** Android 11 kills the app process after granting the "install apps" permission. */
    val android11BugActive get() = Build.VERSION.SDK_INT == Build.VERSION_CODES.R && !pm.canInstallPackages()

    var updatedManagerVersion: String? by mutableStateOf(null)
        private set

    // Dialog visibility states
    var showAndroid11Dialog by mutableStateOf(false)
    var showBundleManagementSheet by mutableStateOf(false)

    /**
     * Whether the source sheet was opened by a home alert about a blocking source problem, so it
     * lists only the sources in trouble for that visit. Routine update failures raise no alert.
     */
    var showSourceIssues by mutableStateOf(false)
        private set

    /** Opens the source sheet on the sources a blocking alert is about. */
    fun openSourceIssues() {
        showSourceIssues = true
        showBundleManagementSheet = true
    }

    /** Ends the visit [openSourceIssues] started, leaving the sheet's list as the user keeps it. */
    fun stopShowingSourceIssues() {
        showSourceIssues = false
    }
    var showAddSourceDialog by mutableStateOf(false)
    var bundleToRename by mutableStateOf<PatchBundleSource?>(null)
    var showRenameBundleDialog by mutableStateOf(false)

    /** Sources added with their apps to be chosen, whose app lists open one after another. */
    private var sourceAppsQueue by mutableStateOf<List<Int>>(emptyList())

    /** Source whose app list is open, the first of [sourceAppsQueue]. */
    val sourceAppsDialogUid: Int? get() = sourceAppsQueue.firstOrNull()

    /** Closes the open app list, which brings up the next queued one. */
    fun dismissSourceApps() {
        sourceAppsQueue = sourceAppsQueue.drop(1)
    }

    // Installed App Info dialog state
    var showInstalledAppInfoDialog: String? by mutableStateOf(null)
        private set
    var installedAppDialogToken by mutableIntStateOf(0)
        private set

    fun openInstalledAppInfo(packageName: String) {
        showInstalledAppInfoDialog = packageName
        installedAppDialogToken++
    }

    fun dismissInstalledAppInfo() {
        showInstalledAppInfoDialog = null
    }

    // Deep link: pending bundle to add via confirmation dialog
    var deepLinkPendingBundle by mutableStateOf<DeepLinkBundle?>(null)
        private set

    data class DeepLinkBundle(val url: String, val name: String?)

    // .mpp file opened from file manager: pending confirmation dialog
    var pendingMppUri by mutableStateOf<Uri?>(null)
    var pendingMppFileName by mutableStateOf<String?>(null)
    var pendingMppManifest by mutableStateOf<MppManifest?>(null)
    var pendingMppCheck by mutableStateOf<LocalFileCheck?>(null)
        private set
    private var pendingMppGeneration = 0

    private var incomingFileJob: Job? = null

    /** Content admission also recognizes bundles renamed by a sharing app. */
    fun openIncomingFile(uri: Uri, shared: Boolean) {
        incomingFileJob?.cancel()
        incomingFileJob = viewModelScope.launch {
            when {
                withContext(Dispatchers.IO) { uri.isPatchBundle(contentResolver) } -> setPendingMpp(uri)
                shared -> patchFlow.handleExternalApkUri(uri)
                else -> app.toast(app.getString(R.string.incoming_file_not_patch_source))
            }
        }
    }

    fun setPendingMpp(uri: Uri) {
        dismissOpenDialogs()
        pendingMppUri = uri
        pendingMppFileName = uri.displayName(contentResolver)
        pendingMppManifest = null
        pendingMppCheck = null
        val generation = ++pendingMppGeneration
        viewModelScope.launch {
            val manifest = withContext(Dispatchers.IO) { uri.readMppManifest(contentResolver) }
            val check = withContext(Dispatchers.IO) {
                runCatching {
                    patchBundleRepository.checkLocal(manifest?.name) {
                        contentResolver.openInputStream(uri) ?: throw FileNotFoundException("Unable to open $uri")
                    }
                }.getOrElse { LocalFileCheck.NotBundle }
            }
            if (pendingMppGeneration == generation && pendingMppUri == uri) {
                pendingMppManifest = manifest
                pendingMppCheck = check
            }
        }
    }

    fun confirmMppImport(chooseApps: Boolean) {
        val uri = pendingMppUri ?: return
        val replacing = when (val check = pendingMppCheck) {
            is LocalFileCheck.New -> null
            is LocalFileCheck.Update -> check.uid
            else -> return
        }
        dismissMppImport()
        importLocalSources(listOf(uri to replacing), chooseApps)
    }

    fun dismissMppImport() {
        pendingMppGeneration++
        pendingMppCheck = null
        pendingMppUri = null
        pendingMppFileName = null
        pendingMppManifest = null
    }

    /**
     * A file picked in the add source dialog, with the bundle name its manifest declares and what
     * importing it would do, both null while they are read.
     */
    data class PickedBundle(val uri: Uri, val name: String, val bundleName: String?, val check: LocalFileCheck?) {
        val adds: Boolean get() = check is LocalFileCheck.New || check is LocalFileCheck.Update
    }

    /** Files picked in the add source dialog, kept here so they outlive the picker's round trip. */
    private var pickedBundles by mutableStateOf<List<PickedBundle>>(emptyList())

    /**
     * [pickedBundles] as they would import together: a file landing on the same source as an
     * earlier one adds nothing of its own. Two versions of one new bundle would each add a source,
     * so they are told apart by the bundle name, and the first picked is the one kept.
     */
    val pickedBundleImports: List<PickedBundle>
        get() {
            val targets = mutableSetOf<String>()
            return pickedBundles.map { picked ->
                val target = when (val check = picked.check) {
                    is LocalFileCheck.New -> picked.bundleName?.lowercase(Locale.US) ?: "uid:${check.uid}"
                    is LocalFileCheck.Update -> "uid:${check.uid}"
                    else -> null
                }
                if (target != null && !targets.add(target)) picked.copy(check = LocalFileCheck.Duplicate) else picked
            }
        }

    /** Adds files to the add source dialog and reads what importing each would do. */
    fun pickBundles(uris: List<Uri>) {
        val fresh = uris.distinct().filter { uri -> pickedBundles.none { it.uri == uri } }.map { uri ->
            val name = uri.displayName(contentResolver) ?: uri.lastPathSegment ?: uri.toString()
            val isBundle = name.endsWith(".mpp", ignoreCase = true)
            PickedBundle(uri, name, bundleName = null, check = if (isBundle) null else LocalFileCheck.NotBundle)
        }
        pickedBundles = pickedBundles + fresh
        fresh.filter { it.check == null }.forEach { picked ->
            viewModelScope.launch {
                val bundleName = withContext(Dispatchers.IO) { picked.uri.readMppManifest(contentResolver)?.name }
                val check = runCatching {
                    patchBundleRepository.checkLocal(bundleName) {
                        // Closed by checkLocal, which reads it through use
                        @SuppressLint("Recycle")
                        val stream = contentResolver.openInputStream(picked.uri)
                        stream ?: throw FileNotFoundException("Unable to open ${picked.uri}")
                    }
                }.getOrElse { LocalFileCheck.NotBundle }
                pickedBundles = pickedBundles.map {
                    if (it.uri == picked.uri) it.copy(bundleName = bundleName, check = check) else it
                }
            }
        }
    }

    fun unpickBundle(uri: Uri) {
        pickedBundles = pickedBundles.filterNot { it.uri == uri }
    }

    fun clearPickedBundles() {
        pickedBundles = emptyList()
    }

    /**
     * Imports the picked files: a new bundle as a source of its own, and another version of a local
     * source into it, as its update action would. Files already added are left out.
     */
    fun importPickedBundles(chooseApps: Boolean) {
        val imports = pickedBundleImports.mapNotNull { picked ->
            when (val check = picked.check) {
                is LocalFileCheck.New -> picked.uri to null
                is LocalFileCheck.Update -> picked.uri to check.uid
                else -> null
            }
        }
        pickedBundles = emptyList()
        importLocalSources(imports, chooseApps)
    }

    /** Shared add-source submission, used by the adopted source trust panel. */
    fun addSources(urls: List<String>, options: app.morphe.manager.ui.model.NewSourceOptions) {
        importPickedBundles(options.chooseApps)
        viewModelScope.launch {
            val added = withContext(NonCancellable) {
                patchBundleRepository.createRemotes(urls, autoUpdate = true, usePrerelease = options.usePrerelease)
            }
            onSourcesAdded(added, options.chooseApps)
        }
    }

    /** Local source waiting for a replacement file, so the picker result knows what it updates. */
    var localBundleUpdateUid by mutableStateOf<Int?>(null)

    // APK selection flow dialogs
    var showBundleUpdateSnackbar by mutableStateOf(false)
    var snackbarStatus by mutableStateOf(BundleUpdateStatus.Updating)

    // Latches when an update cycle was skipped due to metered network; cleared on the next
    // successful/no-change update. Independent of the transient BundleUpdateSnackbar so the
    // user still sees a persistent alert after the transient snackbar fades
    var updatesSkippedDueToMetered by mutableStateOf(false)

    // Simple mode bundle selection dialog: shown when 2+ bundles have patches for the same app
    var installedAppsLoading by mutableStateOf(true)

    // Bundle data - reactive StateFlows derived directly from bundleInfoFlow

    init {
        observeManagerUpdate()
        viewModelScope.launch {
            if (prefs.autoUpdates.get().checksOnLaunch) checkForManagerUpdates()
        }
        observeLoadingState()
        observeSnackbarState()
        viewModelScope.launch {
            patchBundleRepository.pendingUpdates.collect { updatesSkippedDueToMetered = it.isNotEmpty() }
        }
    }

    /**
     * Reactively updates [installedAppsLoading] based on bundle update progress and app list state.
     */
    private fun observeLoadingState() {
        viewModelScope.launch {
            combine(
                patchBundleRepository.bundleUpdateProgress,
                patchBundleRepository.sources,
                installedAppRepository.getAll(),
                availablePatches
            ) { progress, sources, installedApps, patchCount ->
                val isBundleUpdateInProgress =
                    progress?.result == PatchBundleRepository.BundleUpdateResult.None
                val hasEnabledSources = sources.any { it.enabled }
                // Guard: sources list is empty on the very first emission before the DB is read.
                // Treat that transient state as "still loading" so we never flash the empty-state
                // UI before the real bundle configuration is known.
                val sourcesInitialized = sources.isNotEmpty() || patchCount > 0
                // If no sources are enabled (and we know the DB has been read), there is nothing
                // to load - this is a valid terminal state, not a loading state.
                val hasLoadedData = sourcesInitialized &&
                        (!hasEnabledSources || installedApps.isNotEmpty() || patchCount > 0)
                isBundleUpdateInProgress || !hasLoadedData
            }
                .distinctUntilChanged()
                .collect { loading ->
                    installedAppsLoading = loading
                }
        }
    }

    /**
     * Reactively maps bundle update progress to snackbar visibility and status.
     */
    private fun observeSnackbarState() {
        viewModelScope.launch {
            patchBundleRepository.bundleUpdateProgress.collect { progress ->
                if (progress == null) {
                    showBundleUpdateSnackbar = false
                    return@collect
                }
                showBundleUpdateSnackbar = progress.result != PatchBundleRepository.BundleUpdateResult.UpdatesAvailable
                snackbarStatus = when (progress.result) {
                    PatchBundleRepository.BundleUpdateResult.Success,
                    PatchBundleRepository.BundleUpdateResult.NoUpdates -> BundleUpdateStatus.Success
                    PatchBundleRepository.BundleUpdateResult.NoInternet -> BundleUpdateStatus.Offline
                    PatchBundleRepository.BundleUpdateResult.Error -> BundleUpdateStatus.Error
                    PatchBundleRepository.BundleUpdateResult.None -> BundleUpdateStatus.Updating
                    PatchBundleRepository.BundleUpdateResult.UpdatesAvailable -> BundleUpdateStatus.Warning
                }

            }
        }
    }

    /** Pull-to-refresh state. */
    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    /**
     * Triggers a manual refresh: updates bundles and checks for manager updates.
     * Guard against double-trigger if user swipes while refresh is in progress.
     */
    fun refresh() {
        if (_isRefreshing.value) return
        _isRefreshing.value = true
        triggerUpdateCheck()
        viewModelScope.launch {
            try {
                patchBundleRepository.updateCheckAndAwait()
            } finally {
                _isRefreshing.value = false
            }
            apps.reload()
        }
    }

    /**
     * Returns `true` when the user has disabled metered updates AND is currently on
     * a metered (mobile data) connection - meaning patches may not be up to date.
     */
    fun isOnMeteredWithUpdatesDisabled(): Boolean =
        prefs.autoUpdates.getBlocking().sparesMobileData && networkInfo.isMetered()

    /** True while a batch queue is patching, so callers can explain why a start was ignored. */
    val batchPatchRunning: Boolean get() = batchPatchCoordinator.isRunning

    /**
     * The batch queue, which outlives its screen: a deep link or shortcut returns to home while
     * it keeps patching, and home is then the only way back to it.
     */
    val batchRun: StateFlow<BatchRunState?> = batchPatchCoordinator.state
    val savedBatchQueue = batchPatchCoordinator.savedQueue

    /**
     * Mirrors the last check into [updatedManagerVersion] so the banner also appears when a
     * background check finds the release, and goes away once the channel has nothing newer.
     * A failed check is ignored rather than hiding a banner the user is already looking at.
     */
    private fun observeManagerUpdate() = viewModelScope.launch {
        managerUpdateRepository.lastCheck.collect { check ->
            when (check) {
                is AppUpdateCheck.Available -> updatedManagerVersion = check.asset.version
                AppUpdateCheck.UpToDate -> updatedManagerVersion = null
                AppUpdateCheck.Failed, null -> Unit
            }
        }
    }

    /**
     * Checks for a manager update. The repository only reports releases whose APK is already
     * downloadable, so the banner can never point at an asset that is still uploading.
     */
    suspend fun checkForManagerUpdates() {
        uiSafe(app, R.string.failed_to_check_updates, "Failed to check for updates") {
            managerUpdateRepository.refresh()
        }
    }

    /**
     * Launches [checkForManagerUpdates] on [viewModelScope] so it survives composition changes.
     * Safe to call from UI without a coroutine scope.
     */
    fun downloadPendingUpdates() {
        viewModelScope.launch { patchBundleRepository.updateCheckAndAwait(allowUnsafeNetwork = true) }
    }

    fun triggerUpdateCheck() {
        viewModelScope.launch {
            checkForManagerUpdates()
        }
    }

    @SuppressLint("ShowToast")
    private suspend fun <T> withPersistentImportToast(block: suspend () -> T): T = coroutineScope {
        val progressToast = withContext(Dispatchers.Main) {
            Toast.makeText(
                app,
                app.getString(R.string.importing_ellipsis),
                Toast.LENGTH_SHORT
            )
        }
        withContext(Dispatchers.Main) { progressToast.show() }

        val toastRepeater = launch(Dispatchers.Main) {
            try {
                while (isActive) {
                    delay(1_750.milliseconds)
                    progressToast.show()
                }
            } catch (_: CancellationException) {
                // Ignore cancellation
            }
        }

        try {
            val result = block()
            withContext(Dispatchers.Main) {
                app.toast(app.getString(R.string.imported_successfully))
            }
            result
        } finally {
            toastRepeater.cancel()
            withContext(Dispatchers.Main) { progressToast.cancel() }
        }
    }

    /**
     * Imports each file, as a new local source or into the one its uid names, one after another
     * under one import toast. With [chooseApps] the app list of each new source opens once its
     * patches have loaded.
     */
    private fun importLocalSources(imports: List<Pair<Uri, Int?>>, chooseApps: Boolean) = viewModelScope.launch {
        val added = withContext(NonCancellable) {
            withPersistentImportToast {
                imports.mapNotNull { (uri, replacingUid) ->
                    importLocalFile(uri, replacingUid).takeIf { replacingUid == null }
                }
            }
        }
        // Two files carrying the same bundle land on the same source
        onSourcesAdded(added.distinct(), chooseApps)
    }

    /**
     * Adds a remote source for each of [urls], downloaded together as one update. With
     * [chooseApps] the app list of each added source opens once its patches have loaded.
     */
    fun createRemoteSources(urls: List<String>, chooseApps: Boolean = false) = viewModelScope.launch {
        val added = withContext(NonCancellable) {
            patchBundleRepository.createRemotes(urls, autoUpdate = true)
        }
        onSourcesAdded(added, chooseApps)
    }

    /**
     * Queues the app list of each of [uids] that has apps to list as its patches load, then hints
     * at the swipe gestures of the source cards.
     *
     * A source only appears among the loaded ones once its patches are in, which is also what the
     * list is built from. The sources load together, so they are taken as each one arrives rather
     * than in turn, and one that never loads holds back none of the others.
     */
    private suspend fun onSourcesAdded(uids: List<Int>, chooseApps: Boolean) {
        if (uids.isEmpty()) return

        if (chooseApps) {
            val pending = uids.toMutableSet()
            combine(patchBundleRepository.allBundlesInfoFlow,
                patchBundleRepository.sources, patchBundleRepository.metadataFetchErrors) { info, sources, errors ->
                Triple(info, sources.associateBy { it.uid }, errors)
            }.first { (info, sources, errors) ->
                pending.removeAll { uid ->
                    val loaded = info[uid]
                    if (loaded != null) {
                        if (loaded.listedApps.isNotEmpty()) sourceAppsQueue += uid
                        true
                    } else sources[uid] == null || sources[uid]?.state is PatchBundleSource.State.Failed || uid in errors
                }
                pending.isEmpty()
            }
        }
        apps.triggerSwipeGestureHint()
    }

    /**
     * Points an existing local source at a newly picked file. Adding the updated file instead
     * would create a second source and strand the patch selection on the old one.
     */
    fun updateLocalSource(uid: Int, patchBundle: Uri) = importLocalSources(listOf(patchBundle to uid), chooseApps = false)

    /** @return The uid of the source [patchBundle] landed under, or null when it could not be read. */
    @SuppressLint("Recycle")
    private suspend fun importLocalFile(patchBundle: Uri, replacingUid: Int?): Int? {
        val permissionFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION
        var persistedPermission = false
        val size = runCatching {
            contentResolver.openFileDescriptor(patchBundle, "r")
                ?.use { it.statSize.takeIf { sz -> sz > 0 } }
                ?: contentResolver.query(
                    patchBundle,
                    arrayOf(OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )
                    ?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (index != -1 && cursor.moveToFirst()) cursor.getLong(index) else null
                    }
        }.getOrNull()?.takeIf { it > 0L }
        try {
            contentResolver.takePersistableUriPermission(patchBundle, permissionFlags)
            persistedPermission = true
        } catch (_: SecurityException) {
            // Provider may not support persistable permissions; fall back to transient grant
        }

        val openStream: suspend () -> InputStream = {
            contentResolver.openInputStream(patchBundle)
                ?: throw FileNotFoundException("Unable to open $patchBundle")
        }
        return try {
            if (replacingUid != null) {
                patchBundleRepository.replaceLocal(replacingUid, size, openStream)
            } else {
                patchBundleRepository.createLocal(size, openStream)
            }
        } finally {
            if (persistedPermission) {
                try {
                    contentResolver.releasePersistableUriPermission(
                        patchBundle,
                        permissionFlags
                    )
                } catch (_: SecurityException) {
                    // Ignore if provider revoked or already released
                }
            }
        }
    }

    /**
     * Called when the app is opened via a deep link containing a bundle URL.
     * Shows a confirmation dialog instead of adding silently.
     */
    fun handleDeepLinkAddSource(url: String, name: String?) {
        dismissOpenDialogs()
        deepLinkPendingBundle = DeepLinkBundle(url = url, name = name)
    }

    /** User confirmed adding the bundle from the deep link confirmation dialog. */
    fun confirmDeepLinkBundle(chooseApps: Boolean) {
        val bundle = deepLinkPendingBundle ?: return
        deepLinkPendingBundle = null
        createRemoteSources(listOf(bundle.url), chooseApps)
    }

    /** User dismissed the deep link confirmation dialog. */
    fun dismissDeepLinkBundle() {
        deepLinkPendingBundle = null
    }

    /**
     * Closes every open dialog and sheet so an incoming source confirmation is not stacked behind
     * one, and so the flow the user resumes afterward is rebuilt from the new set of sources.
     */
    private fun dismissOpenDialogs() {
        patchFlow.cleanupExpertModeData()
        patchFlow.dismissSimpleBundleSelectDialog()
        patchFlow.dismissSplitApkWarning()
        patchFlow.dismissUnsupportedVersionDialog()
        patchFlow.dismissExperimentalVersionDialog()
        patchFlow.dismissWrongPackageDialog()
        patchFlow.dismissInvalidSignatureDialog()
        patchFlow.dismissPrePatchInstallerDialog()
        patchFlow.dismissMeteredPatchingDialog()
        patchFlow.dismissLowDiskSpaceDialog()
        dismissInstalledAppInfo()
        patchFlow.showNoCompatibleVersionsDialog = null
        showAndroid11Dialog = false
        showBundleManagementSheet = false
        showRenameBundleDialog = false
        bundleToRename = null
        showAddSourceDialog = false
        sourceAppsQueue = emptyList()
        pickedBundles = emptyList()
        patchFlow.cleanupPendingData()
    }

    /**
     * Metadata for all apps across enabled bundles - display names, icon colors, signatures, etc.
     * Delegates to [PatchBundleRepository.appMetadata] as the single source of truth.
     */
    val bundleAppMetadataFlow: StateFlow<Map<String, BundleAppMetadata>> =
        patchBundleRepository.appMetadata

    /**
     * [bundleAppMetadataFlow] widened to every bundle, for the tracked records whose own source is
     * no longer enabled and which have nothing else left describing them.
     */
    val allBundleAppMetadataFlow: StateFlow<Map<String, BundleAppMetadata>> =
        patchBundleRepository.allAppMetadata

    /**
     * Snapshot of all bundle info (including disabled) as a [StateFlow] for synchronous reads.
     * Used by [getPatchesForPackage] which is called from Compose (non-suspend context).
     */
    private val allBundlesInfoState: StateFlow<Map<Int, PatchBundleInfo.Global>> =
        patchBundleRepository.allBundlesInfoFlow
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    private val patchSourcesState: StateFlow<Map<Int, PatchBundleSource>> =
        patchBundleRepository.sources
            .map { list -> list.associateBy { it.uid } }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Returns the [PatchBundleSource] with [uid], or null if it has not been loaded yet. */
    fun getPatchSource(uid: Int): PatchBundleSource? = patchSourcesState.value[uid]

    /**
     * Returns all patches available for [packageName] across all enabled bundles.
     * Groups them as Map<BundleUid, List<PatchInfo>> for the swipe-right patches dialog.
     */
    fun getPatchesForPackage(packageName: String): Map<Int, List<PatchInfo>> {
        val bundleInfo = allBundlesInfoState.value
        return buildMap {
            bundleInfo
                .filter { (_, info) -> info.enabled }
                .forEach { (uid, info) ->
                    val patches = info.forPackage(packageName, null).patches
                    if (patches.isNotEmpty()) put(uid, patches)
                }
        }
    }

    /**
     * Returns patches actually applied to [packageName], grouped as Map<BundleUid, List<PatchInfo>>.
     * Used by the swipe-right dialog for cards patched via "Other apps" (universal patches),
     * where getPatchesForPackage would return empty because no bundle declares them compatible.
     * Names that reference bundles no longer available are silently dropped.
     */
    suspend fun getAppliedPatchesForPackage(packageName: String): Map<Int, List<PatchInfo>> {
        val bundleInfo = allBundlesInfoState.value
        val applied = installedAppRepository.get(packageName)?.appliedPatches.orEmpty()
        return applied.entries.mapNotNull { (uid, patchNames) ->
            if (patchNames.isEmpty()) return@mapNotNull null
            val patchInfos = bundleInfo[uid]?.forPackage(packageName, null)?.patches
                ?.filter { it.name in patchNames }
                ?.sortedBy { it.name }
                ?: return@mapNotNull null
            if (patchInfos.isEmpty()) null else uid to patchInfos
        }.toMap()
    }

    /**
     * Returns the display name of the bundle with [uid], or null.
     */
    fun getBundleDisplayName(uid: Int): String? =
        allBundlesInfoState.value[uid]?.name

    /**
     * Returns the set of experimental version strings for a package from all currently enabled
     * bundles, narrowed to the versions the user is actually offered. Used by the UI to show
     * "Experimental" badges on specific versions.
     */
    fun getExperimentalVersionsForPackage(packageName: String): Set<String> =
        patchFlow.compatibleVersions[packageName].orEmpty().offered().experimentalVersions()

    suspend fun persistReinstalledApp(
        app: InstalledApp,
        packageName: String,
        installType: InstallType
    ): Boolean = withContext(Dispatchers.IO) {
        installedAppRepository.recordReinstall(app, packageName, installType)
        apps.notifyAppStateChanged(packageName)
        if (packageName != app.currentPackageName) apps.notifyAppStateChanged(app.currentPackageName)
        true
    }

    fun uninstallApps(items: Collection<HomeAppItem>) {
        val installs = items.mapNotNull { it.installedApp }.distinctBy { it.currentPackageName }
        if (installs.isEmpty()) return

        viewModelScope.launch {
            var completed = 0
            var skipped = 0
            var unverified = 0
            for (installed in installs) {
                runCatching {
                    when (installed.installType) {
                        // Unmounting only removes the bind mount and the module files, so it is
                        // safe even when the underlying package can no longer be identified
                        InstallType.MOUNT -> {
                            installerManager.uninstallPackage(installed.currentPackageName, installed.installType)
                            installedAppRepository.delete(installed)
                        }
                        else -> {
                            if (localApkSources.trackedPatchState(installed) != InstalledPatchState.Patched) {
                                unverified++
                                return@runCatching false
                            }
                            val removed = withTimeoutOrNull(BATCH_UNINSTALL_TIMEOUT) {
                                installerManager.uninstallPackage(installed.currentPackageName, installed.installType)
                                true
                            } == true
                            if (!removed) error(app.getString(R.string.uninstall_timeout))
                        }
                    }
                    true
                }.onSuccess { removed ->
                    if (removed) completed++ else skipped++
                    apps.notifyAppStateChanged(installed.currentPackageName)
                }.onFailure { error ->
                    skipped++
                    if (error !is UninstallCancelledException) {
                        app.toast(app.getString(R.string.uninstall_app_fail, error.simpleMessage()))
                    }
                }
            }

            if (unverified > 0) app.toast(app.getString(R.string.uninstall_app_unverified))
            app.batchActionSummary(R.plurals.batch_uninstall_summary, completed, skipped)
                ?.let { app.toast(it) }
        }
    }

    /**
     * Handle app button click.
     */
    fun handleAppClick(
        packageName: String,
        availablePatches: Int,
        bundleUpdateInProgress: Boolean,
        android11BugActive: Boolean,
        installedApp: InstalledApp?
    ) {
        // If app is installed, allow click even during updates
        if (installedApp != null) {
            return // Caller will handle navigation
        }

        // Check if patches are being fetched, or none of the sources has any to fetch
        patchStartBlocker(
            availablePatches = availablePatches,
            bundleUpdateInProgress = bundleUpdateInProgress,
            loadedPatchCount = patchBundleRepository.snapshot.value?.patchCount
        )?.let { reason ->
            app.toast(app.getString(reason))
            return
        }

        // Check for Android 11 installation bug
        if (android11BugActive) {
            showAndroid11Dialog = true
            return
        }

        patchFlow.showPatchDialog(packageName)
    }

    /**
     * Show patch dialog.
     *
     * Resolve any necessary patch-source choice, then reuse a matching retained original
     * or start its download. Manual APK/version selection remains on the progress surface.
     *
     * @param repatchedPackageName The tracked install to rebuild. Null starts an install of its
     *   own, which is how an app that is already patched gets a second, cloned copy.
     */
    override fun onCleared() { patchFlow.close(); apps.close() }

}

/**
 * What stands in the way of patching from the home screen, as a message, or null when nothing
 * does. Sources that are read and hold no patches say so, instead of reading as loading for good.
 *
 * @param loadedPatchCount How many patches the enabled sources hold once read, null until then.
 */
@androidx.annotation.StringRes
internal fun patchStartBlocker(
    availablePatches: Int,
    bundleUpdateInProgress: Boolean,
    loadedPatchCount: Int?
): Int? = when {
    bundleUpdateInProgress -> R.string.home_sources_are_loading
    availablePatches > 0 -> null
    loadedPatchCount == 0 -> R.string.home_sources_no_patches
    else -> R.string.home_sources_are_loading
}
