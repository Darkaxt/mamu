package app.morphe.manager.ui.model

import android.app.Application
import app.morphe.manager.patcher.progress.PatchRunProgress
import app.morphe.manager.patcher.progress.State
import app.morphe.patcher.PatcherTask
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.*

/** Task progress is taken over at most every PatchRunProgress.TASK_PROGRESS_INTERVAL; let that pass. */
@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.settle() {
    advanceTimeBy(1_000)
    runCurrent()
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
class PatchTaskProgressTest {
    @Test fun `task counts advance actual progress and restart clears the prior attempt`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val progress = PatchRunProgress(RuntimeEnvironment.getApplication(), backgroundScope, 2)
            try {
                val initial = progress.state.value.progress
                progress.onProgress(null, State.COMPLETED, null)
                runCurrent()
                progress.onProgress(null, State.COMPLETED, null)
                runCurrent()
                val before = progress.state.value.progress
                progress.onTaskProgress(PatcherTask.DECODING_DEX, 1, 2)
                settle()
                assertEquals(PatcherTask.DECODING_DEX, progress.state.value.runningTask?.task)
                assertEquals(1L, progress.state.value.runningTask?.done)
                assertTrue(progress.state.value.progress > before)
                val midpoint = progress.state.value.progress
                progress.onTaskProgress(PatcherTask.DECODING_DEX, 0, 2)
                settle()
                assertEquals(midpoint, progress.state.value.progress)
                progress.onTaskProgress(PatcherTask.DECODING_DEX, 2, 2)
                settle()
                assertNull(progress.state.value.runningTask)
                progress.onPatchCompleted()
                runCurrent()
                progress.onRestart(1)
                runCurrent()
                assertEquals(0, progress.state.value.completedPatches)
                assertEquals(1, progress.state.value.totalPatches)
                assertNull(progress.state.value.runningTask)
                assertEquals(initial, progress.state.value.progress)
            } finally { progress.stopStallWatch() }
        } finally { Dispatchers.resetMain() }
    }
}
