/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.settings.system

import android.os.Build
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.domain.installer.InstallerManager
import app.morphe.manager.domain.installer.SessionInstaller
import app.morphe.manager.domain.manager.AfterPatching
import app.morphe.manager.domain.manager.RootPatchMode
import app.morphe.manager.ui.screen.shared.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Dialog for selecting installer.
 */
@Composable
fun InstallerSelectionDialog(
    options: List<InstallerManager.Entry>,
    selected: InstallerManager.Token,
    onDismiss: () -> Unit,
    onConfirm: (InstallerManager.Token) -> Unit,
    onOpenShizuku: (() -> Boolean)?,
    shizukuStatus: Flow<SessionInstaller.ShizukuStatus>? = null,
    onRequestShizukuPermission: (() -> Boolean)? = null,
    autoUninstallEnabled: Boolean = false,
    onAutoUninstallToggle: ((Boolean) -> Unit)? = null,
    afterPatching: AfterPatching? = null,
    onAfterPatchingChange: ((AfterPatching) -> Unit)? = null,
    rootPatchMode: RootPatchMode? = null,
    onRootPatchModeChange: ((RootPatchMode) -> Unit)? = null,
    noMountOnly: Boolean = false,
    onNoMountOnlyChange: ((Boolean) -> Unit)? = null,
    ignoreTargetRules: Boolean = false,
    onIgnoreTargetRulesChange: ((Boolean) -> Unit)? = null
) {
    val visibleOptions = remember(options) {
        options.filterNot { it.token.isPlayStoreModeToken() }
    }
    // One block per app, as a single app can offer several activities to install with
    val optionsByApp = remember(visibleOptions) {
        visibleOptions.groupBy {
            (it.token as? InstallerManager.Token.Component)?.componentName?.packageName ?: it.token
        }
    }
    val currentSelection = remember(selected) { mutableStateOf(selected.baseInstallerToken()) }
    val selectedToken = currentSelection.value
    var installAsPlayStore by remember(selected) { mutableStateOf(selected.isPlayStoreModeToken()) }
    val effectiveToken = selectedToken.withPlayStoreMode(installAsPlayStore)
    // Followed while Shizuku is picked, so a permission granted or a service started in its app
    // shows up on its own
    val isShizukuPicked = selectedToken.isShizukuToken()
    val currentShizukuStatus by remember(isShizukuPicked, shizukuStatus) {
        shizukuStatus?.takeIf { isShizukuPicked } ?: emptyFlow()
    }.collectAsStateWithLifecycle(null)

    // Ensure valid selection when options change
    LaunchedEffect(visibleOptions, selected) {
        val tokens = visibleOptions.map { it.token }
        if (currentSelection.value !in tokens) {
            currentSelection.value = visibleOptions.firstOrNull { it.availability.available }?.token
                ?: tokens.firstOrNull()
                        ?: selected.baseInstallerToken()
        }
    }

    LaunchedEffect(selectedToken) {
        if (!selectedToken.supportsPlayStoreMode()) {
            installAsPlayStore = false
        }
    }

    val confirmEnabled = (options.find { it.token == effectiveToken }
        ?: visibleOptions.find { it.token == selectedToken })?.availability?.available != false

    var pendingPlayStoreModeConfirm by remember { mutableStateOf(false) }
    var showShizukuStatus by remember { mutableStateOf(false) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.installer_title),
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(R.string.confirm),
                onPrimaryClick = {
                    onConfirm(effectiveToken)
                },
                primaryEnabled = confirmEnabled,
                secondaryText = stringResource(android.R.string.cancel),
                onSecondaryClick = onDismiss
            )
        },
        padding = DialogPadding.Compact
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall)
        ) {
            optionsByApp.forEach { [app, appOptions] ->
                if (appOptions.size > 1) {
                    key(app) {
                        InstallerActivitiesItem(
                            options = appOptions,
                            selected = selectedToken,
                            onSelect = { currentSelection.value = it }
                        )
                    }
                    return@forEach
                }
                val option = appOptions.single()
                InstallerOptionRow(
                    option = option,
                    selected = selectedToken == option.token,
                    onSelect = { currentSelection.value = option.token },
                    shizukuStatus = currentShizukuStatus,
                    onOpenShizuku = onOpenShizuku,
                    onShowShizukuStatus = { showShizukuStatus = true }.takeIf { shizukuStatus != null }
                )
            }

            val showPlayStoreToggle = selectedToken.supportsPlayStoreMode() &&
                    options.any { it.token == selectedToken.withPlayStoreMode(true) }

            if (rootPatchMode != null) ModuleUnmountNotice(visible = rootPatchMode != RootPatchMode.STANDARD)

            if (showPlayStoreToggle) {
                SettingsDivider(fullWidth = true)

                SettingsGroup {
                    SettingsSwitchItem(
                        checked = installAsPlayStore,
                        onToggle = {
                            if (installAsPlayStore) installAsPlayStore = false else pendingPlayStoreModeConfirm = true
                        },
                        leadingContent = { ThemedIcon(icon = Icons.Outlined.Storefront, size = 28.dp) },
                        title = stringResource(R.string.installer_play_store_mode),
                        subtitle = stringResource(R.string.installer_play_store_mode_description)
                    )
                }
            }
            if (afterPatching != null && onAfterPatchingChange != null) AfterPatchingChoice(
                afterPatching = afterPatching,
                onAfterPatchingChange = onAfterPatchingChange,
                autoUninstallEnabled = autoUninstallEnabled,
                onAutoUninstallToggle = onAutoUninstallToggle.takeIf { isShizukuPicked }
            )
            if (rootPatchMode != null && onRootPatchModeChange != null) RootPatchModeChoice(
                rootPatchMode = rootPatchMode,
                onRootPatchModeChange = onRootPatchModeChange,
                noMountOnly = noMountOnly,
                onNoMountOnlyChange = onNoMountOnlyChange,
                ignoreTargetRules = ignoreTargetRules,
                onIgnoreTargetRulesChange = onIgnoreTargetRulesChange
            )
        }
    }

    if (pendingPlayStoreModeConfirm) {
        PlayStoreInstallerWarningDialog(
            onConfirm = {
                pendingPlayStoreModeConfirm = false
                installAsPlayStore = true
            },
            onDismiss = { pendingPlayStoreModeConfirm = false }
        )
    }

    if (showShizukuStatus) {
        ShizukuStatusDialog(
            status = currentShizukuStatus,
            onOpenShizuku = onOpenShizuku,
            onRequestPermission = onRequestShizukuPermission,
            onDismiss = { showShizukuStatus = false }
        )
    }
}

/**
 * An installer to pick, which for Shizuku also tells what stands in its way while it is [selected].
 *
 * @param onShowShizukuStatus Opens the details of [shizukuStatus], null where there is none to show.
 */
@Composable
private fun InstallerOptionRow(
    option: InstallerManager.Entry,
    selected: Boolean,
    onSelect: () -> Unit,
    shizukuStatus: SessionInstaller.ShizukuStatus?,
    onOpenShizuku: (() -> Boolean)?,
    onShowShizukuStatus: (() -> Unit)?
) {
    val enabled = option.availability.available
    val isShizukuOption = option.token.isShizukuToken()
    val selectedState = stringResource(R.string.selected)
    val notSelectedState = stringResource(R.string.not_selected)
    val disabledState = stringResource(R.string.disabled)
    // Build state description for accessibility
    val stateDesc = buildString {
        append(if (selected) selectedState else notSelectedState)
        if (!enabled) {
            append(", ")
            append(disabledState)
        }
    }

    // The entry only tells whether Shizuku is installed, its status tells the rest
    val shizukuIssue = shizukuStatus
        ?.takeIf { selected && isShizukuOption && !it.availability.available }
    val shizukuFooterText = shizukuIssue?.let {
        stringResource(it.availability.reason ?: R.string.installer_shizuku_status_issue)
    }
    // Its app starts the server and grants access, but can't replace a version too old
    val showShizukuAction = shizukuIssue?.supported == true && onOpenShizuku != null

    val showStatusAction =
        selected && isShizukuOption && onShowShizukuStatus != null
    val openLabel = stringResource(R.string.installer_action_open_shizuku)
    val statusLabel = stringResource(R.string.installer_shizuku_status_action)

    InstallerOptionItem(
        option = option,
        selected = selected,
        enabled = enabled,
        onSelect = { if (enabled) onSelect() },
        stateDescription = stateDesc,
        footerText = shizukuFooterText,
        // Shizuku's fixes sit in its own card, under what is wrong with it
        footerActions = if (showShizukuAction || showStatusAction) {
            {
                if (showShizukuAction) {
                    ActionPillButton(
                        onClick = { runCatching { onOpenShizuku?.invoke() } },
                        icon = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = openLabel,
                        label = openLabel,
                        colors = ActionPillColors.primary(),
                        modifier = Modifier.weight(1f)
                    )
                }
                if (showStatusAction) {
                    ActionPillButton(
                        onClick = { onShowShizukuStatus?.invoke() },
                        icon = Icons.Outlined.Info,
                        contentDescription = statusLabel,
                        label = statusLabel,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else null
    )
}

/** @param onAutoUninstallToggle Null where the picked installer cannot remove an app on its own. */
@Composable
private fun AfterPatchingChoice(
    afterPatching: AfterPatching,
    onAfterPatchingChange: (AfterPatching) -> Unit,
    autoUninstallEnabled: Boolean,
    onAutoUninstallToggle: ((Boolean) -> Unit)?
) {
    var confirmAutoUninstall by remember { mutableStateOf(false) }

    SettingsDivider(fullWidth = true)
    Text(stringResource(R.string.settings_section_after_patching), style = MaterialTheme.typography.titleSmall)
    AfterPatching.entries.forEach { mode ->
        RadioSelectionCard(
            selected = afterPatching == mode,
            onSelect = { onAfterPatchingChange(mode) },
            title = stringResource(mode.titleRes),
            description = stringResource(mode.descriptionRes)
        )
    }
    if (afterPatching == AfterPatching.INSTALL && onAutoUninstallToggle != null) {
        SettingsSwitchItem(
            checked = autoUninstallEnabled,
            onToggle = {
                if (autoUninstallEnabled) onAutoUninstallToggle(false)
                else confirmAutoUninstall = true
            },
            leadingContent = { ThemedIcon(Icons.Outlined.Delete) },
            title = stringResource(R.string.settings_auto_uninstall_with_shizuku),
            subtitle = stringResource(R.string.settings_auto_uninstall_with_shizuku_description)
        )
    }

    if (confirmAutoUninstall) {
        AutoUninstallWarningDialog(
            onConfirm = {
                confirmAutoUninstall = false
                onAutoUninstallToggle?.invoke(true)
            },
            onDismiss = { confirmAutoUninstall = false }
        )
    }
}

/** @param onIgnoreTargetRulesChange Null, as [onNoMountOnlyChange], where the setting is not offered. */
@Composable
private fun RootPatchModeChoice(
    rootPatchMode: RootPatchMode,
    onRootPatchModeChange: (RootPatchMode) -> Unit,
    noMountOnly: Boolean,
    onNoMountOnlyChange: ((Boolean) -> Unit)?,
    ignoreTargetRules: Boolean,
    onIgnoreTargetRulesChange: ((Boolean) -> Unit)?
) {
    SettingsDivider(fullWidth = true)
    Text(stringResource(R.string.settings_section_patch_mode), style = MaterialTheme.typography.titleSmall)
    RootPatchMode.entries.forEach { mode ->
        RadioSelectionCard(
            selected = rootPatchMode == mode,
            onSelect = { onRootPatchModeChange(mode) },
            title = stringResource(mode.titleRes),
            description = stringResource(mode.descriptionRes)
        )
    }
    if (onNoMountOnlyChange != null) {
        SettingsSwitchItem(
            checked = noMountOnly, onToggle = { onNoMountOnlyChange(!noMountOnly) },
            leadingContent = { ThemedIcon(Icons.Outlined.Lock) },
            title = stringResource(R.string.settings_nomount_only),
            subtitle = stringResource(R.string.settings_nomount_only_description)
        )
    }
    if (onIgnoreTargetRulesChange != null) {
        SettingsSwitchItem(
            checked = ignoreTargetRules, onToggle = { onIgnoreTargetRulesChange(!ignoreTargetRules) },
            leadingContent = { ThemedIcon(Icons.Outlined.LockOpen) },
            title = stringResource(R.string.settings_ignore_install_target_rules),
            subtitle = stringResource(R.string.settings_ignore_install_target_rules_description)
        )
    }
}

private fun InstallerManager.Token.baseInstallerToken(): InstallerManager.Token = when (this) {
    InstallerManager.Token.PlayStore -> InstallerManager.Token.Internal
    InstallerManager.Token.RootPlayStore -> InstallerManager.Token.Root
    InstallerManager.Token.ShizukuPlayStore -> InstallerManager.Token.Shizuku
    else -> this
}

private fun InstallerManager.Token.isPlayStoreModeToken(): Boolean =
    this == InstallerManager.Token.PlayStore ||
            this == InstallerManager.Token.RootPlayStore ||
            this == InstallerManager.Token.ShizukuPlayStore

private fun InstallerManager.Token.supportsPlayStoreMode(): Boolean =
    this == InstallerManager.Token.Internal ||
            this == InstallerManager.Token.Root ||
            this == InstallerManager.Token.Shizuku

private fun InstallerManager.Token.withPlayStoreMode(enabled: Boolean): InstallerManager.Token = when {
    this == InstallerManager.Token.Internal && enabled -> InstallerManager.Token.PlayStore
    this == InstallerManager.Token.Root && enabled -> InstallerManager.Token.RootPlayStore
    this == InstallerManager.Token.Shizuku && enabled -> InstallerManager.Token.ShizukuPlayStore
    else -> this
}

private fun InstallerManager.Token.isShizukuToken(): Boolean =
    baseInstallerToken() == InstallerManager.Token.Shizuku

@Composable
private fun AutoUninstallWarningDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_auto_uninstall_warning_title),
        description = stringResource(R.string.settings_auto_uninstall_warning_message),
        footer = {
            AppDialogActions(
                actions = listOf(
                    DialogAction(
                        text = stringResource(R.string.installer_play_store_warning_continue),
                        onClick = onConfirm
                    ),
                    DialogAction(
                        text = stringResource(android.R.string.cancel),
                        onClick = onDismiss
                    )
                )
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPadding)
        ) {
            Notice(
                text = stringResource(R.string.settings_auto_uninstall_warning_risk),
                tone = SemanticTone.Error,
                icon = Icons.Outlined.Warning
            )
        }
    }
}

/**
 * Warning shown when the user enables Play Store install-source mode.
 *
 * Recording Google Play Store as the installation source lets Play Store offer updates for the patched
 * app - accepting the update overwrites the patched APK with the stock one and loses the patches.
 */
@Composable
fun PlayStoreInstallerWarningDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.installer_play_store_warning_title),
        description = stringResource(R.string.installer_play_store_warning_message),
        footer = {
            AppDialogActions(
                actions = listOf(
                    DialogAction(
                        text = stringResource(R.string.installer_play_store_warning_continue),
                        onClick = onConfirm
                    ),
                    DialogAction(
                        text = stringResource(android.R.string.cancel),
                        onClick = onDismiss
                    )
                )
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPadding)
        ) {
            // A risk the user can avoid by turning off updates, not a failure
            Notice(
                text = stringResource(R.string.installer_play_store_warning_risk),
                tone = SemanticTone.Warning,
                icon = Icons.Outlined.Warning
            )
        }
    }
}
