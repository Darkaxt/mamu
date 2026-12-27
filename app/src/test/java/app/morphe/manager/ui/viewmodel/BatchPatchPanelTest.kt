package app.morphe.manager.ui.viewmodel

import app.morphe.manager.domain.selection.KnownPatchFailure
import app.morphe.manager.domain.selection.PatchFailureContext
import app.morphe.manager.domain.selection.sourceFailureCounts
import app.morphe.manager.patcher.patch.*
import app.morphe.manager.util.PatchSelection
import app.morphe.patcher.patch.ApkArchitecture
import app.morphe.patcher.patch.InstallerType
import app.morphe.patcher.patch.PatchAvailability
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentSetOf
import kotlin.test.*

class BatchPatchPanelTest {
    private fun patch(name: String) = PatchInfo(name, "Description", false,
        persistentListOf(CompatiblePackage("app", persistentSetOf("2"))), null)
    private fun bundle(uid: Int) = PatchBundleInfo.Scoped("Source $uid", "release", uid, true,
        patches = listOf(patch("Same")), compatible = listOf(patch("Same")),
        incompatible = emptyList(), universal = emptyList())
    private fun editor(planned: PatchSelection = emptyMap()) = BatchPatchEdit("item", "app", "app", "App",
        bundles = listOf(bundle(1), bundle(2)),
        savedSelection = mapOf(1 to setOf("Same"), 2 to setOf("Same")),
        newPatches = emptyMap(), initialOptions = mapOf(1 to mapOf("Same" to mapOf("option" to "saved"))),
        installerType = InstallerType.STANDARD, apkArchitecture = ApkArchitecture.UNIVERSAL,
        allowIncompatible = false, version = "2", versionCode = 20, plannedSelection = planned)

    @Test fun `hide removes source from run while unhide restores choices and options`() {
        val edit = editor()
        edit.setSourceHidden(1, false, true)
        assertEquals(mapOf(2 to setOf("Same")), edit.runSelection)
        assertEquals("saved", edit.options[1]?.get("Same")?.get("option"))
        assertEquals(setOf("Same"), edit.selection[1])
        assertEquals(2, edit.allPatchesInfo.size) // hidden source remains recoverable
        edit.setSourceHidden(1, false, false)
        assertEquals(mapOf(1 to setOf("Same")), edit.runSelection)
    }

    @Test fun `a patch unticked while its source was hidden stays unticked`() {
        val edit = editor()
        edit.setSourceHidden(1, false, true)
        assertTrue(edit.hiddenChanges.isEmpty())
        edit.togglePatch(2, "Same")
        assertEquals(mapOf(1 to emptySet()), edit.hiddenChanges)
        edit.setSourceHidden(1, false, false)
        assertTrue(edit.runSelection.isEmpty())
        assertTrue(edit.hiddenChanges.isEmpty())
    }

    private fun hiddenFirst(planned: PatchSelection, saved: PatchSelection) = BatchPatchEdit("item", "app", "app", "App",
        listOf(bundle(1), bundle(2)), savedSelection = saved, newPatches = emptyMap(), initialOptions = emptyMap(),
        installerType = InstallerType.STANDARD, apkArchitecture = ApkArchitecture.UNIVERSAL, allowIncompatible = false,
        version = "2", versionCode = 20, initialGlobalHidden = setOf(1), plannedSelection = planned)

    @Test fun `a patch unticked in a later edit stays unticked when its hidden source is shown`() {
        val edit = hiddenFirst(planned = mapOf(2 to setOf("Same")), saved = mapOf(1 to setOf("Same"), 2 to setOf("Same")))
        assertEquals(mapOf(2 to setOf("Same")), edit.runSelection)
        edit.togglePatch(2, "Same")
        assertEquals(mapOf(1 to emptySet()), edit.hiddenChanges)
        edit.setSourceHidden(1, true, false)
        assertTrue(edit.runSelection.isEmpty())
    }

    @Test fun `a source hidden while editing another app hands its patches over when the editor opens`() {
        val queued = mapOf(1 to setOf("Same"))
        val edit = hiddenFirst(planned = queued, saved = queued)
        assertEquals(mapOf(2 to setOf("Same")), edit.runSelection)
        assertTrue(edit.hiddenChanges.isEmpty())
        edit.setSourceHidden(1, true, false)
        assertEquals(queued, edit.runSelection)
        // Saved for the hidden source without being queued, so it is not picked for the run
        assertTrue(hiddenFirst(planned = emptyMap(), saved = queued).runSelection.isEmpty())
    }

    @Test fun `a source emptied in an earlier edit stays empty and its change is kept until it is shown`() {
        val edit = BatchPatchEdit("item", "app", "app", "App", listOf(bundle(1), bundle(2)),
            savedSelection = mapOf(1 to setOf("Same"), 2 to setOf("Same")), newPatches = emptyMap(),
            initialOptions = emptyMap(), installerType = InstallerType.STANDARD,
            apkArchitecture = ApkArchitecture.UNIVERSAL, allowIncompatible = false, version = "2", versionCode = 20,
            initialHidden = setOf(1), initialSelection = emptyMap(), earlierHiddenChanges = mapOf(1 to emptySet()))
        assertTrue(edit.runSelection.isEmpty())
        assertEquals(mapOf(1 to emptySet()), edit.hiddenChanges)
        edit.setSourceHidden(1, false, false)
        assertTrue(edit.runSelection.isEmpty())
        assertTrue(edit.hiddenChanges.isEmpty())
    }

    @Test fun `a copy the install target rules out does not replace one it allows`() {
        val ruledOut = patch("Same").copy(availabilityResolver = { _, _ -> PatchAvailability.UNAVAILABLE })
        val first = listOf(ruledOut, patch("Other"))
        fun edit(hidden: Set<Int>) = BatchPatchEdit("item", "app", "app", "App",
            listOf(PatchBundleInfo.Scoped("Source 1", "release", 1, true, first, first, emptyList(), emptyList()), bundle(2)),
            initialHidden = hidden,
            savedSelection = mapOf(1 to setOf("Same", "Other"), 2 to setOf("Same")), newPatches = emptyMap(),
            initialOptions = emptyMap(), installerType = InstallerType.STANDARD,
            apkArchitecture = ApkArchitecture.UNIVERSAL, allowIncompatible = false, version = "2", versionCode = 20)
        val usable = mapOf(1 to setOf("Other"), 2 to setOf("Same"))
        assertEquals(usable, edit(hidden = emptySet()).runSelection)
        // Nor does it take the patch along when its source is shown again
        val reopened = edit(hidden = setOf(1))
        reopened.setSourceHidden(1, false, false)
        assertEquals(usable, reopened.runSelection)
    }

    @Test fun `global and app hides compose and never revive an all hidden run`() {
        val edit = editor()
        edit.setSourceHidden(1, false, true)
        edit.setSourceHidden(1, true, true)
        edit.setSourceHidden(2, true, true)
        assertTrue(edit.runSelection.isEmpty())
        assertEquals(0, edit.totalSelectedCount)
        assertFalse(edit.hasMultipleBundles)
        edit.setSourceHidden(1, false, false)
        assertTrue(edit.runSelection.isEmpty()) // global hide still applies
        edit.setSourceHidden(1, true, false)
        assertEquals(mapOf(1 to setOf("Same")), edit.runSelection)
    }

    @Test fun `the source the queue took a patch from keeps it when the editor opens`() {
        val edit = editor(planned = mapOf(2 to setOf("Same")))
        assertEquals(mapOf(2 to setOf("Same")), edit.runSelection)
    }

    @Test fun `same label is selected in one source and picking the other copy moves it`() {
        val edit = editor()
        assertEquals(mapOf(1 to setOf("Same")), edit.runSelection)
        edit.togglePatch(2, "Same")
        assertEquals(mapOf(2 to setOf("Same")), edit.runSelection)
        edit.togglePatch(2, "Same")
        assertTrue(edit.runSelection.isEmpty())
        assertEquals("2", edit.version)
        assertEquals(20L, edit.versionCode)
    }
    private fun sectionEditor(): BatchPatchEdit {
        // Each source has its own patches: a name selected in two sources is kept in one only
        val bundles = listOf(1 to "", 2 to " 2").map { [uid, suffix] ->
            val custom = patch("Custom$suffix").copy(include = true)
            val universal = PatchInfo("Universal$suffix", null, false, null, null)
            PatchBundleInfo.Scoped("Source $uid", "release", uid, true,
            patches = listOf(custom, universal), compatible = listOf(custom), incompatible = emptyList(), universal = listOf(universal))
        }
        return BatchPatchEdit("section", "app", "app", "App", bundles,
            savedSelection = mapOf(1 to setOf("Custom", "Universal"), 2 to setOf("Custom 2", "Universal 2")),
            newPatches = emptyMap(), initialOptions = mapOf(1 to mapOf("Custom" to mapOf("option" to "kept"))),
            installerType = InstallerType.STANDARD, apkArchitecture = ApkArchitecture.UNIVERSAL,
            allowIncompatible = false, version = "2", versionCode = 20)
    }

    @Test fun `section defaults restore and copy preserve other sections sources and options`() {
        val edit = sectionEditor()
        edit.resetToDefault(1, setOf("Universal"))
        assertEquals(setOf("Custom"), edit.selection[1])
        assertEquals(setOf("Custom 2", "Universal 2"), edit.selection[2])
        edit.restoreSaved(1, setOf("Universal"))
        assertEquals(setOf("Custom", "Universal"), edit.selection[1])
        edit.applyCopy(1, CopiedSelection(setOf("Unrelated"), emptyMap()), setOf("Universal"))
        assertEquals(setOf("Custom"), edit.selection[1])
        assertEquals("kept", edit.options[1]?.get("Custom")?.get("option"))
        edit.resetToDefault(1, setOf("Custom"))
        assertEquals(setOf("Custom"), edit.selection[1])
    }

    @Test fun `multi source universal section retains independent two step enable state`() {
        val edit = sectionEditor()
        fun shown(uid: Int) = edit.allPatchesInfo.first { it.first.uid == uid }.second.filter { it.first.isUniversal }
        for (uid in listOf(1, 2)) edit.deselectAll(uid, shown(uid))
        for (uid in listOf(1, 2)) edit.selectAll(uid, shown(uid))
        for (uid in listOf(1, 2)) {
            assertTrue(edit.selection[uid].orEmpty().none { it.startsWith("Universal") })
            assertFalse(edit.selectAllHoldsUniversal(uid, shown(uid)))
        }
        assertTrue(edit.selectAllHoldsUniversal(1, edit.allPatchesInfo.first { it.first.uid == 1 }.second))
        for (uid in listOf(1, 2)) edit.selectAll(uid, shown(uid))
        assertEquals(setOf("Custom", "Universal"), edit.selection[1])
        assertEquals(setOf("Custom 2", "Universal 2"), edit.selection[2])
    }

    @Test fun `known failure is deselected on entry while duplicate source stays independent and deliberate retry works`() {
        val context = PatchFailureContext("app|2|20|arm64|sha", mapOf(1 to "one", 2 to "two"))
        val records = listOf(KnownPatchFailure(context.apk, 1, "one", "Same", "pattern absent"))
        val edit = BatchPatchEdit("item", "app", "app", "App", listOf(bundle(1), bundle(2)),
            savedSelection = mapOf(1 to setOf("Same"), 2 to setOf("Same")), newPatches = emptyMap(), initialOptions = emptyMap(),
            installerType = InstallerType.STANDARD, apkArchitecture = ApkArchitecture.UNIVERSAL, allowIncompatible = false,
            version = "2", versionCode = 20, failureContext = context, knownFailureRecords = records)
        assertEquals(emptySet(), edit.selection[1].orEmpty())
        assertEquals(setOf("Same"), edit.selection[2])
        edit.togglePatch(1, "Same")
        assertEquals(setOf("Same"), edit.selection[1])
        edit.togglePatch(1, "Same")
        assertEquals(emptySet(), edit.selection[1].orEmpty())
        assertEquals(mapOf(1 to 1), sourceFailureCounts(records, mapOf(1 to setOf("Other"))))
        edit.setSourceHidden(1, true, true)
        assertTrue(sourceFailureCounts(records, edit.runSelection).isEmpty())
    }

}
