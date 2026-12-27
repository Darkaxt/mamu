package app.morphe.manager.patcher.runtime

import app.morphe.manager.data.room.apps.installed.SelectionPayload
import app.morphe.manager.patcher.PatchRequest
import app.morphe.manager.patcher.patch.*
import app.morphe.manager.util.PatchSelection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest

/**
 * A source of a run, its patches copied into the run so an update of the source cannot change them.
 *
 * @param position Where the user has the source in the list, which the recipe names sources in.
 *   The order they run in is another one.
 */
internal data class FrozenPack(val request: PatchRequest.Bundle, val name: String, val version: String?,
    val seen: Set<String>, val renaming: Set<String>,
    val position: Int = 0)

internal fun appliedRecipe(selection: PatchSelection, omissions: List<PatchOmission>, packs: List<FrozenPack>): AppliedPatchRecipe {
    val byUid=packs.associateBy { it.request.uid }
    val labelled=omissions.map { it.copy(sourceName=byUid[it.patch.sourceUid]?.name,sourceVersion=byUid[it.patch.sourceUid]?.version) }
    return AppliedPatchRecipe(selection,labelled,SelectionPayload(bundles=selection.entries.sortedBy { byUid.getValue(it.key).position }.map { [uid,keys] ->
        val pack=byUid.getValue(uid)
        SelectionPayload.BundleSelection(bundleUid=uid,patches=keys.toList(),
            options=pack.request.options.filterKeys { it in keys }.mapValues { [_,values] -> values.mapValues { [_,value] -> value.toString() } },
            bundleName=pack.name,bundleVersion=pack.version)
    }),packs.associate { it.request.uid to it.seen },selection.flatMapTo(linkedSetOf()) { [uid,keys] ->
        keys.filter { it in byUid.getValue(uid).renaming }.map { PatchKey(uid,it) }
    })
}

/** Read-only before writing code for ART14+; content checked against the admitted source. */
internal suspend fun copyFrozenInput(source: File, target: File, code: Boolean=false) {
    val hash=MessageDigest.getInstance("SHA-256")
    source.inputStream().use { input -> target.outputStream().use { output ->
        if(code) check(target.setReadOnly()) { "Could not protect the owned patch source" }
        val buffer=ByteArray(65536)
        while(true) { currentCoroutineContext().ensureActive(); val n=input.read(buffer); if(n<0) break
            output.write(buffer,0,n); hash.update(buffer,0,n)
        }
    } }
    val current=MessageDigest.getInstance("SHA-256")
    source.inputStream().use { input -> val buffer=ByteArray(65536); while(true) {
        currentCoroutineContext().ensureActive(); val n=input.read(buffer); if(n<0) break; current.update(buffer,0,n)
    } }
    require(hash.digest().contentEquals(current.digest())) { "Patching input changed while copying" }
    check(target.setReadOnly()) { "Could not protect the owned patching input" }
}

/** Only a fresh run-owned tree, after actual process exit; never follow patch-created symlinks. */
internal fun discardRuntimeAttempt(directory: File) {
    val root=directory.toPath()
    if(!Files.exists(root,LinkOption.NOFOLLOW_LINKS)) return
    Files.walk(root).use { paths -> paths.forEach { if(!Files.isSymbolicLink(it)) it.toFile().setWritable(true) } }
    Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
}

/** Whether [file] holds class files the patcher JVM can load, rather than only dex. */
internal fun hasClassFiles(file: File): Boolean = runCatching {
    java.util.zip.ZipFile(file).use { zip ->
        zip.entries().asSequence().any { it.name.endsWith(".class") && !it.name.startsWith("META-INF/versions/") }
    }
}.getOrDefault(true)
