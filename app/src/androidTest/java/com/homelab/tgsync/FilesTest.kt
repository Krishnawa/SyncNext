package com.homelab.tgsync

import android.Manifest
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.click
import androidx.compose.ui.geometry.Offset
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.UiDevice
import com.homelab.tgsync.core.SftpRemote
import com.homelab.tgsync.data.Settings
import com.homelab.tgsync.ui.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream

/** The Files tab against the CI machine's real SSH server: browse, copy and paste, delete, themes. */
@RunWith(AndroidJUnit4::class)
class FilesTest {
    private val permissions = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(permissions).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext
    private val root = "${TestServer.ROOT}/fm-${System.currentTimeMillis()}"

    private fun shows(text: String) = compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private fun screenshot(name: String) {
        compose.waitForIdle()
        Thread.sleep(900)
        device.executeShellCommand("screencap -p /data/local/tmp/shot-$name.png")
    }

    @Test fun browseCopyPasteDeleteAndThemes() {
        TestServer.configure(context)
        Settings(context).filesStart = root
        SftpRemote.connect(TestServer.config()).use { r ->
            r.makeDirectories("$root/Movies")
            r.makeDirectories("$root/Inbox")
            r.write("$root/Inbox/Holiday (2024).mkv", ByteArrayInputStream(ByteArray(250_000)), append = false)
            r.write("$root/Inbox/notes.txt", ByteArrayInputStream("hello".toByteArray()), append = false)
            r.write("$root/poster.jpg", ByteArrayInputStream(ByteArray(40_000)), append = false)
        }

        compose.onNodeWithTag("tab-Files").performClick()
        compose.waitUntil(60_000) { shows("Inbox") }
        screenshot("7-files")

        // Open Inbox, select the film with a long press, copy it, go up, open Movies, paste.
        compose.onNodeWithText("Inbox").performClick()
        compose.waitUntil(30_000) { shows("Holiday (2024).mkv") }
        compose.onNodeWithText("Holiday (2024).mkv").performTouchInput { longClick() }
        compose.waitUntil(10_000) { shows("1 selected") }
        screenshot("8-selected")
        compose.onAllNodesWithContentDescription("Copy").onFirst().performClick()
        compose.onAllNodesWithContentDescription("Up one folder").onFirst().performClick()
        compose.waitUntil(30_000) { shows("Movies") }
        compose.onNodeWithText("Movies").performClick()
        compose.waitUntil(30_000) { shows("This folder is empty") }
        compose.onAllNodesWithText("Paste here").onFirst().performClick()
        compose.waitUntil(60_000) { shows("Holiday (2024).mkv") }
        screenshot("9-pasted")
        SftpRemote.connect(TestServer.config()).use { r ->
            assertEquals(250_000L, r.size("$root/Movies/Holiday (2024).mkv"))
            assertEquals(250_000L, r.size("$root/Inbox/Holiday (2024).mkv"))
        }

        // Delete the copy through its menu, with the confirmation.
        compose.onAllNodesWithContentDescription("Actions for Holiday (2024).mkv").onFirst().performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(10_000) { shows("Delete 1 item?") }
        compose.onAllNodesWithText("Delete").onFirst().performClick()
        compose.waitUntil(30_000) { shows("This folder is empty") }
        SftpRemote.connect(TestServer.config()).use { r ->
            assertEquals(null, r.size("$root/Movies/Holiday (2024).mkv"))
        }

        // Themes: a dark and a light one on the health screen. Wait for the file messages to go,
        // since a snackbar over the theme list would catch the tap.
        compose.waitUntil(30_000) { !shows("Copied 1 item here.") && !shows("Deleted 1 item.") }
        compose.onNodeWithTag("tab-Settings").performClick()
        compose.onNodeWithTag("theme-dracula").performScrollTo().performTouchInput { click(Offset(centerX, 12f)) }
        screenshot("10a-picker")
        val vm = androidx.lifecycle.ViewModelProvider(compose.activity)[com.homelab.tgsync.ui.MainViewModel::class.java]
        compose.waitUntil(10_000) { vm.theme == "dracula" }
        assertEquals("dracula", Settings(context).theme)
        compose.onNodeWithTag("tab-Server").performClick()
        compose.waitUntil(60_000) { shows("CPU") }
        compose.mainClock.advanceTimeBy(2000)
        screenshot("10-dracula")
        compose.onNodeWithTag("tab-Settings").performClick()
        compose.onNodeWithTag("theme-latte").performScrollTo().performTouchInput { click(Offset(centerX, 12f)) }
        compose.waitUntil(10_000) { vm.theme == "latte" }
        compose.onNodeWithTag("tab-Server").performClick()
        compose.waitUntil(60_000) { shows("CPU") }
        compose.mainClock.advanceTimeBy(2000)
        screenshot("11-latte")
        compose.onNodeWithTag("tab-Settings").performClick()
        compose.onNodeWithTag("theme-system").performScrollTo().performTouchInput { click(Offset(centerX, 12f)) }
    }
}
