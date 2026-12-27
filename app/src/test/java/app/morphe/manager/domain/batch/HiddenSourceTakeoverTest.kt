package app.morphe.manager.domain.batch

import app.morphe.manager.patcher.patch.CompatiblePackage
import app.morphe.manager.patcher.patch.PatchBundleInfo
import app.morphe.manager.patcher.patch.PatchInfo
import app.morphe.manager.util.PatchSelection
import app.morphe.patcher.patch.ApkArchitecture
import app.morphe.patcher.patch.InstallerType
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlin.test.*

/** Hiding a source from one queued app takes it from the others too, which must not lose its patches. */
class HiddenSourceTakeoverTest {
    private fun source(uid: Int, vararg names: String): PatchBundleInfo.Scoped {
        val patches = names.map { name ->
            PatchInfo(name, null, false, persistentListOf(CompatiblePackage("app", persistentSetOf("2"))), null)
        }
        return PatchBundleInfo.Scoped("Source $uid", "release", uid, true, patches, patches, emptyList(), emptyList())
    }

    private fun item(selection: PatchSelection, vararg sources: PatchBundleInfo.Scoped) = BatchPatchItem(
        target = BatchTarget("app"), appName = "App", source = null, selection = selection, options = emptyMap(),
        bundles = sources.map { it.toRef() }, state = BatchItemState.READY)

    private fun BatchPatchItem.handedOver(offered: List<PatchBundleInfo.Scoped>, failed: Set<String> = emptySet()) =
        handedOver(offered, InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, failed)

    @Test fun `the next source takes over what the hidden one leaves`() {
        val [first, second] = listOf(source(1, "Shared", "Own"), source(2, "Shared"))
        val queued = item(mapOf(1 to setOf("Shared", "Own")), first)
        val settled = queued.handedOver(listOf(second))
        assertEquals(mapOf(2 to setOf("Shared")), settled.selection)
        assertEquals(listOf(2), settled.bundles.map { it.uid })
        assertEquals(queued.selection, settled.resolvedSelection)
    }

    @Test fun `nothing changes while every source is offered`() {
        val [first, second] = listOf(source(1, "Shared"), source(2, "Shared"))
        val queued = item(mapOf(1 to setOf("Shared")), first)
        assertEquals(queued, queued.handedOver(listOf(first, second)))
    }

    @Test fun `a patch another source already has is not selected twice`() {
        val [first, second, third] = listOf(source(1, "Shared"), source(2, "Other"), source(3, "Shared"))
        val queued = item(mapOf(1 to setOf("Shared"), 2 to setOf("Other")), first, second)
        assertEquals(mapOf(2 to setOf("Other"), 3 to setOf("Shared")), queued.handedOver(listOf(second, third)).selection)
        val both = item(mapOf(1 to setOf("Shared"), 3 to setOf("Shared")), first, third)
        assertEquals(mapOf(3 to setOf("Shared")), both.handedOver(listOf(second, third)).selection)
    }

    @Test fun `a copy that failed before does not take over`() {
        val [first, second] = listOf(source(1, "Shared"), source(2, "Shared"))
        val settled = item(mapOf(1 to setOf("Shared")), first).handedOver(listOf(second), failed = setOf("2:Shared"))
        assertTrue(settled.selection.isEmpty())
        assertTrue(settled.bundles.isEmpty())
    }
}
