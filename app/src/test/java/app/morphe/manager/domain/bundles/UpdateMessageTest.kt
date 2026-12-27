package app.morphe.manager.domain.bundles

import app.morphe.manager.R
import kotlin.test.*

/** A request that joined an update of more sources hears how its own went, not how the others did. */
class UpdateMessageTest {
    private fun message(vararg uids: Int, updated: Set<Int> = emptySet(), checked: Set<Int> = emptySet(),
        failed: Set<Int> = emptySet(), failing: Set<Int> = emptySet()) =
        updateMessage(uids.toSet(), updated, checked, failed, failing)

    @Test fun `a source that failed has said so, whatever the others did`() {
        assertNull(message(1, checked = setOf(2), failed = setOf(1)))
        assertNull(message(1, updated = setOf(2), checked = setOf(2), failed = setOf(1), failing = setOf(1)))
    }

    @Test fun `an up to date source is not called updated because another one was`() {
        assertEquals(R.string.sources_update_unavailable, message(1, updated = setOf(2), checked = setOf(1, 2)))
        assertEquals(R.string.sources_update_success, message(1, 2, updated = setOf(2), checked = setOf(1, 2)))
    }

    @Test fun `a partly failed update is no success and a known failure does not hide that the rest is up to date`() {
        assertNull(message(1, 2, updated = setOf(2), checked = setOf(2), failed = setOf(1)))
        assertEquals(R.string.sources_update_unavailable, message(1, 2, checked = setOf(2), failed = setOf(1)))
        assertNull(message(1, 2, checked = setOf(2), failed = setOf(1), failing = setOf(1)))
    }

    @Test fun `a source removed meanwhile is not reported on`() = assertNull(message(1, checked = setOf(2)))
}
