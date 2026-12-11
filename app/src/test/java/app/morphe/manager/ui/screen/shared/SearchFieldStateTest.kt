/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Lists match the trimmed [SearchFieldState.terms] while the field keeps what was typed, so a
 * space a keyboard leaves after a suggestion neither empties the results nor eats the next word.
 */
class SearchFieldStateTest {
    @Test
    fun `terms drop surrounding spaces and keep the typed query`() {
        val search = SearchFieldState("youtube ")
        assertEquals("youtube ", search.query)
        assertEquals("youtube", search.terms)
        assertTrue(search.isFiltering)

        search.query = "you tube"
        assertEquals("you tube", search.terms)
    }

    @Test
    fun `only spaces do not filter`() {
        val search = SearchFieldState("   ")
        assertEquals("", search.terms)
        assertFalse(search.isFiltering)
    }
}
