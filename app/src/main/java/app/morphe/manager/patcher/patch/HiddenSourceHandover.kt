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
            !wasShown && isShown -> show(selection, uid, after.mapTo(mutableSetOf()) { it.uid } - uid)
            else -> selection
        }
    }

    private fun hide(
        selection: Map<Int, Set<String>>,
        uid: Int,
        shown: List<PatchBundleInfo.Scoped>,
        offers: (PatchBundleInfo.Scoped) -> Set<String>
    ): Map<Int, Set<String>> {
        val result = selection.toMutableMap()
        val waiting = selection[uid].orEmpty() - shown.flatMapTo(mutableSetOf()) { selection[it.uid].orEmpty() }
        val takers = mutableMapOf<String, Int>()
        for (source in shown) {
            val names = (waiting - takers.keys) intersect offers(source)
            if (names.isEmpty()) continue
            result[source.uid] = result[source.uid].orEmpty() + names
            names.associateWithTo(takers) { source.uid }
        }
        handedOver = handedOver + (uid to takers)
        return result
    }

    private fun show(
        selection: Map<Int, Set<String>>,
        uid: Int,
        others: Set<Int>
    ): Map<Int, Set<String>> {
        // Every source each patch went through, as one that took it over may be hidden by now too
        val routes = handedOver[uid].orEmpty().keys.associateWith { name ->
            generateSequence(handedOver[uid]?.get(name)) { handedOver[it]?.get(name) }.toList()
        }
        val elsewhere = others.flatMapTo(mutableSetOf()) { selection[it].orEmpty() }
        val result = selection.mapValues { [source, names] ->
            names.filterTo(mutableSetOf()) { name ->
                val route = routes[name]
                when {
                    // Comes back unless the user unticked it where it went
                    source == uid && route != null -> name in elsewhere || name in selection[route.last()].orEmpty()
                    source == uid -> name !in elsewhere
                    else -> route == null || (source !in others && source !in route)
                }
            }
        }.filterValues { it.isNotEmpty() }
        handedOver = (handedOver - uid).mapValues { [source, takers] ->
            takers.filterKeys { source !in routes[it].orEmpty() }
        }
        return result
    }
}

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
