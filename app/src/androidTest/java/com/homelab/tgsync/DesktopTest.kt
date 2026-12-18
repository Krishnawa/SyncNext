package com.homelab.tgsync

import android.Manifest
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.UiDevice
import com.homelab.syncnest.ui.TermStatus
import com.homelab.syncnest.ui.TerminalSession
import com.homelab.tgsync.ui.MainActivity
import com.homelab.tgsync.ui.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * The SyncNest Desktop and its terminal against the CI's SSH server: the desktop opens on the
 * device, a terminal window runs a command on the server, and closing the window ends the shell.
 */
@RunWith(AndroidJUnit4::class)
class DesktopTest {
    private val permissions = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(permissions).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext

    private fun has(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun screenshot(name: String) {
        compose.waitForIdle()
        Thread.sleep(900)
        device.executeShellCommand("screencap -p /data/local/tmp/shot-$name.png")
    }

    @Test fun terminalRunsACommandOnTheServer() {
        TestServer.configure(context)
        val model = ViewModelProvider(compose.activity)[MainViewModel::class.java]

        compose.onNodeWithTag("tab-Server").performClick()
        compose.onNodeWithTag("server-Desktop").performClick()
        compose.waitUntil(10_000) { has("open-desktop") }
        compose.onNodeWithTag("open-desktop").performClick()
        compose.waitUntil(10_000) { has("nest-desktop") }
        screenshot("12-desktop")

        compose.onNodeWithTag("launch-terminal").performClick()
        compose.waitUntil(10_000) { has("terminal-input") }
        val window = model.desktop.windows.single { it.app.id == "terminal" }
        val session = window.kept<TerminalSession>("session")!!
        compose.waitUntil(45_000) { session.status == TermStatus.Connected }

        compose.onNodeWithTag("terminal-input").performTextInput("echo sum-\$((6*7)); printf '\\033[1;32mgreen\\033[0m\\n'")
        compose.onNodeWithTag("terminal-input").performImeAction()
        try {
            compose.waitUntil(20_000) { session.emulator.text().contains("sum-42") }
        } catch (e: Throwable) {
            screenshot("13-terminal")
            throw AssertionError("No command output. Screen:\n${session.emulator.text()}", e)
        }
        screenshot("13-terminal")

        // Closing the window ends the shell on the server.
        compose.onNodeWithTag("close-terminal").performClick()
        compose.waitUntil(10_000) { model.desktop.windows.isEmpty() }
        assertTrue(session.status is TermStatus.Ended)

        compose.onNodeWithTag("desktop-exit").performClick()
        compose.waitUntil(10_000) { !has("nest-desktop") }
        assertEquals(false, model.desktopOpen)
    }
}
