package com.modernlghub.remote.data

import android.content.Context
import android.content.pm.PackageInstaller
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The update must never get stuck in a state the user cannot leave from the settings screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AppUpdaterFlowTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val info = UpdateInfo(99, "9.9.9", 10)
    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    private val requested = CountDownLatch(1)
    private val answer = CountDownLatch(1)

    @Before fun setUp() {
        AppUpdater.apkUrl = "http://127.0.0.1:${server.localPort}/LG-Remote.apk"
        // Serves ten bytes that are no APK, once the test lets it.
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { s ->
                    s.getInputStream().read(ByteArray(4096))
                    requested.countDown()
                    answer.await(10, TimeUnit.SECONDS)
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 10\r\nConnection: close\r\n\r\n0123456789".toByteArray())
                }
            }
        }
    }

    @After fun tearDown() {
        answer.countDown()
        server.close()
        AppUpdater.dialogGraceMs = 3_000
        AppUpdater.showForTest(UpdateState.Idle)
        AppUpdater.apkUrl = AppUpdater.APK_URL
    }

    private fun allowInstalls(allowed: Boolean) = shadowOf(context.packageManager).setCanRequestPackageInstalls(allowed)

    private fun awaitState(what: String, ok: (UpdateState) -> Boolean) {
        val end = System.currentTimeMillis() + 5000
        while (!ok(AppUpdater.state.value)) {
            assertTrue("$what, war aber ${AppUpdater.state.value}", System.currentTimeMillis() < end)
            Thread.sleep(20)
        }
    }

    @Test fun `leaving the settings during the download does not leave it hanging`() {
        allowInstalls(true)
        val screen = CoroutineScope(Dispatchers.Default)
        screen.launch { AppUpdater.startInstall(context, info) }
        assertTrue(requested.await(5, TimeUnit.SECONDS))
        screen.cancel()
        answer.countDown()
        awaitState("Download sollte zu Ende laufen") { it is UpdateState.Failed }
    }

    @Test fun `granting the permission continues the update without another tap`() {
        allowInstalls(false)
        AppUpdater.startInstall(context, info)
        assertEquals(UpdateState.NeedsPermission(info), AppUpdater.state.value)

        AppUpdater.onResume(context)   // came back without allowing it
        assertEquals(UpdateState.NeedsPermission(info), AppUpdater.state.value)

        allowInstalls(true)
        AppUpdater.onResume(context)
        assertTrue("Download sollte starten", requested.await(5, TimeUnit.SECONDS))
        answer.countDown()
        awaitState("Download sollte zu Ende laufen") { it is UpdateState.Failed }
    }

    @Test fun `an install dialog that ends without a verdict can be retried`() {
        AppUpdater.dialogGraceMs = 50
        AppUpdater.showForTest(UpdateState.Installing(info))
        AppUpdater.onResume(context)
        awaitState("Sollte nicht ewig warten") { it is UpdateState.Failed && it.info == info }
        // A late "cancelled" still leads back to the offer.
        AppUpdater.onInstallResult(PackageInstaller.STATUS_FAILURE_ABORTED, null)
        assertEquals(UpdateState.Available(info), AppUpdater.state.value)
    }

    @Test fun `a blocked install names the likely reason`() {
        AppUpdater.showForTest(UpdateState.Installing(info))
        AppUpdater.onInstallResult(PackageInstaller.STATUS_FAILURE_BLOCKED, null)
        val failed = AppUpdater.state.value as UpdateState.Failed
        assertTrue(failed.message, "Automatische Sperre" in failed.message)
    }
}
