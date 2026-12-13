package com.homelab.tgsync.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files

class MonitorTest {
    /** A made-up HP laptop server: real kernel file formats, invented values. */
    private fun fakeRoot(battery: Boolean = true, sensors: Boolean = true): File {
        val root = Files.createTempDirectory("fakeroot").toFile()
        fun put(path: String, text: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text + "\n") }
        put("proc/stat", "cpu  100 0 100 700 100 0 0 0 0 0\ncpu0 60 0 40 350 50 0 0 0\ncpu1 40 0 60 350 50 0 0 0\nbtime 1700000000")
        put("proc/cpuinfo", "model name\t: Test CPU @ 2.40GHz\nphysical id\t: 0\ncore id\t\t: 0\ncpu MHz\t\t: 1800.0\n\nmodel name\t: Test CPU @ 2.40GHz\nphysical id\t: 0\ncore id\t\t: 0\ncpu MHz\t\t: 2200.0")
        put("proc/loadavg", "0.50 0.40 0.30 1/200 999")
        put("proc/meminfo", "MemTotal: 8000000 kB\nMemFree: 1000000 kB\nMemAvailable: 6000000 kB\nSwapTotal: 2000000 kB\nSwapFree: 1500000 kB")
        put("proc/uptime", "3600.5 7000.0")
        put("proc/mounts", "/dev/nvme0n1p2 / ext4 rw 0 0\ntmpfs /run tmpfs rw 0 0\n/dev/loop1 /snap/core/1 squashfs ro 0 0")
        put("proc/diskstats", " 259 2 nvme0n1p2 10 0 2000 0 20 0 4000 0 0 55 0")
        put("proc/net/dev", "Inter-| Receive | Transmit\n face |bytes packets errs drop fifo frame compressed multicast|bytes packets errs drop fifo colls carrier compressed\n    lo: 5 1 0 0 0 0 0 0 5 1 0 0 0 0 0 0\n  eno1: 1000 1 0 0 0 0 0 0 2000 1 0 0 0 0 0 0")
        put("proc/net/route", "Iface\tDestination\tGateway\neno1\t00000000\t0101A8C0")
        put("sys/class/net/eno1/operstate", "up")
        put("etc/os-release", "PRETTY_NAME=\"Ubuntu 26.04.1 LTS\"")
        put("proc/sys/kernel/hostname", "homelab")
        put("sys/class/power_supply/AC/type", "Mains")
        put("sys/class/power_supply/AC/online", "0")
        // A wireless mouse must not be taken for the laptop battery.
        put("sys/class/power_supply/hid-mouse/type", "Battery")
        put("sys/class/power_supply/hid-mouse/scope", "Device")
        put("sys/class/power_supply/hid-mouse/capacity", "5")
        if (battery) {
            val b = "sys/class/power_supply/BAT0"
            put("$b/type", "Battery")
            put("$b/capacity", "80")
            put("$b/status", "Discharging")
            put("$b/voltage_now", "12000000")
            put("$b/current_now", "1000000")
            put("$b/charge_full", "3000000")
            put("$b/charge_full_design", "4000000")
            put("$b/charge_now", "2400000")
        }
        if (sensors) {
            put("sys/class/hwmon/hwmon0/name", "acpitz")
            put("sys/class/hwmon/hwmon0/temp1_input", "27800")
            put("sys/class/hwmon/hwmon1/name", "coretemp")
            put("sys/class/hwmon/hwmon1/temp1_input", "52000")
            put("sys/class/hwmon/hwmon1/temp1_label", "Package id 0")
            put("sys/class/hwmon/hwmon1/temp2_input", "0")
            put("sys/class/hwmon/hwmon1/temp2_label", "Core 0")
            put("sys/class/hwmon/hwmon2/name", "nvme")
            put("sys/class/hwmon/hwmon2/temp1_input", "41850")
            put("sys/class/hwmon/hwmon2/temp1_label", "Composite")
            // A disconnected sensor reports nonsense and must be dropped.
            put("sys/class/hwmon/hwmon2/temp2_input", "-273150")
        }
        return root
    }

    private fun run(root: File): Snapshot {
        val script = File.createTempFile("monitor", ".py").apply { writeBytes(ServerMonitor.script); deleteOnExit() }
        val process = ProcessBuilder("python3", "-I", script.path, root.path).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output, 0, process.waitFor())
        return SnapshotParser.parse(output, 1000)
    }

    @Test fun readsEveryMetricOfALaptop() {
        val s = run(fakeRoot())
        assertEquals(emptyList<String>(), s.problems)
        assertEquals("Ubuntu 26.04.1 LTS", s.system.os)
        assertEquals("homelab", s.system.hostname)
        assertEquals(3600.5, s.system.uptimeSeconds!!, 0.01)
        assertEquals(1700000000L, s.system.bootTimeSeconds)
        assertEquals("Test CPU @ 2.40GHz", s.cpu.model)
        assertEquals(1, s.cpu.cores)
        assertEquals(2, s.cpu.threads)
        assertEquals(2000.0, s.cpu.mhz!!, 0.01)
        assertEquals(listOf(0.5, 0.4, 0.3), s.cpu.load)
        assertEquals(52.0, s.cpuSensor!!.celsius, 0.01)
        assertEquals(41.85, s.nvmeSensor!!.celsius, 0.01)
        assertEquals(4, s.sensors.size)
        assertEquals(2000000L * 1024, s.memory.used)
        assertEquals(25.0, s.memory.usedPercent!!, 0.01)
        assertEquals(500000L * 1024, s.memory.swapUsed)
        val disk = s.mounts.single()
        assertEquals("/", disk.path)
        assertEquals("NVMe SSD", disk.media)
        assertEquals(2000L * 512, disk.io!!.readBytes)
        assertEquals("eno1", s.mainInterface!!.name)
        assertEquals(1, s.interfaces.size)
        val battery = s.battery!!
        assertEquals("BAT0", battery.name)
        assertEquals(80.0, battery.percent!!, 0.01)
        assertEquals(12.0, battery.watts!!, 0.01)
        assertTrue(battery.wattsCalculated)
        assertEquals(75.0, battery.health!!, 0.01)
        assertEquals(2.4 * 3600, battery.secondsRemaining!!, 1.0)
        assertEquals(false, s.onMains)
        assertEquals(ServiceState.UNKNOWN, s.services.first().state)
        assertNull(s.tailscale)
    }

    @Test fun unavailableIsNeverZero() {
        val s = run(fakeRoot(battery = false, sensors = false))
        assertTrue(s.sensors.isEmpty())
        assertNull(s.cpuSensor)
        assertNull(s.nvmeSensor)
        assertNull(s.battery)

        val empty = run(Files.createTempDirectory("empty").toFile())
        assertEquals(emptyList<String>(), empty.problems)
        assertNull(empty.memory.total)
        assertNull(empty.memory.usedPercent)
        assertNull(empty.cpu.times)
        assertNull(empty.cpu.cores)
        assertNull(empty.system.uptimeSeconds)
        assertNull(empty.onMains)
        assertTrue(empty.cpu.load.isEmpty())
    }

    @Test fun ratesComeFromCounterDifferences() {
        val first = run(fakeRoot())
        val mount = first.mounts.single()
        val later = first.copy(
            monotonic = first.monotonic + 5,
            cpu = first.cpu.copy(times = CpuTimes(first.cpu.times!!.busy + 50, first.cpu.times!!.total + 200)),
            interfaces = first.interfaces.map { it.copy(received = it.received + 5_000_000, sent = it.sent + 500) },
            mounts = listOf(mount.copy(io = mount.io!!.copy(readBytes = mount.io!!.readBytes + 1000)))
        )
        val rates = Rates.between(first, later)
        assertEquals(25.0, rates.cpuPercent!!, 0.001)
        assertEquals(1_000_000.0, rates.network.getValue("eno1").down, 0.001)
        assertEquals(100.0, rates.network.getValue("eno1").up, 0.001)
        assertEquals(200.0, rates.diskTotal!!.read, 0.001)
        assertEquals(0.0, rates.diskTotal!!.write, 0.001)

        assertNull(Rates.between(null, later).cpuPercent)
        // Counters going backwards, and a reboot, give no rate rather than a wrong one.
        assertTrue(Rates.between(later, first.copy(monotonic = later.monotonic + 5)).network.isEmpty())
        val rebooted = later.copy(system = later.system.copy(bootTimeSeconds = 1700009999))
        assertNull(Rates.between(first, rebooted).cpuPercent)
        assertNull(Rates.between(first, rebooted).diskTotal)
    }

    @Test fun chartKeepsGapsAndReportsCurrentOnlyWhenFresh() {
        val points = listOf(Point(0, 10.0), Point(5, 30.0), Point(65, null), Point(99, 50.0))
        val chart = Series.chart(points, 0, 100, 10, freshMillis = 5)
        assertEquals(20.0, chart.slots[0]!!, 0.001)
        assertNull(chart.slots[6])
        assertEquals(50.0, chart.summary.current!!, 0.001)
        assertEquals(10.0, chart.summary.min!!, 0.001)
        assertEquals(50.0, chart.summary.max!!, 0.001)
        assertEquals(30.0, chart.summary.average!!, 0.001)
        assertNull(Series.chart(points, 0, 1000, 10, freshMillis = 5).summary.current)
        assertNull(Series.chart(emptyList(), 0, 100, 10).summary.average)
    }

    private fun config(): ServerConfig {
        val port = System.getenv("SFTP_TEST_PORT")
        assumeTrue("No SFTP test server configured", port != null)
        val base = ServerConfig(
            listOf(Endpoint("Local", "127.0.0.1")), port!!.toInt(), System.getenv("SFTP_TEST_USER")!!,
            privateKey = File(System.getenv("SFTP_TEST_KEY")!!).readText(),
            passphrase = System.getenv("SFTP_TEST_PASSPHRASE")
        )
        val fingerprint = try {
            SftpRemote.connect(base).close(); error("Untrusted server was accepted")
        } catch (e: UntrustedHostException) {
            e.fingerprint
        }
        return base.copy(trustedFingerprints = setOf(fingerprint))
    }

    /** Set when the test server forces SFTP only, where no command can run. */
    private val sftpOnly = System.getenv("SFTP_TEST_ONLY") == "1"

    @Test fun readsARealServerOverSsh() {
        val config = config()
        ServerMonitor({ SftpRemote.connect(config) }).use { monitor ->
            if (sftpOnly) {
                val error = runCatching { monitor.read() }.exceptionOrNull()
                assertTrue("$error", error is MonitorUnavailableException)
                return
            }
            val first = monitor.read()
            Thread.sleep(1000)
            val second = monitor.read()
            assertEquals(emptyList<String>(), second.problems)
            assertNotNull(second.memory.usedPercent)
            assertNotNull(second.system.uptimeSeconds)
            assertTrue(second.mounts.any { it.path == "/" })
            assertNotNull(Rates.between(first, second).cpuPercent)
            assertEquals("Local", monitor.endpoint!!.label)
        }
    }

    @Test fun reconnectsAfterTheSessionDies() {
        val config = config()
        assumeTrue(!sftpOnly)
        var last: SftpRemote? = null
        var connections = 0
        ServerMonitor({ connections++; SftpRemote.connect(config).also { last = it } }).use { monitor ->
            monitor.read()
            monitor.read()
            assertEquals("The session is reused", 1, connections)
            last!!.close()
            monitor.read()
            assertEquals(2, connections)
        }
    }

    @Test fun anUntrustedOrUnreachableServerIsAnErrorNotAReading() {
        val config = config()
        val untrusted = ServerMonitor({ SftpRemote.connect(config.copy(trustedFingerprints = setOf("SHA256:no"))) })
        assertTrue(runCatching { untrusted.read() }.exceptionOrNull() is UntrustedHostException)
        val closedPort = ServerSocket(0).use { it.localPort }
        val offline = ServerMonitor({ SftpRemote.connect(config.copy(port = closedPort), timeoutMs = 2000) })
        assertNotNull(runCatching { offline.read() }.exceptionOrNull())
    }
}
