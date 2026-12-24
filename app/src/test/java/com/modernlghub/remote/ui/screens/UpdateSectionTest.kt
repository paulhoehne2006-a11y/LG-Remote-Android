package com.modernlghub.remote.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.modernlghub.remote.data.UpdateInfo
import com.modernlghub.remote.data.UpdateState
import com.modernlghub.remote.ui.PHONE
import com.modernlghub.remote.ui.theme.ModernLgTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = PHONE)
class UpdateSectionTest {
    @get:Rule val compose = createComposeRule()
    private val taps = mutableListOf<String>()

    private fun show(state: UpdateState) = compose.setContent {
        ModernLgTheme(reduceMotion = true) {
            Column(Modifier.padding(16.dp)) {
                UpdateSection("LG Remote 2.8.1", state, { taps += "check" }, { taps += "install" }, { taps += "allow" }, { taps += "browser" })
            }
        }
    }

    @Test fun `missing permission offers only steps that lead somewhere`() {
        show(UpdateState.NeedsPermission(UpdateInfo(15, "2.9.0")))
        compose.onNodeWithText("Installieren").assertDoesNotExist()
        compose.onNodeWithText("Erlauben").assertIsDisplayed().performClick()
        compose.onNodeWithText("Im Browser laden").performClick()
        assertEquals(listOf("allow", "browser"), taps)
        compose.onRoot().captureRoboImage(File("build/update-permission.png"))
    }

    @Test fun `a failed install can be retried or loaded in the browser`() {
        show(UpdateState.Failed("Android hat die Installation blockiert.", UpdateInfo(15, "2.9.0")))
        compose.onNodeWithText("Installieren").performClick()
        compose.onNodeWithText("Im Browser laden").performClick()
        // The release may have moved on since; a new check must stay possible.
        compose.onNodeWithText("Nach Updates suchen").performClick()
        assertEquals(listOf("install", "browser", "check"), taps)
    }
}
