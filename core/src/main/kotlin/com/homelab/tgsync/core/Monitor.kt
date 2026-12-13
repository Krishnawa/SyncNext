package com.homelab.tgsync.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.Closeable

// Server health. Every value that the server could not read is null here, never zero.

data class SystemInfo(
    val os: String?, val kernel: String?, val hostname: String?, val arch: String?,
    val uptimeSeconds: Double?, val bootTimeSeconds: Long?
)

/** Kernel time counters since boot; only the difference between two readings means anything. */
data class CpuTimes(val busy: Long, val total: Long)

data class CpuInfo(
    val model: String?, val cores: Int?, val threads: Int?, val mhz: Double?,
    val times: CpuTimes?, val perCore: List<CpuTimes>,
    /** Load averages over 1, 5 and 15 minutes, or empty. */
    val load: List<Double>
)

data class Sensor(val chip: String, val label: String, val celsius: Double, val critical: Double?) {
    val key get() = "$chip/$label"
}

data class Memory(
    val total: Long?, val free: Long?, val available: Long?, val swapTotal: Long?, val swapFree: Long?
) {
    /** Memory that could not be handed to a program without swapping. */
    val used get() = if (total != null && available != null) total - available else null
    val usedPercent get() = used?.let { percentOf(it, total) }
    val swapUsed get() = if (swapTotal != null && swapFree != null) swapTotal - swapFree else null
}

data class DiskCounters(val readBytes: Long, val writeBytes: Long, val busyMillis: Long)

data class Mount(
    val path: String, val device: String, val type: String, val media: String?,
    val total: Long, val used: Long, val available: Long, val io: DiskCounters?
) {
    /** Like `df`: blocks reserved for root count as neither used nor available. */
    val usedPercent get() = percentOf(used, used + available)
}

data class NvmeDrive(val name: String, val model: String?, val state: String?)

data class NetInterface(
    val name: String, val received: Long, val sent: Long, val state: String?,
    val addresses: List<String>, val isDefault: Boolean
)

data class Battery(
    val name: String, val model: String?, val percent: Double?, val status: String?,
    val volts: Double?, val amps: Double?, val watts: Double?,
    /** True when watts is voltage times current rather than read from the hardware. */
    val wattsCalculated: Boolean,
    /** Full charge now as a share of full charge when new. */
    val health: Double?, val full: Double?, val design: Double?, val unit: String?,
    val cycles: Int?, val secondsRemaining: Double?
)

data class Adapter(val name: String, val online: Boolean?)

enum class ServiceState(val label: String) {
    RUNNING("Running"), STOPPED("Stopped"), FAILED("Failed"), NOT_INSTALLED("Not installed"), UNKNOWN("Unknown")
}

data class Service(val name: String, val state: ServiceState)

data class TailscaleInfo(val state: String?, val online: Boolean?, val addresses: List<String>)

data class Snapshot(
    /** Phone clock, milliseconds. */
    val receivedAt: Long,
    /** Server clock that never jumps, seconds. Used for rates. */
    val monotonic: Double,
    val system: SystemInfo, val cpu: CpuInfo, val sensors: List<Sensor>, val memory: Memory,
    val mounts: List<Mount>, val nvme: List<NvmeDrive>, val interfaces: List<NetInterface>,
    val batteries: List<Battery>, val adapters: List<Adapter>, val services: List<Service>,
    val tailscale: TailscaleInfo?,
    /** Sections the server script could not produce. */
    val problems: List<String>
) {
    /** The processor's own package sensor. Motherboard sensors such as acpitz are not the CPU. */
    val cpuSensor: Sensor?
        get() = sensors.firstOrNull { it.chip == "coretemp" && it.label.startsWith("Package") }
            ?: sensors.firstOrNull { it.chip in setOf("k10temp", "zenpower") && it.label in setOf("Tdie", "Tctl") }
            ?: sensors.firstOrNull { it.chip in setOf("coretemp", "k10temp", "zenpower", "cpu_thermal") }
            ?: sensors.firstOrNull { it.chip == "thermal" && (it.label == "x86_pkg_temp" || it.label.startsWith("cpu")) }

    val coreSensors get() = sensors.filter { it.chip == "coretemp" && it.label.startsWith("Core ") }

    val nvmeSensor: Sensor?
        get() = sensors.filter { it.chip == "nvme" }.let { list ->
            list.firstOrNull { it.label == "Composite" } ?: list.firstOrNull()
        }

    /** The interface carrying the default route. */
    val mainInterface get() = interfaces.firstOrNull { it.isDefault }
        ?: interfaces.firstOrNull { it.state == "up" && !it.name.startsWith("tailscale") }

    val tailscaleAddress: String?
        get() = tailscale?.addresses?.firstOrNull { '.' in it }
            ?: interfaces.firstOrNull { it.name.startsWith("tailscale") }?.addresses?.firstOrNull()

    val battery get() = batteries.firstOrNull()

    val onMains: Boolean?
        get() = adapters.mapNotNull { it.online }.takeIf { it.isNotEmpty() }?.any { it }
}

private fun percentOf(part: Long, whole: Long?): Double? =
    if (whole == null || whole <= 0) null else (part * 100.0 / whole).coerceIn(0.0, 100.0)

/** Reads the JSON printed by syncnest_monitor.py. */
object SnapshotParser {
    fun parse(json: String, receivedAt: Long): Snapshot {
        val root = JSONObject(json)
        if (root.optInt("version") != 1) throw JSONException("Unknown report version")
        val system = root.optJSONObject("system") ?: JSONObject()
        val cpu = root.optJSONObject("cpu") ?: JSONObject()
        val memory = root.optJSONObject("memory") ?: JSONObject()
        return Snapshot(
            receivedAt = receivedAt,
            monotonic = root.getDouble("monotonic"),
            system = SystemInfo(
                system.text("os"), system.text("kernel"), system.text("hostname"), system.text("arch"),
                system.number("uptime"), system.long("bootTime")
            ),
            cpu = CpuInfo(
                cpu.text("model"), cpu.long("cores")?.toInt(), cpu.long("threads")?.toInt(), cpu.number("mhz"),
                cpu.optJSONObject("total")?.let { times(it) },
                cpu.objects("perCore").map { times(it) },
                cpu.optJSONArray("load").items { a, i -> a.getDouble(i) }
            ),
            sensors = root.objects("temperatures").map {
                Sensor(it.getString("chip"), it.getString("label"), it.getDouble("celsius"), it.number("max"))
            },
            memory = Memory(
                memory.long("total"), memory.long("free"), memory.long("available"),
                memory.long("swapTotal"), memory.long("swapFree")
            ),
            mounts = root.objects("mounts").map { m ->
                Mount(
                    m.getString("mount"), m.getString("device"), m.getString("fs"), m.text("media"),
                    m.getLong("total"), m.getLong("used"), m.getLong("available"),
                    m.optJSONObject("io")?.let {
                        DiskCounters(it.getLong("readBytes"), it.getLong("writeBytes"), it.getLong("busyMs"))
                    }
                )
            },
            nvme = root.objects("nvme").map { NvmeDrive(it.getString("name"), it.text("model"), it.text("state")) },
            interfaces = root.objects("network").map { n ->
                NetInterface(
                    n.getString("name"), n.getLong("rx"), n.getLong("tx"), n.text("state"),
                    n.optJSONArray("ipv4").items { a, i -> a.getString(i) }, n.optBoolean("default")
                )
            },
            batteries = root.objects("batteries").map { b ->
                Battery(
                    b.getString("name"), b.text("model"), b.number("percent"), b.text("status"),
                    b.number("volts"), b.number("amps"), b.number("watts"), b.text("wattsSource") == "calculated",
                    b.number("health"), b.number("full"), b.number("design"), b.text("unit"),
                    b.long("cycles")?.toInt(), b.number("secondsRemaining")
                )
            },
            adapters = root.objects("adapters").map {
                Adapter(it.getString("name"), if (it.isNull("online")) null else it.getBoolean("online"))
            },
            services = root.objects("services").map { s ->
                Service(
                    s.getString("name"),
                    ServiceState.entries.firstOrNull { it.label.equals(s.text("state"), ignoreCase = true) }
                        ?: ServiceState.UNKNOWN
                )
            },
            tailscale = root.optJSONObject("tailscale")?.let { t ->
                TailscaleInfo(
                    t.text("state"), if (t.isNull("online")) null else t.getBoolean("online"),
                    t.optJSONArray("addresses").items { a, i -> a.getString(i) }
                )
            },
            problems = root.optJSONArray("errors").items { a, i -> a.getString(i) }
        )
    }

    private fun times(o: JSONObject) = CpuTimes(o.getLong("busy"), o.getLong("total"))

    private fun JSONObject.text(key: String) = if (isNull(key)) null else getString(key).ifBlank { null }
    private fun JSONObject.number(key: String) = if (isNull(key)) null else getDouble(key)
    private fun JSONObject.long(key: String) = if (isNull(key)) null else getLong(key)
    private fun JSONObject.objects(key: String) = optJSONArray(key).items { a, i -> a.getJSONObject(i) }
    private fun <T> JSONArray?.items(read: (JSONArray, Int) -> T): List<T> =
        if (this == null) emptyList() else (0 until length()).map { read(this, it) }
}

data class Speed(val down: Double, val up: Double)
data class DiskSpeed(val read: Double, val write: Double)

/** Values that need two readings. Anything that cannot be computed is null or missing. */
data class Rates(
    val cpuPercent: Double? = null,
    val perCore: List<Double?> = emptyList(),
    /** Bytes per second, by interface name. */
    val network: Map<String, Speed> = emptyMap(),
    /** Bytes per second, by mount point. */
    val disks: Map<String, DiskSpeed> = emptyMap()
) {
    val diskTotal: DiskSpeed?
        get() = if (disks.isEmpty()) null else DiskSpeed(disks.values.sumOf { it.read }, disks.values.sumOf { it.write })

    companion object {
        fun between(previous: Snapshot?, current: Snapshot): Rates {
            if (previous == null) return Rates()
            val seconds = current.monotonic - previous.monotonic
            // A restarted server begins its counters again, so nothing can be derived across it.
            if (seconds <= 0.2 || previous.system.bootTimeSeconds.differsFrom(current.system.bootTimeSeconds)) {
                return Rates()
            }
            fun usage(a: CpuTimes?, b: CpuTimes?): Double? {
                if (a == null || b == null || b.total <= a.total || b.busy < a.busy) return null
                return ((b.busy - a.busy) * 100.0 / (b.total - a.total)).coerceIn(0.0, 100.0)
            }
            fun speed(a: Long, b: Long): Double? = if (b >= a) (b - a) / seconds else null

            val network = current.interfaces.mapNotNull { now ->
                val before = previous.interfaces.firstOrNull { it.name == now.name } ?: return@mapNotNull null
                val down = speed(before.received, now.received) ?: return@mapNotNull null
                val up = speed(before.sent, now.sent) ?: return@mapNotNull null
                now.name to Speed(down, up)
            }.toMap()
            val disks = current.mounts.mapNotNull { now ->
                val after = now.io ?: return@mapNotNull null
                val before = previous.mounts.firstOrNull { it.path == now.path }?.io ?: return@mapNotNull null
                val read = speed(before.readBytes, after.readBytes) ?: return@mapNotNull null
                val write = speed(before.writeBytes, after.writeBytes) ?: return@mapNotNull null
                now.path to DiskSpeed(read, write)
            }.toMap()
            return Rates(
                usage(previous.cpu.times, current.cpu.times),
                current.cpu.perCore.indices.map { usage(previous.cpu.perCore.getOrNull(it), current.cpu.perCore[it]) },
                network, disks
            )
        }

        /** The boot time is derived from the clock and can wobble by a second. */
        private fun Long?.differsFrom(other: Long?) = this != null && other != null && kotlin.math.abs(this - other) > 5
    }
}

/** A problem with the server's side of monitoring, worded for the user. */
class MonitorUnavailableException(message: String) : Exception(message)

/**
 * Reads server health over one reused SSH session. It reconnects on its own after a network drop.
 * The same host-key pinning and login as file sync apply.
 */
class ServerMonitor(
    private val connector: () -> SftpRemote,
    private val clock: () -> Long = System::currentTimeMillis
) : Closeable {
    private var remote: SftpRemote? = null

    /** "Local", "Tailscale" or "MagicDNS" and the address in use, once connected. */
    var endpoint: Endpoint? = null
        private set

    /** The JSON behind the latest successful [read], so it can be shown again while offline. */
    var lastReport: String? = null
        private set

    @Synchronized
    fun read(): Snapshot {
        val reused = remote != null
        return try {
            attempt()
        } catch (e: MonitorUnavailableException) {
            throw e
        } catch (e: Exception) {
            close()
            // An old session often only reveals that it died when used.
            if (!reused) throw e
            attempt()
        }
    }

    private fun attempt(): Snapshot {
        val session = remote ?: connector().also { remote = it }
        endpoint = session.endpoint
        val result = session.runPython(script)
        if (result.exitStatus == 127) {
            throw MonitorUnavailableException("Python 3 was not found on the server. Install it with: sudo apt install python3")
        }
        if (!result.output.trimStart().startsWith("{")) {
            throw MonitorUnavailableException(
                "The server did not run the health report. If this account is limited to SFTP, " +
                    "file sync works but monitoring cannot."
            )
        }
        return try {
            SnapshotParser.parse(result.output, clock()).also { lastReport = result.output }
        } catch (e: JSONException) {
            throw MonitorUnavailableException("The server's health report could not be read.")
        }
    }

    @Synchronized
    override fun close() {
        runCatching { remote?.close() }
        remote = null
    }

    companion object {
        /** The read-only script that is sent to the server. */
        val script: ByteArray by lazy {
            requireNotNull(ServerMonitor::class.java.getResourceAsStream("/syncnest_monitor.py")) {
                "Monitor script missing from the app"
            }.use { it.readBytes() }
        }
    }
}
