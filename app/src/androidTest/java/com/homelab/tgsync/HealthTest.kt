package com.homelab.tgsync

import android.Manifest
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.UiDevice
import com.homelab.tgsync.data.Settings
import com.homelab.tgsync.health.HealthRepository
import com.homelab.tgsync.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

/** The health screen against the CI machine's real SSH server, with its real /proc and /sys. */
@RunWith(AndroidJUnit4::class)
class HealthTest {
    private val permissions = GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    private val compose = createAndroidComposeRule<MainActivity>()

    @get:Rule val rules: RuleChain = RuleChain.outerRule(permissions).around(compose)

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext

    private fun shows(text: String) = compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun screenshot(name: String) {
        compose.waitForIdle()
        Thread.sleep(700)
        device.executeShellCommand("screencap -p /data/local/tmp/shot-$name.png")
    }

    @Test fun showsLiveDataGraphsAndKeepsItWhenTheServerFails() {
        TestServer.configure(context)
        val repository = HealthRepository.get(context)
        compose.onAllNodesWithText("Server").onFirst().performClick()
        compose.waitUntil(60_000) { repository.state.value.online == true && repository.state.value.storedAt > 0 }

        val state = repository.state.value
        assertNull(state.error)
        val snapshot = state.snapshot!!
        assertEquals("Local", state.via)
        assertNotNull(snapshot.memory.usedPercent)
        assertNotNull(state.rates.cpuPercent)
        compose.waitUntil(10_000) { shows("● Online") }
        screenshot("1-overview")

        // Let a few automatic readings arrive so the graphs have a line.
        val first = state.storedAt
        compose.waitUntil(60_000) { repository.state.value.storedAt >= first + 30_000 }
        val samples = runBlocking { repository.history(System.currentTimeMillis() - 3_600_000) }
        assertTrue("Only ${samples.size} samples", samples.size >= 3)
        compose.onNodeWithContentDescription("CPU usage graph").performScrollTo()
        screenshot("2-graphs")
        compose.onNodeWithContentDescription("Network graph").performScrollTo()
        screenshot("3-graphs")
        compose.onNodeWithText("Battery and power").performScrollTo()
        screenshot("4-details")
        compose.onNodeWithText("Operating system").performScrollTo()
        screenshot("5-system")

        // A failing server: the last values stay, marked as old, and nothing turns into zero.
        Settings(context).password = "wrong-password"
        runBlocking { repository.refresh() }
        compose.waitUntil(60_000) { repository.state.value.online == false }
        assertNotNull(repository.state.value.snapshot)
        compose.waitUntil(10_000) { shows("Old data") }
        compose.onNodeWithText("Server overview").performScrollTo()
        screenshot("6-offline")

        compose.onAllNodesWithText("Storage").onFirst().performClick()
        compose.onNodeWithText("Synchronized from this device").performScrollTo().assertExists()
        Settings(context).password = TestServer.password
    }
}
