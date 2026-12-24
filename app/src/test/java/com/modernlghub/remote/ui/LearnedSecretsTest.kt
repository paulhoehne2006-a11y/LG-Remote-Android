package com.modernlghub.remote.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.modernlghub.remote.data.Answer
import com.modernlghub.remote.data.FakeDevice
import com.modernlghub.remote.data.HubPaths
import com.modernlghub.remote.data.TvRepository
import com.modernlghub.remote.data.TvState
import com.modernlghub.remote.data.WebOsPointerClient
import com.modernlghub.remote.data.fakeEcho
import com.modernlghub.remote.data.fakeHub
import com.modernlghub.remote.ui.screens.SettingsScreen
import com.modernlghub.remote.ui.theme.ModernLgTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The phone gets the password of the TV and the key of the Echo Show by itself, and nothing in the app may undo that. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = PHONE)
class LearnedSecretsTest {
    @get:Rule val compose = createComposeRule()

    private val repo = TvRepository.get(RuntimeEnvironment.getApplication())
    private val prefs = repo.prefs
    private val devices = mutableListOf<FakeDevice>()

    @Before fun forgetEverything() {
        prefs.tvIp = ""
        prefs.hubToken = ""
        prefs.echoHubUrl = ""
        prefs.echoHubToken = ""
        prefs.echoPairCode = ""
        prefs.echoKey = ""
    }

    @After fun stop() = devices.forEach { it.close() }

    @Test fun `a TV with a password works as soon as the Echo Show knows the phone`() = runBlocking {
        val hub = fakeHub(TOKEN).also { devices += it }
        val echo = fakeEcho(CODE, TOKEN).also { devices += it }
        prefs.tvIp = hub.url
        assertFalse(repo.refresh())
        prefs.echoHubUrl = echo.url
        prefs.echoPairCode = CODE
        assertTrue("nobody has to type the password", repo.refresh())
        assertTrue(repo.state.value.isOnline)
        assertEquals(TOKEN, prefs.hubToken)
        assertEquals(echo.key, prefs.echoKey)

        // Another password on the TV that the Echo Show does not know: ask now and then, not with every key press
        hub.key = "something else"
        hub.answer = { _, _ -> Answer(401, "{}") }
        echo.heard.clear()
        repeat(3) { assertFalse(repo.refresh()) }
        assertTrue("${echo.heard}", echo.heard.count { it.first == "/api/tv" } <= 1)
        assertEquals("the old one stays", TOKEN, prefs.hubToken)
    }

    @Test fun `a stranger with the address of the TV gets neither the pointer key nor the Gemini key`() = runBlocking {
        val stranger = fakeHub("").apply { answer = { _, _ -> Answer(200, STATUS) } }.also { devices += it }
        prefs.hubToken = TOKEN
        prefs.tvIp = stranger.url
        assertTrue(repo.refresh())
        assertFalse(pointerSaysKey())
        assertNotNull(repo.saveGeminiKey("AIzaSecret"))
        assertTrue(stranger.heard.none { it.first == HubPaths.GEMINI_KEY })
    }

    @Test fun `the own TV gets both keys, also right after a change of network`() = runBlocking {
        prefs.hubToken = TOKEN
        // Another address stands for another network: nobody has asked there yet who answers
        prefs.tvIp = fakeHub(TOKEN).also { devices += it }.url
        assertTrue("the TV would ask for permission again", pointerSaysKey())
        prefs.tvIp = fakeHub(TOKEN).also { devices += it }.url
        assertNull(repo.saveGeminiKey("AIzaSecret"))
    }

    private suspend fun pointerSaysKey(): Boolean {
        prefs.ssapClientKey = "pointer key"
        return "pointer key" in WebOsPointerClient(RuntimeEnvironment.getApplication()).registerMessage(withKey = true).toString()
    }

    @Test fun `a new code means getting to know the Echo Show again`() {
        prefs.echoPairCode = CODE
        prefs.echoKey = "5e".repeat(32)
        prefs.echoHubToken = ""
        assertEquals("the same token is no news", "5e".repeat(32), prefs.echoKey)
        prefs.echoPairCode = "WXYZ6789"
        assertEquals("", prefs.echoKey)
    }

    private fun openSettings() = compose.setContent { ModernLgTheme(reduceMotion = true) { SettingsScreen(repo, TvState(), onBack = {}) } }
    private fun leaveSettings() = compose.onNodeWithContentDescription("Zurück").performScrollTo().performClick()

    @Test fun `leaving the settings does not undo what was learned meanwhile`() {
        openSettings()
        prefs.hubToken = TOKEN
        prefs.echoHubUrl = "192.168.178.50"
        compose.onNodeWithText("Hub-Adresse (IP oder IP:Port)").performTextInput("192.168.178.30")
        compose.onNodeWithText("Echo-Token (optional)").performTextInput("abc")
        leaveSettings()
        assertEquals("192.168.178.30", prefs.tvIp)
        assertEquals(TOKEN, prefs.hubToken)
        assertEquals("abc", prefs.echoHubToken)
        assertEquals("http://192.168.178.50:8765", prefs.echoHubUrl)
    }

    @Test fun `what is typed in the settings still counts`() {
        prefs.hubToken = TOKEN
        prefs.echoHubUrl = "192.168.178.50"
        openSettings()
        compose.onNodeWithText("Token (nur falls auf dem Hub gesetzt)").performTextReplacement("")
        compose.onNodeWithText("Echo Show IP oder URL (Standard-Port 8765)").performTextReplacement("192.168.178.51")
        leaveSettings()
        assertEquals("", prefs.hubToken)
        assertEquals("http://192.168.178.51:8765", prefs.echoHubUrl)
    }

    private companion object {
        const val TOKEN = "a long token that nobody guesses"
        const val CODE = "ABCD2345"
        const val STATUS = """{"tv":{"power":"Active"}}"""
    }
}
