/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.settings.system

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import app.morphe.manager.R
import app.morphe.manager.domain.installer.InstallerManager
import app.morphe.manager.domain.installer.RootInstaller
import app.morphe.manager.ui.screen.shared.*
import app.morphe.manager.ui.viewmodel.InstallViewModel
import app.morphe.manager.ui.viewmodel.SettingsViewModel
import org.koin.compose.koinInject
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * Installer section.
 */
@Composable
fun InstallerSection(
    settingsViewModel: SettingsViewModel,
    onShowInstallerDialog: () -> Unit,
    onInstallerItemPositioned: ((Rect) -> Unit)? = null
) {
    val entry by settingsViewModel.preferredInstallerEntry.collectAsStateWithLifecycle()

    Box(
        modifier = if (onInstallerItemPositioned != null)
            Modifier.onGloballyPositioned { coords -> onInstallerItemPositioned(coords.boundsInWindow()) }
        else Modifier
    ) {
        InstallerSettingsItem(
            title = stringResource(R.string.installer_settings_title),
            entry = entry,
            onClick = onShowInstallerDialog
        )
    }
}

/**
 * Container for installer selection dialog.
 */
@Composable
fun InstallerSelectionDialogContainer(
    settingsViewModel: SettingsViewModel,
    onDismiss: () -> Unit
) {
    val primaryPreference by settingsViewModel.prefs.installerPrimary.getAsState()
    val primaryToken = remember(primaryPreference) {
        settingsViewModel.parseInstallerToken(primaryPreference)
    }

    val options by settingsViewModel.installerEntries.collectAsStateWithLifecycle()

    val afterPatching by settingsViewModel.prefs.afterPatching.getAsState()
    val rootPatchMode by settingsViewModel.prefs.rootPatchMode.getAsState()
    val noMountOnly by settingsViewModel.prefs.noMountOnly.getAsState()
    val ignoreRules by settingsViewModel.prefs.ignoreInstallTargetRules.getAsState()
    val expert by settingsViewModel.prefs.useExpertMode.getAsState()
    val magisk by produceState(false) { value = settingsViewModel.isMagisk() }
    val autoUninstallEnabled by settingsViewModel.prefs.autoUninstallWithShizuku.getAsState()

    InstallerSelectionDialog(
        options = options,
        selected = primaryToken,
        onDismiss = onDismiss,
        onConfirm = { selection ->
            settingsViewModel.confirmInstallerSelection(selection)
            onDismiss()
        },
        onOpenShizuku = settingsViewModel::openShizukuApp,
        shizukuStatus = settingsViewModel.shizukuStatus,
        onRequestShizukuPermission = settingsViewModel::requestShizukuPermission,
        afterPatching = afterPatching,
        onAfterPatchingChange = settingsViewModel::setAfterPatching,
        rootPatchMode = rootPatchMode.takeIf { settingsViewModel.isDeviceRooted() },
        onRootPatchModeChange = settingsViewModel::setRootPatchMode,
        noMountOnly = noMountOnly,
        onNoMountOnlyChange = if (magisk) null else { enabled -> settingsViewModel.setNoMountOnly(enabled); Unit },
        ignoreTargetRules = ignoreRules,
        onIgnoreTargetRulesChange = if (!expert) null else { enabled -> settingsViewModel.setIgnoreInstallTargetRules(enabled); Unit },
        autoUninstallEnabled = autoUninstallEnabled,
        onAutoUninstallToggle = settingsViewModel::setAutoUninstallWithShizuku
    )
}

/**
 * Installer settings item.
 */
@Composable
private fun InstallerSettingsItem(
    title: String,
    entry: InstallerManager.Entry,
    onClick: () -> Unit
) {
    val entryIcon = rememberInstallerIcon(entry.iconPackageName)
    val availabilityReasonText = entry.availability.reason?.let { stringResource(it) }

    // Build supporting text from description and availability reason
    val supportingText = remember(entry, availabilityReasonText) {
        buildList {
            if (entry.token is InstallerManager.Token.Component) {
                add(listOfNotNull(entry.label, entry.activityLabel).joinToString(" • "))
            } else {
                entry.description?.takeIf { it.isNotBlank() }?.let { add(it) }
            }
            availabilityReasonText?.let { add(it) }
        }.joinToString("\n")
    }

    SettingsItem(
        onClick = onClick,
        leadingContent = {
            if (entryIcon != null &&
                (entry.token == InstallerManager.Token.Shizuku ||
                        entry.token == InstallerManager.Token.ShizukuPlayStore ||
                        entry.token == InstallerManager.Token.PlayStore ||
                        entry.token == InstallerManager.Token.RootPlayStore ||
                        entry.token is InstallerManager.Token.Component)
            ) {
                Image(
                    painter = rememberDrawablePainter(drawable = entryIcon),
                    contentDescription = null,
                    modifier = Modifier.size(Defaults.IconSize),
                    alpha = if (entry.availability.available) 1f else 0.4f
                )
            } else {
                ThemedIcon(icon = Icons.Outlined.Android)
            }
        },
        title = title,
        subtitle = supportingText.takeIf { it.isNotEmpty() }
    )
}

/**
 * Dialog shown when user's preferred installer (Shizuku/Root) is unavailable.
 */
@Composable
fun InstallerUnavailableDialog(
    state: InstallViewModel.InstallerUnavailableState,
    onOpenApp: () -> Unit,
    onRetry: () -> Unit,
    onUseFallback: () -> Unit,
    onDismiss: () -> Unit
) {
    val installerName = when (state.installerToken) {
        InstallerManager.Token.Shizuku -> stringResource(R.string.home_app_info_install_type_shizuku)
        InstallerManager.Token.ShizukuPlayStore -> stringResource(R.string.home_app_info_install_type_shizuku_play_store)
        InstallerManager.Token.Root -> stringResource(R.string.home_app_info_install_type_root)
        InstallerManager.Token.RootPlayStore -> stringResource(R.string.home_app_info_install_type_root_play_store)
        else -> stringResource(R.string.home_app_info_install_type_system_installer)
    }

    val reasonText = state.reason?.let { stringResource(it) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.installer_unavailable_title, installerName),
        description = stringResource(R.string.installer_unavailable_message, installerName),
        footer = {
            AppDialogActions(
                actions = buildList {
                    // Primary action - Retry
                    add(
                        DialogAction(
                            text = stringResource(R.string.retry),
                            onClick = onRetry
                        )
                    )

                    // Secondary action - Open app (if available)
                    if (state.canOpenApp) {
                        add(
                            DialogAction(
                                text = when (state.installerToken) {
                                    InstallerManager.Token.Shizuku -> stringResource(R.string.installer_action_open_shizuku)
                                    InstallerManager.Token.ShizukuPlayStore -> stringResource(R.string.installer_action_open_shizuku)
                                    else -> stringResource(R.string.open)
                                },
                                onClick = onOpenApp,
                                emphasis = DialogActionEmphasis.Filled
                            )
                        )
                    }

                    // Fallback option
                    add(
                        DialogAction(
                            text = stringResource(R.string.installer_use_standard),
                            onClick = onUseFallback
                        )
                    )

                    // Cancel
                    add(
                        DialogAction(
                            text = stringResource(android.R.string.cancel),
                            onClick = onDismiss
                        )
                    )
                },
                layout = DialogButtonLayout.Vertical
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPadding)
        ) {
            // Error reason badge
            if (reasonText != null) {
                Notice(
                    text = reasonText,
                    tone = SemanticTone.Error,
                    icon = Icons.Outlined.Warning
                )
            }

            // Shizuku-specific hint
            if (state.canOpenApp &&
                (state.installerToken == InstallerManager.Token.Shizuku ||
                        state.installerToken == InstallerManager.Token.ShizukuPlayStore)
            ) {
                Notice(
                    text = stringResource(R.string.installer_unavailable_shizuku_hint),
                    tone = SemanticTone.Primary
                )
            }
        }
    }
}

/**
 * Dialog shown to root device users before patching to choose between root mount mode and
 * standard install mode.
 *
 * The patch mode is the install target patches declare their availability against, so it decides
 * which of them can run at all:
 * - **Root Mount** replaces the stock APK in-place via bind-mount, so the original Google services
 *   remain available and patches that bridge them declare themselves unavailable here.
 * - **Standard Install** produces a separate app, where those same patches are required instead.
 *
 * Because of this, the choice cannot be deferred to after patching. The user must decide now so
 * the correct set of patches is applied.
 */
@Composable
fun PrePatchInstallerDialog(
    packageName: String?,
    onSelectMount: () -> Unit,
    onSelectStandard: () -> Unit,
    onDismiss: () -> Unit
) {
    AppDialog(
        onDismissRequest = onDismiss,
        accentColor = rememberAppColor(packageName),
        title = stringResource(R.string.root_pre_patch_installer_title),
        description = stringResource(R.string.root_pre_patch_installer_description),
        footer = {
            AppDialogButtonRow(
                primaryText = stringResource(android.R.string.cancel),
                onPrimaryClick = onDismiss
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPadding)
        ) {
            // Root Mount option
            SettingsItem(
                onClick = onSelectMount,
                icon = Icons.Outlined.Link,
                title = stringResource(R.string.root_pre_patch_installer_mount_title),
                subtitle = stringResource(R.string.root_pre_patch_installer_mount_description),
                showBorder = true
            )

            ModuleUnmountNotice()

            // Standard Install option
            SettingsItem(
                onClick = onSelectStandard,
                icon = Icons.Outlined.InstallMobile,
                title = stringResource(R.string.root_pre_patch_installer_standard_title),
                subtitle = stringResource(R.string.root_pre_patch_installer_standard_description),
                showBorder = true
            )

            // Info hint
            Notice(
                text = stringResource(R.string.root_pre_patch_installer_hint),
                tone = SemanticTone.Primary,
                icon = Icons.Outlined.Info
            )
        }
    }
}

/**
 * Warns that a root manager hiding module mounts from an app also hides the patched APK from it.
 * Magisk never does, so the warning stays off there once root is known to come from it.
 */
@Composable
internal fun ModuleUnmountNotice(visible: Boolean = true) {
    val rootInstaller: RootInstaller = koinInject()
    val isMagisk by produceState<Boolean?>(null) { value = rootInstaller.isMagisk() }

    AnimatedVisibility(
        visible = visible && isMagisk == false,
        enter = Animations.expandFadeEnter,
        exit = Animations.shrinkFadeExit
    ) {
        Notice(
            text = stringResource(R.string.root_mount_module_unmount_warning),
            tone = SemanticTone.Warning,
            icon = Icons.Outlined.Warning
        )
    }
}
