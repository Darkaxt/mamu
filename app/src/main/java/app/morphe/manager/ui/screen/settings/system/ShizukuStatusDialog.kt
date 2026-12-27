/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.settings.system

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.domain.installer.SessionInstaller
import app.morphe.manager.domain.installer.ShizukuEnvironment
import app.morphe.manager.ui.screen.shared.*

/** What stands between Shizuku and an install, with the ways out of it. [status] is null until first read. */
@Composable
internal fun ShizukuStatusDialog(
    status: SessionInstaller.ShizukuStatus?,
    onOpenShizuku: (() -> Boolean)?,
    onRequestPermission: (() -> Boolean)?,
    onDismiss: () -> Unit
) {
    val issueText = status?.availability?.reason?.let { stringResource(it) }

    AppDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.installer_shizuku_status_title),
        footer = {
            AppDialogActions(
                actions = buildList {
                    if (status != null &&
                        status.installed &&
                        status.running &&
                        !status.permissionGranted &&
                        onRequestPermission != null
                    ) {
                        add(
                            DialogAction(
                                text = stringResource(R.string.installer_shizuku_request_permission),
                                onClick = { runCatching { onRequestPermission.invoke() } },
                                icon = Icons.Outlined.Key
                            )
                        )
                    }

                    if (onOpenShizuku != null) {
                        add(
                            DialogAction(
                                text = stringResource(R.string.installer_action_open_shizuku),
                                onClick = { runCatching { onOpenShizuku.invoke() } },
                                icon = Icons.AutoMirrored.Outlined.OpenInNew,
                                emphasis = DialogActionEmphasis.Outlined
                            )
                        )
                    }

                    add(
                        DialogAction(
                            text = stringResource(R.string.close),
                            onClick = onDismiss,
                            emphasis = DialogActionEmphasis.Outlined
                        )
                    )
                },
                layout = DialogButtonLayout.Vertical
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (status != null) {
                Notice(
                    text = if (status.availability.available) {
                        stringResource(R.string.installer_shizuku_status_ready)
                    } else {
                        stringResource(R.string.installer_shizuku_status_issue)
                    },
                    tone = if (status.availability.available) SemanticTone.Success else SemanticTone.Warning,
                    icon = if (status.availability.available) Icons.Outlined.CheckCircle else Icons.Outlined.Warning
                )

                if (issueText != null) {
                    Notice(
                        text = issueText,
                        tone = SemanticTone.Primary,
                        icon = Icons.Outlined.Info
                    )
                }

                if (status.installed) {
                    InfoPanel {
                        InfoRow(
                            icon = Icons.Outlined.Tune,
                            label = stringResource(R.string.installer_shizuku_status_mode),
                            value = when (status.flavor) {
                                ShizukuEnvironment.Flavor.Shizuku -> stringResource(R.string.home_app_info_install_type_shizuku)
                                ShizukuEnvironment.Flavor.ShizukuPlus -> "Shizuku+"
                                ShizukuEnvironment.Flavor.Sui -> "Sui"
                            }
                        )
                        SettingsDivider()
                        InfoRow(
                            icon = Icons.Outlined.Verified,
                            label = stringResource(R.string.installer_shizuku_status_supported),
                            value = statusYesNo(status.supported)
                        )
                        SettingsDivider()
                        InfoRow(
                            icon = Icons.Outlined.PlayCircle,
                            label = stringResource(R.string.installer_shizuku_status_running),
                            value = statusYesNo(status.running)
                        )
                        SettingsDivider()
                        InfoRow(
                            icon = Icons.Outlined.Key,
                            label = stringResource(R.string.installer_shizuku_status_permission),
                            value = if (status.permissionGranted) {
                                stringResource(R.string.installer_shizuku_status_granted)
                            } else {
                                stringResource(R.string.installer_shizuku_status_missing)
                            }
                        )
                        status.packageName?.let { provider ->
                            SettingsDivider()
                            InfoRow(
                                icon = Icons.Outlined.Widgets,
                                label = stringResource(R.string.installer_shizuku_status_provider),
                                value = provider
                            )
                        }
                    }
                }
            } else {
                CircularProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(16.dp)
                )
            }
        }
    }
}

@Composable
private fun statusYesNo(value: Boolean): String =
    if (value) {
        stringResource(R.string.yes)
    } else {
        stringResource(R.string.no)
    }
