/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.settings.system

import android.os.Build
import android.graphics.drawable.Drawable
import android.content.pm.PackageManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.domain.installer.InstallerManager
import app.morphe.manager.ui.screen.shared.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * An app offering several activities to install with, as a row unfolding them. It never picks one by
 * itself, as nothing tells which of them installs, and names the picked one while folded.
 */
@Composable
internal fun InstallerActivitiesItem(
    options: List<InstallerManager.Entry>,
    selected: InstallerManager.Token,
    onSelect: (InstallerManager.Token) -> Unit
) {
    val app = options.first()
    val picked = options.find { it.token == selected }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val activities = remember(options) {
        val namesakes = options.groupingBy { it.activityLabel }.eachCount()
        options.map { option ->
            val component = (option.token as? InstallerManager.Token.Component)?.componentName
            option.copy(
                label = option.activityLabel ?: option.label,
                // The app's row already says the rest
                description = component?.shortClassName?.takeIf { namesakes.getValue(option.activityLabel) > 1 },
                iconPackageName = null
            )
        }
    }
    val appIcon = rememberInstallerIcon(app.iconPackageName)

    RadioSelectionCard(
        // Unfolded, the picked activity carries the mark itself
        selected = picked != null && !expanded,
        onSelect = { expanded = !expanded },
        role = Role.Button,
        stateDescription = stringResource(if (expanded) R.string.expanded else R.string.collapsed),
        leadingContent = appIcon?.let { icon ->
            {
                SelectionLeadingBox(selected = picked != null && !expanded, enabled = true) {
                    Image(
                        painter = rememberDrawablePainter(drawable = icon),
                        contentDescription = null,
                        modifier = Modifier.size(Defaults.IconSize)
                    )
                }
            }
        }
    ) {
        IconTextRow(
            modifier = Modifier.weight(1f),
            leadingContent = null,
            title = app.label,
            description = picked?.activityLabel ?: app.description,
            trailingContent = { ExpandChevron(expanded = expanded) }
        )
    }
    FoldingVisibility(visible = expanded) {
        // Set in from the app's row, so they read as its own rather than as the next installers
        Column(
            modifier = Modifier.padding(start = Defaults.ContentPadding),
            verticalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall)
        ) {
            activities.forEach { activity ->
                val isSelected = activity.token == selected
                InstallerOptionItem(
                    option = activity,
                    selected = isSelected,
                    enabled = activity.availability.available,
                    onSelect = {
                        if (activity.availability.available) {
                            onSelect(activity.token)
                            expanded = false
                        }
                    },
                    stateDescription = stringResource(if (isSelected) R.string.selected else R.string.not_selected)
                )
            }
        }
    }
}

/**
 * Single installer option item in dialog.
 */
@Composable
fun InstallerOptionItem(
    option: InstallerManager.Entry,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    stateDescription: String,
    footerText: String? = null,
    footerActions: (@Composable RowScope.() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme

    // Build description with availability reason for disabled items
    val description = remember(option, enabled) {
        option.description?.takeIf { it.isNotBlank() }
    }

    val reasonResId = option.availability.reason
    val reasonText = if (!enabled && reasonResId != null) stringResource(reasonResId) else null

    val optionIcon = rememberInstallerIcon(option.iconPackageName)
    val hasCustomIcon = optionIcon != null &&
        (option.token == InstallerManager.Token.Shizuku ||
                option.token == InstallerManager.Token.ShizukuPlayStore ||
                option.token == InstallerManager.Token.PlayStore ||
                option.token == InstallerManager.Token.RootPlayStore ||
                option.token is InstallerManager.Token.Component)

    RadioSelectionCard(
        selected = selected,
        onSelect = onSelect,
        enabled = enabled,
        hasWarning = footerText != null,
        stateDescription = stateDescription,
        leadingContent = if (hasCustomIcon) {
            {
                SelectionLeadingBox(selected = selected, enabled = enabled) {
                    Image(
                        painter = rememberDrawablePainter(drawable = optionIcon),
                        contentDescription = null,
                        modifier = Modifier.size(Defaults.IconSize),
                        alpha = if (enabled) 1f else 0.4f
                    )
                }
            }
        } else null,
        footerContent = if (reasonText != null || footerText != null || footerActions != null) {
            {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall)
                ) {
                    (reasonText ?: footerText)?.let { text ->
                        val tint = if (footerText != null) {
                            SemanticTone.Warning.content
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Warning,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(12.dp)
                            )
                            Text(
                                text = text,
                                style = MaterialTheme.typography.labelSmall,
                                color = tint
                            )
                        }
                    }
                    footerActions?.let { actions ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Defaults.ContentPaddingSmall),
                            content = actions
                        )
                    }
                }
            }
        } else null
    ) {
        IconTextRow(
            modifier = Modifier.weight(1f),
            leadingContent = null,
            title = option.label,
            description = description,
            titleColor = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.38f),
            descriptionColor = if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.38f),
            trailingContent = null
        )
    }
}

@Composable
internal fun rememberInstallerIcon(packageName: String?): Drawable? {
    val context = LocalContext.current
    val icon by produceState<Drawable?>(null, context, packageName) {
        value = withContext(Dispatchers.IO) {
            packageName?.let {
                try { context.packageManager.getApplicationIcon(it) }
                catch (_: PackageManager.NameNotFoundException) { null }
            }
        }
    }
    return icon
}
