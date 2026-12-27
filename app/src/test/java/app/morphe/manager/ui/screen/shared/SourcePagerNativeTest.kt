package app.morphe.manager.ui.screen.shared

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/** A search narrows the pages while one is open, which must never leave the user on an empty one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w390dp-h844dp-xxhdpi")
class SourcePagerNativeTest {
    @get:Rule val rule = createComposeRule()
    private var keys by mutableStateOf(listOf("all", "a", "b"))
    private lateinit var state: SourcePagerState

    private fun show() = rule.setContent {
        MaterialTheme {
            state = rememberSourcePagerState(keys)
            SourcePager(state, Modifier.fillMaxSize().testTag("pager")) { index, listState, modifier ->
                DialogLazyList(modifier = modifier, state = listState, showIndicators = false) {
                    item { Text("Page ${keys[index]}") }
                }
            }
        }
    }

    private fun openKey() = rule.runOnIdle { keys[state.openIndex] }

    @Test fun `a swipe turns to the next source`() {
        show()
        rule.onNodeWithTag("pager").performTouchInput { swipeLeft() }
        assertEquals("a", openKey())
        rule.onNodeWithText("Page a").assertIsDisplayed()
    }

    @Test fun `the open source is kept at its new place and gives way to the first page once dropped`() {
        show()
        rule.runOnIdle { state.open(2) }
        assertEquals("b", openKey())
        rule.runOnIdle { keys = listOf("all", "b") }
        assertEquals("b", openKey())
        rule.runOnIdle { keys = listOf("all", "a") }
        assertEquals("all", openKey())
        rule.onNodeWithText("Page all").assertIsDisplayed()
    }
}
