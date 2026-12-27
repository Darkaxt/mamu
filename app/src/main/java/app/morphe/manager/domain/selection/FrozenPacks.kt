package app.morphe.manager.domain.selection

import app.morphe.manager.domain.bundles.RemotePatchBundle
import app.morphe.manager.domain.repository.PatchBundleRepository
import app.morphe.manager.patcher.PatchRequest
import app.morphe.manager.patcher.patch.*
import app.morphe.manager.patcher.runtime.FrozenPack
import app.morphe.manager.patcher.runtime.copyFrozenInput
import app.morphe.manager.domain.selection.declaresPackageName
import app.morphe.manager.util.Options
import app.morphe.manager.util.PatchSelection
import kotlinx.coroutines.flow.first
import java.io.File

/** Copies the patches of [selected] into [root], refusing a source that is no longer what was selected. */
internal suspend fun freezePacks(repo: PatchBundleRepository, root: File, packageName: String,
    selected: PatchSelection, options: Options, expectedVersions: Map<Int,String?>): List<FrozenPack> {
    val snapshot=repo.bundleState.first { it is PatchBundleRepository.BundleState.Ready }
        as PatchBundleRepository.BundleState.Ready
    return freezePacks(snapshot,repo.blockedSources.value.keys,root,packageName,selected,options,expectedVersions)
}

/** One published catalogue state; source manifest getters may cache an older file's version. */
internal suspend fun freezePacks(snapshot: PatchBundleRepository.BundleState.Ready, blocked: Set<Int>,
    root: File, packageName: String, selected: PatchSelection, options: Options,
    expectedVersions: Map<Int,String?>): List<FrozenPack> {
    val order=snapshot.sources.keys.toList()
    return selected.filterValues { it.isNotEmpty() }.map { [uid, names] ->
        val source=requireNotNull(snapshot.sources[uid]) { "Patch source $uid disappeared" }
        require(source.enabled && uid !in blocked) { "Patch source $uid is no longer enabled" }
        val bundle=requireNotNull(source.patchBundle) { "Patch source $uid is unavailable" }
        val metadata=requireNotNull(snapshot.info[uid]?.takeIf { it.enabled }) { "Patch source $uid is no longer enabled" }
        require(uid !in expectedVersions || metadata.version?.takeIf { it.isNotBlank() }==expectedVersions[uid]?.takeIf { it.isNotBlank() }) { "Selected patch source $uid changed; reopen selection" }
        val file=root.resolve("bundle-$uid.jar")
        copyFrozenInput(File(bundle.patchesJar),file,code=true)
        val actual=PatchBundle(file.path).manifest
        require(actual?.version==metadata.version) {
            "Patch source $uid changed before patching (selected ${metadata.version ?: "unknown"}, copied ${actual?.version ?: "unknown"}); reopen selection"
        }
        val scoped=metadata.forPackage(packageName,null)
        // A selected patch the source no longer lists is not a reason to refuse the run: the patcher
        // omits whatever its code does not load, and the retry patches the rest
        val published=if(source is RemotePatchBundle) source.installedPublicationTime else null
        FrozenPack(PatchRequest.Bundle(uid,file.path,names,options[uid].orEmpty().filterKeys { it in names }.mapValues { [_,values] ->
            values.mapValues { [_,value] -> optionValueToJson(value) }
        },published),source.displayTitle,actual?.version,
            scoped.patches.mapTo(linkedSetOf()) { it.name },
            scoped.patches.filter { it.declaresPackageName }.mapTo(linkedSetOf()) { it.name },
            order.indexOf(uid))
    }.sortedWith(compareByDescending<FrozenPack> { it.request.publishedAt ?: Long.MIN_VALUE }.thenBy { it.request.uid })
}
