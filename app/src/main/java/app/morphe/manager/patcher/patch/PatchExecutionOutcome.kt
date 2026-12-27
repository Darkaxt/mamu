package app.morphe.manager.patcher.patch

/** How one patch of a run ended, [failure] naming why it failed. */
data class PatchExecutionOutcome(val uid: Int, val patch: String, val failure: String?)

/** An aborted attempt cannot prove a parent's dependency finalizers succeeded. */
internal fun completedPatchOutcomes(outcomes: List<PatchExecutionOutcome>, succeeded: Boolean): List<PatchExecutionOutcome> =
    outcomes.filter { succeeded || it.failure != null }.distinct()
