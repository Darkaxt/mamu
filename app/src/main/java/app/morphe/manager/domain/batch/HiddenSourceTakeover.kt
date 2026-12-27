package app.morphe.manager.domain.batch

import app.morphe.manager.domain.selection.PatchSelectionUtils.applyAvailability
import app.morphe.manager.domain.selection.declaresPackageName
import app.morphe.manager.domain.selection.preserveKnownFailureChoices
import app.morphe.manager.patcher.patch.PatchBundleInfo
import app.morphe.manager.patcher.patch.PatchBundleInfo.Extensions.patchesByName
import app.morphe.manager.patcher.patch.patchSourceDisplayOrder
import app.morphe.manager.patcher.patch.selectableNames
import app.morphe.manager.patcher.patch.takersOf
import app.morphe.manager.patcher.patch.withTakenOver
import app.morphe.patcher.patch.ApkArchitecture
import app.morphe.patcher.patch.InstallerType

/**
 * This item with only the sources in [offered], where the first one that can take over a patch of
 * a source no longer among them does, as the patch editor has it. A source is hidden for every
 * queued app at once, and the others would silently be patched without what they took from it.
 */
internal fun BatchPatchItem.handedOver(
    offered: List<PatchBundleInfo.Scoped>,
    installerType: InstallerType,
    apkArchitecture: ApkArchitecture,
    failed: Set<String>
): BatchPatchItem {
    val uids = offered.mapTo(mutableSetOf()) { it.uid }
    val kept = selection.filterKeys { it in uids }
    val refs = bundles.filter { it.uid in uids }
    val orphaned = selection.filterKeys { it !in uids }.values.flatten().toSet() - kept.values.flatten().toSet()
    if (orphaned.isEmpty()) return copy(selection = kept, bundles = refs)

    val ranked = offered.sortedWith(patchSourceDisplayOrder(packageName, version))
    val takers = takersOf(orphaned, ranked) {
        it.selectableNames(forceVersionMismatch, installerType, apkArchitecture, failed)
    }
    val merged = kept.withTakenOver(takers)
    val planned = refs.mapTo(mutableSetOf()) { it.uid }
    return copy(
        selection = merged
            .applyAvailability(installerType, apkArchitecture, offered.patchesByName())
            .preserveKnownFailureChoices(merged, failed),
        // The editor still offers the hidden source back with what was picked from it
        resolvedSelection = resolvedSelection ?: selection,
        bundles = refs + ranked.filter { it.uid in takers.values && it.uid !in planned }.map { it.toRef() }
    )
}

internal fun PatchBundleInfo.Scoped.toRef() = BatchBundleRef(
    uid = uid,
    name = name,
    version = version,
    patchNames = patches.mapTo(mutableSetOf()) { it.name },
    renamingPatchNames = patches
        .filter { it.declaresPackageName }
        .mapTo(mutableSetOf()) { it.name },
    otherBuildPatchNames = otherBuildPatches
)
