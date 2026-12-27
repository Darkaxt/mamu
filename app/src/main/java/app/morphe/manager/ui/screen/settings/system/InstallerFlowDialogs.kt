/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.settings.system

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.morphe.manager.R
import app.morphe.manager.ui.screen.shared.ConfirmDialog
import app.morphe.manager.ui.viewmodel.InstallViewModel

/**
 * Renders the installer-selection, installer-unavailable and mount downgrade dialogs driven by
 * [InstallViewModel] state. Called from any screen that triggers an install
 * ([app.morphe.manager.ui.screen.HomeScreen], [ApkManagementDialog], etc.).
 *
 * Lives in this package because the two dialogs it composes are defined here.
 */
@Composable
fun InstallerFlowDialogs(
    installViewModel: InstallViewModel
) {
    installViewModel.installerUnavailableDialog?.let { dialogState ->
        InstallerUnavailableDialog(
            state = dialogState,
            onOpenApp = installViewModel::openInstallerApp,
            onRetry = installViewModel::retryWithPreferredInstaller,
            onUseFallback = installViewModel::proceedWithFallbackInstaller,
            onDismiss = installViewModel::dismissInstallerUnavailableDialog
        )
    }

    MountDowngradeDialog(installViewModel)

    if (installViewModel.showInstallerSelectionDialog) {
        val options by installViewModel.installerOptions.collectAsStateWithLifecycle()
        InstallerSelectionDialog(
            options = options,
            selected = installViewModel.getPrimaryInstallerToken(),
            onDismiss = installViewModel::dismissInstallerSelectionDialog,
            onConfirm = installViewModel::proceedWithSelectedInstaller,
            onOpenShizuku = installViewModel::openShizukuApp,
            shizukuStatus = installViewModel.shizukuStatus,
            onRequestShizukuPermission = installViewModel::requestShizukuPermission
        )
    }
}

/** Asks before a mount install puts an older stock version over a newer one. */
@Composable
fun MountDowngradeDialog(installViewModel: InstallViewModel) {
    installViewModel.mountDowngradeDialog?.let { dialogState ->
        ConfirmDialog(
            title = stringResource(R.string.mount_downgrade_title),
            message = stringResource(
                R.string.mount_downgrade_message,
                dialogState.label,
                dialogState.installedVersion,
                dialogState.stockVersion
            ),
            primaryText = stringResource(R.string.continue_),
            onConfirm = { installViewModel.answerMountDowngrade(proceed = true) },
            onDismiss = { installViewModel.answerMountDowngrade(proceed = false) },
            notice = stringResource(R.string.mount_downgrade_notice)
        )
    }
}
