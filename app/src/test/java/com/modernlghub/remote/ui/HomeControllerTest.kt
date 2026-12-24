package com.modernlghub.remote.ui

import com.modernlghub.remote.data.EchoReply
import com.modernlghub.remote.data.EchoStatus
import com.modernlghub.remote.data.EchoTimer
import com.modernlghub.remote.data.TimerChange
import com.modernlghub.remote.data.TvPreferences
import com.modernlghub.remote.ui.screens.HomeController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeControllerTest {
    private val before = EchoReply.Ok(EchoStatus(timersSettable = true))
    private val after = EchoReply.Ok(EchoStatus(timersSettable = true, timers = listOf(EchoTimer("Tee", 9, false, 1))))
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val sent = mutableListOf<TimerChange>()
    private var statusAnswer = CompletableDeferred<EchoReply>()
    private var timerAnswer = CompletableDeferred<EchoReply>()

    private val home = HomeController(
        scope = scope,
        prefs = TvPreferences(RuntimeEnvironment.getApplication()).apply { echoHubUrl = "http://192.168.178.50:8765" },
        loadStatus = { statusAnswer.await() },
        playCamera = { null },
        sendTimers = { sent += it; timerAnswer.await() },
        findEcho = { null },
        onAddressFound = {},
    )

    @Test fun `a status asked for before the change does not hide the new timer`() {
        scope.launch { home.refresh() }
        home.changeTimers(TimerChange.Countdown(5, "Tee"))
        timerAnswer.complete(after)
        statusAnswer.complete(before)
        assertEquals(after, home.ui.reply)
    }

    @Test fun `a second tap while waiting sets nothing twice`() {
        home.changeTimers(TimerChange.Countdown(5))
        home.changeTimers(TimerChange.Countdown(5))
        assertTrue(home.ui.timersBusy)
        timerAnswer.complete(after)
        assertEquals(1, sent.size)
        assertFalse(home.ui.timersBusy)
    }

    @Test fun `a failed change keeps the list and says so`() = runBlocking {
        statusAnswer.complete(before)
        home.refresh()
        for (failure in listOf(EchoReply.Offline, EchoReply.TooOld, EchoReply.Refused("Nein"))) {
            timerAnswer = CompletableDeferred(failure)
            home.changeTimers(TimerChange.Delete(1))
            assertEquals(before, home.ui.reply)
            assertNotNull(home.ui.timersProblem)
        }
        timerAnswer = CompletableDeferred(after)
        home.changeTimers(TimerChange.Countdown(5))
        assertNull(home.ui.timersProblem)
    }
}
