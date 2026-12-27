package app.morphe.manager.patcher.patch

import app.morphe.patcher.patch.ApkArchitecture
import app.morphe.patcher.patch.InstallerType

/**
 * Keeps one copy of each patch selected while a patch editor hides sources and shows them again.
 *
 * A patch several sources carry is selected in one of them only, see [oneSourcePerPatch]. When that
 * source is hidden, the next one offering the patch takes it over, or the run would silently go
 * without it. The hidden source keeps its own selection, and showing it again gives back what was
 * taken over, less what the user unticked meanwhile.
 */
internal class HiddenSourceHandover {
    /** The patches another source took over from each hidden one, with the source that did. */
    private var handedOver = emptyMap<Int, Map<String, Int>>()

    fun clear() {
        handedOver = emptyMap()
    }

    /**
     * [selection] as an editor opens with it while the sources [hidden] are hidden already. What an
     * earlier session handed over is known again by its copy in one of [shown]. What [planned]
     * still has a hidden source run was hidden since, for another app, and is handed over now.
     * [shown] and [offers] are as for [apply].
     */
    fun resume(
        selection: Map<Int, Set<String>>,
        hidden: Set<Int>,
        shown: List<PatchBundleInfo.Scoped>,
        planned: Map<Int, Set<String>>,
        offers: (PatchBundleInfo.Scoped) -> Set<String>
    ): Map<Int, Set<String>> = hidden.fold(selection) { current, uid ->
        val names = current[uid].orEmpty()
        val taken = buildMap {
            for (name in names) shown.firstOrNull { name in current[it.uid].orEmpty() }?.let { put(name, it.uid) }
        }
        val takers = takersOf((names intersect planned[uid].orEmpty()) - taken.keys, shown, offers)
        handedOver = handedOver + (uid to taken + takers)
        current.withTakenOver(takers)
    }

    /**
     * [selection] after the source [uid] was hidden or shown, which left [after] of the sources
     * [before] shown. [after] is ordered by which source takes a patch over first, and [offers]
     * gives the patches a source can have selected.
     */
    fun apply(
        selection: Map<Int, Set<String>>,
        uid: Int,
        before: List<PatchBundleInfo.Scoped>,
        after: List<PatchBundleInfo.Scoped>,
        offers: (PatchBundleInfo.Scoped) -> Set<String>
    ): Map<Int, Set<String>> {
        val wasShown = before.any { it.uid == uid }
        val isShown = after.any { it.uid == uid }
        return when {
            wasShown && !isShown -> hide(selection, uid, after, offers)
            !wasShown && isShown -> show(
                selection, uid, after.mapTo(mutableSetOf()) { it.uid } - uid,
                offered = offers(after.first { it.uid == uid })
            )
            else -> selection
        }
    }

    private fun hide(
        selection: Map<Int, Set<String>>,
        uid: Int,
        shown: List<PatchBundleInfo.Scoped>,
        offers: (PatchBundleInfo.Scoped) -> Set<String>
    ): Map<Int, Set<String>> {
        val waiting = selection[uid].orEmpty() - shown.flatMapTo(mutableSetOf()) { selection[it.uid].orEmpty() }
        val takers = takersOf(waiting, shown, offers)
        handedOver = handedOver + (uid to takers)
        return selection.withTakenOver(takers)
    }

    /** Every source [name] of the hidden [uid] went through, as one that took it over may be hidden by now too. */
    private fun route(uid: Int, name: String): List<Int> =
        generateSequence(handedOver[uid]?.get(name)) { handedOver[it]?.get(name) }.toList()

    /** Whether [name] of the hidden [uid] is still selected, in a shown source or where its route ends. */
    private fun isWanted(name: String, uid: Int, selection: Map<Int, Set<String>>, elsewhere: Set<String>) =
        name in elsewhere || name in selection[route(uid, name).last()].orEmpty()

    /**
     * What is left of the hidden sources whose patches the user unticked where they went, with
     * [shown] being the sources that are not hidden. Saved along with the shown sources, or
     * showing a hidden one later would bring such a patch back.
     */
    fun hiddenChanges(selection: Map<Int, Set<String>>, shown: Set<Int>): Map<Int, Set<String>> {
        val elsewhere = shown.flatMapTo(mutableSetOf()) { selection[it].orEmpty() }
        return (handedOver - shown).mapValues { [uid, takers] ->
            takers.keys.filterTo(mutableSetOf()) { !isWanted(it, uid, selection, elsewhere) }
        }.filterValues { it.isNotEmpty() }
            .mapValues { [uid, unticked] -> selection[uid].orEmpty() - unticked }
    }

    private fun show(
        selection: Map<Int, Set<String>>,
        uid: Int,
        others: Set<Int>,
        offered: Set<String>
    ): Map<Int, Set<String>> {
        // What the source cannot run now stays where it went, or the run would go without it
        val routes = handedOver[uid].orEmpty().keys.associateWith { route(uid, it) }
        val elsewhere = others.flatMapTo(mutableSetOf()) { selection[it].orEmpty() }
        val result = selection.mapValues { [source, names] ->
            names.filterTo(mutableSetOf()) { name ->
                val route = routes[name]
                when {
                    // Comes back unless the user unticked it where it went
                    source == uid && route != null -> name in offered && isWanted(name, uid, selection, elsewhere)
                    source == uid -> name !in elsewhere
                    else -> route == null || name !in offered || (source !in others && source !in route)
                }
            }
        }.filterValues { it.isNotEmpty() }
        handedOver = (handedOver - uid).mapValues { [source, takers] ->
            takers.filterKeys { it !in offered || source !in routes[it].orEmpty() }
        }
        return result
    }
}

/** The source taking over each of the [waiting] patches: the first of [sources] that [offers] it. */
internal fun takersOf(
    waiting: Set<String>,
    sources: List<PatchBundleInfo.Scoped>,
    offers: (PatchBundleInfo.Scoped) -> Set<String>
): Map<String, Int> = buildMap {
    for (source in sources) ((waiting - keys) intersect offers(source)).forEach { put(it, source.uid) }
}

/** This selection with each patch of [takers] selected in the source that takes it over. */
internal fun Map<Int, Set<String>>.withTakenOver(takers: Map<String, Int>): Map<Int, Set<String>> =
    toMutableMap().apply { takers.forEach { [name, uid] -> put(uid, get(uid).orEmpty() + name) } }

/** The patches of this source a run can use, less those in [failed] ("uid:name"). */
internal fun PatchBundleInfo.Scoped.selectableNames(
    allowIncompatible: Boolean,
    installerType: InstallerType,
    apkArchitecture: ApkArchitecture,
    failed: Set<String>
): Set<String> = patchSequence(allowIncompatible)
    .filter { it.lockState(installerType, apkArchitecture, false) !is PatchLockState.LockedOff }
    .map { it.name }
    .filterTo(mutableSetOf()) { "$uid:$it" !in failed }
