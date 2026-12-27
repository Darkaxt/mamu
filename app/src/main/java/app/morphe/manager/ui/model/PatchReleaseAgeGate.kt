package app.morphe.manager.ui.model

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.morphe.manager.domain.selection.PatchReleaseAgeWarning

/** One run request, refreshed against live selections before either proceeding or disabling. */
class PatchReleaseAgeGate {
    data class Pending(val warnings: List<PatchReleaseAgeWarning>, val current: () -> List<PatchReleaseAgeWarning>,
        val proceed: () -> Unit, val review: (List<PatchReleaseAgeWarning>) -> Unit, val home: () -> Unit)
    var pending by mutableStateOf<Pending?>(null)
        private set
    fun request(current: () -> List<PatchReleaseAgeWarning>, proceed: () -> Unit,
        review: (List<PatchReleaseAgeWarning>) -> Unit, home: () -> Unit) {
        val warnings = current()
        if (warnings.isEmpty()) { pending = null; proceed() }
        else pending = Pending(warnings, current, proceed, review, home)
    }
    fun proceed() {
        val request = pending ?: return
        val current = request.current()
        if (current.isNotEmpty() && current != request.warnings) { pending = request.copy(warnings = current); return }
        pending = null
        request.proceed()
    }
    fun review() {
        val request = pending ?: return
        val current = request.current()
        if (current.isNotEmpty() && current != request.warnings) { pending = request.copy(warnings = current); return }
        pending = null
        request.review(current)
    }
    fun home() { val request = pending ?: return; pending = null; request.home() }
    fun cancel() { pending = null }
}
