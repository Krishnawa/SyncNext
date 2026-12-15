package com.homelab.tgsync

import android.Manifest
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.UiDevice
import com.homelab.tgsync.data.Settings
import com.homelab.tgsync.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/**
 * Opens the real Web Desktop installed on the CI machine (server/web-desktop) from the Server tab:
 * found over SSH, wrong password refused, then the XFCE desktop shown inside the app.
 */
@RunWith(AndroidJUnit4::class)
class WebDesktopTest {
    private val permissions = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(permissions).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext

    private fun shows(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun has(tag: String) = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun screenshot(name: String) {
        compose.waitForIdle()
        Thread.sleep(900)
        device.executeShellCommand("screencap -p /data/local/tmp/shot-$name.png")
    }

    @Test fun opensTheServersDesktopInsideTheApp() {
        val password = InstrumentationRegistry.getArguments().getString("webDesktopPassword")
        assumeTrue("No Web Desktop on this test machine", !password.isNullOrEmpty())
        TestServer.configure(context)
        Settings(context).apply { webDesktopPassword = ""; webDesktopPin = "" }

        compose.onNodeWithTag("tab-Server").performClick()
        compose.onNodeWithTag("server-Desktop").performClick()
        compose.waitUntil(60_000) { has("wd-password") }
        assertTrue(shows("https://${TestServer.HOST}:6080"))

        compose.onNodeWithTag("wd-password").performTextInput("not-the-password")
        compose.onNodeWithTag("wd-open").performClick()
        compose.waitUntil(30_000) { shows("Wrong Web Desktop password") }
        screenshot("12-webdesktop-card")

        compose.onNodeWithTag("wd-password").performTextClearance()
        compose.onNodeWithTag("wd-password").performTextInput(password!!)
        compose.onNodeWithTag("wd-open").performScrollTo().performClick()
        compose.waitUntil(30_000) { has("wd-view") }
        val activity = compose.activity
        val model = androidx.lifecycle.ViewModelProvider(activity)[com.homelab.tgsync.ui.MainViewModel::class.java]
        // noVNC titles the page "<desktop name> - noVNC" once the desktop is connected.
        try {
            compose.waitUntil(90_000) { model.webDesktopTitle.contains(" - ") }
        } catch (e: Throwable) {
            screenshot("13-webdesktop")
            throw AssertionError("Desktop not connected; page title \"${model.webDesktopTitle}\"", e)
        }
        Thread.sleep(6000) // let XFCE redraw at the phone's size
        screenshot("13-webdesktop")
        assertEquals(password, Settings(context).webDesktopPassword)
        assertTrue(Settings(context).webDesktopPin.isNotEmpty())

        device.pressBack()
        compose.waitUntil(10_000) { !has("wd-view") }
    }
}
