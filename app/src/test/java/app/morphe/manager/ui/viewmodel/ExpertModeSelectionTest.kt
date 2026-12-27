package app.morphe.manager.ui.viewmodel

import app.morphe.manager.domain.repository.SelectionSnapshot
import app.morphe.manager.domain.selection.KnownPatchFailure
import app.morphe.manager.domain.selection.PatchFailureContext
import app.morphe.manager.patcher.patch.*
import app.morphe.manager.domain.apk.SelectedApp
import app.morphe.patcher.patch.ApkArchitecture
import app.morphe.patcher.patch.InstallerType
import app.morphe.patcher.patch.PatchAvailability
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.*

class ExpertModeSelectionTest {
    private fun patch(name: String, default: Boolean = true) = PatchInfo(name, null, default, null, null)
    private val custom = patch("Custom")
    private val universal = patch("Universal", false)
    // Each source has its own patch: a patch name selected in two sources is kept in one only
    private val own = patch("Own")
    private val sources = listOf(1 to custom, 2 to own).map { [uid, mine] -> PatchBundleInfo.Scoped("Source $uid", "release", uid, true,
        listOf(mine, universal), listOf(mine), emptyList(), listOf(universal)) }
    private val context = PatchFailureContext("exact-apk", mapOf(1 to "release", 2 to "release"))
    private val app = SelectedApp.Installed("app", "2", 20)
    private fun editor(scope: CoroutineScope, records: List<KnownPatchFailure> = emptyList()) =
        ExpertModeSelection(scope, { _, _, _, _ -> }, MutableStateFlow(records))
    private fun open(editor: ExpertModeSelection) = editor.open(app, sources, emptySet(), emptySet(),
        mapOf(1 to setOf("Custom", "Universal"), 2 to setOf("Own")),
        mapOf(1 to mapOf("Custom" to mapOf("option" to "kept"))), emptyMap(),
        InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)

    @Test fun `hidden source keeps choices but cannot enter the run or its count`() = runBlocking {
        val editor = editor(this); open(editor)
        editor.setSourceHidden(1, false, true)
        editor.awaitVisibilityWrites()
        // The patch both sources carry moves to the shown one, the other is left out with its source
        assertEquals(mapOf(2 to setOf("Own", "Universal")), editor.runSelection)
        assertEquals(2, editor.totalSelectedCount)
        assertEquals(setOf("Custom", "Universal"), editor.patches[1])
        assertEquals("kept", editor.options[1]?.get("Custom")?.get("option"))
        editor.setSourceHidden(1, false, false); editor.awaitVisibilityWrites()
        assertEquals(3, editor.totalSelectedCount)
    }

    @Test fun `section defaults and restore preserve other source section and option values`() = runBlocking {
        val editor = editor(this); open(editor)
        editor.resetToDefault(1, setOf("Universal"))
        assertEquals(setOf("Custom"), editor.patches[1])
        assertEquals(setOf("Own"), editor.patches[2])
        editor.restoreSaved(1, setOf("Universal"))
        assertEquals(setOf("Custom", "Universal"), editor.patches[1])
        assertEquals("kept", editor.options[1]?.get("Custom")?.get("option"))
        editor.toggle(1, "Custom")
        assertFalse("Custom" in editor.patches[1].orEmpty())
        assertTrue("Own" in editor.patches[2].orEmpty())
    }

    @Test fun `a patch copied into two sources is selected in one and picking the other copy moves it`() = runBlocking {
        val copies = listOf(1, 2).map { uid -> PatchBundleInfo.Scoped("Source $uid", "release", uid, true,
            listOf(custom), listOf(custom), emptyList(), emptyList()) }
        val editor = editor(this)
        editor.open(app, copies, emptySet(), emptySet(), mapOf(1 to setOf("Custom"), 2 to setOf("Custom")),
            emptyMap(), emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        assertEquals(mapOf(1 to setOf("Custom")), editor.runSelection)
        editor.toggle(2, "Custom")
        assertEquals(mapOf(2 to setOf("Custom")), editor.runSelection)
        editor.resetToDefault(1)
        assertEquals(1, editor.totalSelectedCount)
    }

    private fun copies(vararg uids: Int, name: String = "Custom") = uids.map { uid ->
        PatchBundleInfo.Scoped("Source $uid", "release", uid, true,
            listOf(patch(name)), listOf(patch(name)), emptyList(), emptyList()) }

    private suspend fun ExpertModeSelection.hide(uid: Int, hidden: Boolean = true) {
        setSourceHidden(uid, false, hidden); awaitVisibilityWrites()
    }

    @Test fun `hiding a source moves its patches to the next one and showing it moves them back`() = runBlocking {
        val editor = editor(this)
        editor.open(app, copies(1, 2, 3), emptySet(), emptySet(), mapOf(1 to setOf("Custom")),
            emptyMap(), emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        editor.hide(1)
        assertEquals(mapOf(2 to setOf("Custom")), editor.runSelection)
        editor.hide(2)
        assertEquals(mapOf(3 to setOf("Custom")), editor.runSelection)
        editor.hide(1, false)
        assertEquals(mapOf(1 to setOf("Custom")), editor.runSelection)
        editor.hide(2, false)
        assertEquals(mapOf(1 to setOf("Custom")), editor.runSelection)
    }

    @Test fun `a patch unticked while its source was hidden stays unticked`() = runBlocking {
        val editor = editor(this)
        editor.open(app, copies(1, 2), emptySet(), emptySet(), mapOf(1 to setOf("Custom")),
            emptyMap(), emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        editor.hide(1)
        assertTrue(editor.hiddenChanges.isEmpty())
        editor.toggle(2, "Custom")
        // Saved with the run, or the source would bring the patch back in the next one
        assertEquals(mapOf(1 to emptySet()), editor.hiddenChanges)
        editor.hide(1, false)
        assertTrue(editor.runSelection.isEmpty())
        assertTrue(editor.hiddenChanges.isEmpty())
        // Never ticked at all, so hiding does not tick it either
        editor.hide(1)
        assertTrue(editor.runSelection.isEmpty())
    }

    @Test fun `showing a source hidden before the editor opened leaves one copy selected`() = runBlocking {
        val editor = editor(this)
        editor.open(app, copies(1, 2), setOf(1), emptySet(), mapOf(1 to setOf("Custom"), 2 to setOf("Custom")),
            emptyMap(), emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        // As if it had been hidden in this session
        editor.hide(1, false)
        assertEquals(mapOf(1 to setOf("Custom")), editor.runSelection)
    }

    @Test fun `a patch unticked in a later session stays unticked when its hidden source is shown`() = runBlocking {
        val editor = editor(this)
        editor.open(app, copies(1, 2), setOf(1), emptySet(), mapOf(1 to setOf("Custom"), 2 to setOf("Custom")),
            emptyMap(), emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        assertTrue(editor.hiddenChanges.isEmpty())
        editor.toggle(2, "Custom")
        assertEquals(mapOf(1 to emptySet()), editor.hiddenChanges)
        editor.hide(1, false)
        assertTrue(editor.runSelection.isEmpty())
    }

    @Test fun `a copy that failed before does not take over from a hidden source`() = runBlocking {
        val failed = KnownPatchFailure(context.apk, 2, "release", "Custom", "pattern absent")
        val editor = editor(this, listOf(failed))
        editor.open(app, copies(1, 2), emptySet(), emptySet(), mapOf(1 to setOf("Custom")),
            emptyMap(), emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        editor.hide(1)
        assertTrue(editor.runSelection.isEmpty())
    }

    @Test fun `a copy the install target rules out does not replace one it allows`() = runBlocking {
        // The first source outranks the second by its extra patch
        val ruledOut = custom.copy(availabilityResolver = { _, _ -> PatchAvailability.UNAVAILABLE })
        val copies = listOf(1 to listOf(ruledOut, own), 2 to listOf(custom)).map { [uid, patches] ->
            PatchBundleInfo.Scoped("Source $uid", "release", uid, true, patches, patches, emptyList(), emptyList()) }
        val saved = mapOf(1 to setOf("Custom", "Own"), 2 to setOf("Custom"))
        val editor = editor(this)
        editor.open(app, copies, emptySet(), emptySet(), saved,
            emptyMap(), emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        val usable = mapOf(1 to setOf("Own"), 2 to setOf("Custom"))
        assertEquals(usable, editor.runSelection)
        editor.applySet(SelectionSnapshot(saved, emptyMap()))
        assertEquals(usable, editor.runSelection)
        // Nor does it take the patch along when its source is shown again
        editor.open(app, copies, setOf(1), emptySet(), saved,
            emptyMap(), emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        editor.hide(1, false)
        assertEquals(usable, editor.runSelection)
    }

    @Test fun `clearing and reopening resets editor permissions and warning context`() = runBlocking {
        val editor = editor(this); open(editor)
        editor.allowUnsupported(); editor.setSourceHidden(1, true, true); editor.awaitVisibilityWrites()
        editor.clear()
        assertNull(editor.app); assertNull(editor.failureContext)
        assertTrue(editor.runSelection.isEmpty()); assertTrue(editor.options.isEmpty())
        assertFalse(editor.allowIncompatible)
        open(editor)
        assertEquals(3, editor.totalSelectedCount)
        assertTrue(editor.globalHiddenSources.isEmpty())
        assertEquals(context, editor.failureContext)
    }

    @Test fun `accepting one other-version patch does not make the rest recommended`() = runBlocking {
        val other = patch("Other version")
        val source = PatchBundleInfo.Scoped("Source", "release", 1, true,
            listOf(custom, other), listOf(custom), listOf(other), emptyList())
        val editor = editor(this)
        editor.open(app, listOf(source), emptySet(), emptySet(), mapOf(1 to emptySet()), emptyMap(),
            emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, false, context)
        editor.allowUnsupported()
        editor.resetToDefault(1)
        assertEquals(setOf("Custom"), editor.patches[1])
        assertTrue(editor.allowIncompatible)
    }

    @Test fun `a run opened on other versions keeps them among the recommended`() = runBlocking {
        val other = patch("Other version")
        val source = PatchBundleInfo.Scoped("Source", "release", 1, true,
            listOf(other), emptyList(), listOf(other), emptyList())
        val editor = editor(this)
        editor.open(app, listOf(source), emptySet(), emptySet(), mapOf(1 to emptySet()), emptyMap(),
            emptyMap(), InstallerType.STANDARD, ApkArchitecture.UNIVERSAL, true, context)
        editor.resetToDefault(1)
        assertEquals(setOf("Other version"), editor.patches[1])
    }
}
