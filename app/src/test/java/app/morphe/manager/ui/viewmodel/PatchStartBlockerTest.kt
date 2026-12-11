/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.viewmodel

import app.morphe.manager.R
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PatchStartBlockerTest {
    @Test
    fun `patches at hand let patching start`() {
        assertNull(patchStartBlocker(availablePatches = 3, bundleUpdateInProgress = false, loadedPatchCount = 3))
    }

    @Test
    fun `sources still being read are loading`() {
        assertEquals(
            R.string.home_sources_are_loading,
            patchStartBlocker(availablePatches = 0, bundleUpdateInProgress = false, loadedPatchCount = null)
        )
    }

    @Test
    fun `sources read with no patches say so instead of loading for good`() {
        assertEquals(
            R.string.home_sources_no_patches,
            patchStartBlocker(availablePatches = 0, bundleUpdateInProgress = false, loadedPatchCount = 0)
        )
    }

    @Test
    fun `an update in progress is loading`() {
        assertEquals(
            R.string.home_sources_are_loading,
            patchStartBlocker(availablePatches = 3, bundleUpdateInProgress = true, loadedPatchCount = 3)
        )
    }
}
