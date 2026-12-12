package com.homelab.tgsync

import android.Manifest

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.homelab.tgsync.data.HistoryDatabase
import com.homelab.tgsync.data.Profiles
import com.homelab.tgsync.data.Sources
import com.homelab.tgsync.ui.MainActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.regex.Pattern

@RunWith(AndroidJUnit4::class)
class AppTest {
    private val permissions = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(permissions).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun everyScreenOpens() {
        compose.onNodeWithText("Your personal cloud. Your files. Your server.").assertExists()
        listOf("Movies", "Music", "Photos", "Documents").forEach {
            compose.onAllNodesWithText(it).onFirst().assertExists()
        }
        listOf("Queue", "History", "Storage", "Settings", "Home").forEach { tab ->
            compose.onAllNodesWithText(tab).onFirst().performClick()
            compose.waitForIdle()
        }
        compose.onAllNodesWithText("Configure")[1].performScrollTo().performClick()
        compose.onNodeWithText("Genre / Artist / Album").performScrollTo().assertExists()
        compose.onNodeWithText("Verify with SHA-256 checksum").performScrollTo().assertExists()
    }

    /** The original feature end to end: pick Download/Telegram in Android's picker, then Sync now. */
    @Test fun moviesModuleSyncsTheTelegramFolder() {
        val context = instrumentation.targetContext
        TestServer.configure(context)
        Profiles.get(context).update("movies") {
            it.copy(folderUri = null, remoteDir = "${TestServer.ROOT}/Movies/", autoSync = false, paused = false)
        }
        compose.onAllNodesWithText("Configure").onFirst().performScrollTo().performClick()
        compose.onNodeWithText("Choose folder").performScrollTo().performClick()

        val use = device.wait(Until.findObject(By.text(Pattern.compile("(?i)use this folder"))), 20_000)
        assertNotNull("The folder picker did not offer this folder", use)
        use.click()
        val allow = device.wait(Until.findObject(By.text(Pattern.compile("(?i)allow"))), 10_000)
        assertNotNull("No permission confirmation", allow)
        allow.click()
        compose.waitUntil(20_000) { Profiles.get(context).get("movies")?.folderUri != null }

        val found = Sources.scan(context, Profiles.get(context).get("movies")!!)
        assertEquals(listOf("Clip (2024).mkv"), found.map { it.name })

        compose.waitForIdle()
        compose.onNodeWithText("Sync now").performScrollTo().performClick()
        val dao = HistoryDatabase.get(context).dao()
        compose.waitUntil(90_000) {
            runBlocking { dao.recent(100).first() }.any { it.name == "Clip (2024).mkv" && it.status == "UPLOADED" }
        }
        assertEquals(found[0].size, TestServer.size("${TestServer.ROOT}/Movies/Clip (2024).mkv"))
    }
}
