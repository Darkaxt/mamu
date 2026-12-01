package app.morphe.manager.domain.bundles

/**
 * What an update says about the sources that failed in it.
 *
 * Sources come and go upstream (deleted, taken down, rate limited, publishing broken metadata) and
 * the last version they delivered stays in use, so nothing can be done about one failing. While
 * any source of the update succeeds, failures stay quiet: source management still marks them.
 * Only an update where none succeeds, which points at the network or Mamu, is reported, and of
 * that only the sources that were not failing before, so a broken one does not alert each time.
 *
 * @property reported The sources the home screen names: none while any source succeeded, else the
 *   ones that were not failing before.
 * @property stillFailing The sources to remember as failing until an update of theirs succeeds.
 */
internal data class UpdateFailureReport(val reported: Set<Int>, val stillFailing: Set<Int>)

/**
 * @param failed The sources that failed in this update.
 * @param checked The sources this update reached, whether or not they had anything newer.
 * @param knownFailing The sources failing as of the update before.
 * @param existing Every source there is, so a deleted one is not remembered.
 */
internal fun updateFailureReport(
    failed: Set<Int>,
    checked: Set<Int>,
    knownFailing: Set<Int>,
    existing: Set<Int>
) = UpdateFailureReport(
    reported = if (checked.isNotEmpty()) emptySet() else failed - knownFailing,
    stillFailing = ((knownFailing - checked) + failed).intersect(existing)
)
