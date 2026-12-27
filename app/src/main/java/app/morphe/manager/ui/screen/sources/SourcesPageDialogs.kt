/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.sources

import app.morphe.manager.ui.model.BundleChangelogRequest

import app.morphe.manager.ui.screen.shared.BundleIcon

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import app.morphe.manager.R
import app.morphe.manager.domain.bundles.*
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.ui.screen.home.*
import app.morphe.manager.ui.screen.patcher.IncompatiblePatcherVersionDialog
import app.morphe.manager.ui.screen.shared.*
import app.morphe.manager.util.*
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.*
import com.composables.icons.materialsymbols.roundedfilled.*
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** The dialogs of the sources page, each open while its value names what it is about. */
@Stable
internal class SourcesDialogsState {
    /** The sources a delete waits on confirmation for, one from its card or several from a selection. */
    var toDelete by mutableStateOf<List<PatchBundleSource>>(emptyList())

    /**
     * Set when the user flips pre-releases on, from a card or a selection: the switch waits for
     * confirmation first, so the meaning of unstable testing builds is explained before anything changes.
     */
    var toConfirmPrerelease by mutableStateOf<List<PatchBundleSource>>(emptyList())
    var patchesOf by mutableStateOf<PatchBundleSource?>(null)
    var appsOf by mutableStateOf<PatchBundleSource?>(null)
    var needingManagerUpdate by mutableStateOf<PatchBundleSource?>(null)
    var toTrustKey by mutableStateOf<RemotePatchBundle?>(null)
    var toChangeLink by mutableStateOf<RemotePatchBundle?>(null)
    var changelogUid by mutableStateOf<Int?>(null)
}

/**
 * @param query What the page is searched for, which the patch and app lists open on.
 * @param onEnablePrerelease Moves the sources to pre-releases, once that is confirmed.
 */
@Composable
internal fun SourcesPageDialogs(
    dialogs: SourcesDialogsState,
    sources: List<PatchBundleSource>,
    metadataFetchErrors: Map<Int, Throwable>,
    query: String,
    onDelete: (List<PatchBundleSource>) -> Unit,
    onEnablePrerelease: (List<PatchBundleSource>) -> Unit
) {
    val patchBundleRepository: PatchBundleRepository = koinInject()
    val scope = rememberCoroutineScope()

    // Delete confirmation dialog: one source is shown as itself, several are listed by name
    DialogHost(target = dialogs.toDelete.takeIf { it.isNotEmpty() }) { bundles ->
        val single = bundles.singleOrNull()
        ConfirmDialog(
            title = stringResource(R.string.delete),
            message = stringResource(R.string.sources_dialog_delete_confirm_body),
            primaryText = stringResource(R.string.delete),
            subject = single?.let { bundle ->
                {
                    ConfirmSubject(name = bundle.displayTitle) { modifier ->
                        BundleIcon(bundle = bundle, modifier = modifier)
                    }
                }
            },
            accentColor = single?.let { rememberSourceHeaderColor(it) },
            items = if (single == null) {
                bundles.map { ConfirmItem(MaterialSymbols.Rounded.Folder_code, it.displayTitle) }
            } else emptyList(),
            onDismiss = { dialogs.toDelete = emptyList() },
            onConfirm = {
                dialogs.toDelete = emptyList()
                onDelete(bundles)
            }
        )
    }

    // Pre-release enable confirmation dialog, which a selection waits on as it does when deleting
    DialogHost(target = dialogs.toConfirmPrerelease.takeIf { it.isNotEmpty() }) { bundles ->
        ConfirmDialog(
            title = stringResource(R.string.sources_prerelease_warning_title),
            message = stringResource(R.string.sources_prerelease_warning_message),
            primaryText = stringResource(R.string.enable),
            isPrimaryDestructive = false,
            onDismiss = { dialogs.toConfirmPrerelease = emptyList() },
            onConfirm = {
                dialogs.toConfirmPrerelease = emptyList()
                onEnablePrerelease(bundles)
            }
        )
    }

    // New signing key confirmation dialog
    DialogHost(target = dialogs.toTrustKey) { bundle ->
        SigningKeyTrustDialog(
            bundle = bundle,
            trustedKey = bundle.signingKeyFingerprint,
            newKey = (metadataFetchErrors[bundle.uid] as? PatchBundleSignerChangedException)?.signerFingerprint,
            onTrust = {
                dialogs.toTrustKey = null
                scope.launch { patchBundleRepository.trustNewSigningKey(bundle) }
            },
            onDismiss = { dialogs.toTrustKey = null }
        )
    }

    // Link change dialog, for a source that could not download from the link it was added with
    DialogHost(target = dialogs.toChangeLink) { bundle ->
        ChangeSourceLinkDialog(
            initialValue = bundle.typedLink.bareLink(),
            onCheckUrl = { patchBundleRepository.checkRemoteUrl(it, replacing = bundle) },
            onDismissRequest = { dialogs.toChangeLink = null },
            onConfirm = { url ->
                dialogs.toChangeLink = null
                scope.launch { patchBundleRepository.changeRemoteLink(bundle, url) }
            }
        )
    }

    // Patches dialog
    DialogHost(target = dialogs.patchesOf) { src ->
        BundlePatchesDialog(
            onDismissRequest = { dialogs.patchesOf = null },
            src = src,
            initialQuery = query
        )
    }

    DialogHost(target = dialogs.appsOf) { src ->
        SourceAppsDialog(
            onDismissRequest = { dialogs.appsOf = null },
            src = src,
            initialQuery = query
        )
    }

    // Outdated manager dialog, shared with the pre-flight check done when patching starts
    DialogHost(target = dialogs.needingManagerUpdate) { bundle ->
        IncompatiblePatcherVersionDialog(
            bundleName = bundle.displayTitle,
            requiredVersion = bundle.requiredPatcherVersion.orEmpty(),
            onDismiss = { dialogs.needingManagerUpdate = null }
        )
    }

    // Changelog dialog
    BundleChangelogHost(
        request = dialogs.changelogUid?.let { BundleChangelogRequest(it) },
        sources = sources,
        onDismissRequest = { dialogs.changelogUid = null }
    )
}
