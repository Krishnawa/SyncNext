package com.homelab.tgsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.homelab.tgsync.core.Point
import com.homelab.tgsync.core.Rates
import com.homelab.tgsync.core.Snapshot
import com.homelab.tgsync.data.SampleEntity
import com.homelab.tgsync.health.HealthState
import com.homelab.tgsync.health.HealthWorker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

private const val NA = "Unavailable"

private fun number(value: Double, digits: Int = 0) = String.format(Locale.getDefault(), "%.${digits}f", value)
private fun percent(value: Double?) = value?.let { number(it) + " %" } ?: NA
private fun degrees(value: Double?) = value?.let { number(it) + " °C" } ?: NA
private fun speed(value: Double?) = value?.let { formatBytes(it.toLong()) + "/s" } ?: NA
private fun bytes(value: Long?) = value?.let { formatBytes(it) } ?: NA
private fun volts(value: Double?) = value?.let { number(it, 2) + " V" } ?: NA

private fun uptime(seconds: Double?): String {
    val s = seconds?.toLong() ?: return NA
    val days = s / 86_400
    return (if (days > 0) "$days d " else "") + "${s % 86_400 / 3600} h ${s % 3600 / 60} min"
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(0.4f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.6f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Meter(label: String, percent: Double?, detail: String) {
    Text("$label: $detail", style = MaterialTheme.typography.bodySmall)
    // No bar at all when unknown: an empty bar would read as zero.
    if (percent != null) {
        LinearProgressIndicator(progress = { (percent / 100).toFloat() }, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Metric(title: String, value: String, modifier: Modifier, detail: String = "") {
    Card(modifier) {
        Column(Modifier.padding(12.dp)) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.titleLarge)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HealthScreen(model: MainViewModel, modifier: Modifier, openSettings: () -> Unit) {
    val context = LocalContext.current
    val repository = model.health
    val state by repository.state.collectAsState()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var interval by remember { mutableStateOf(model.settings.healthInterval) }
    var background by remember { mutableStateOf(model.settings.healthBackground) }
    var range by rememberSaveable { mutableStateOf(HistoryRange.HOUR) }
    var samples by remember { mutableStateOf<List<SampleEntity>>(emptyList()) }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }

    // Readings are only taken while this screen is actually visible.
    LaunchedEffect(interval, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            HealthWorker.apply(context)
            while (true) {
                repository.refresh()
                now = System.currentTimeMillis()
                delay(interval * 1000L)
            }
        }
    }
    DisposableEffect(Unit) { onDispose { model.disconnectHealth() } }
    LaunchedEffect(range, state.storedAt) { samples = repository.history(System.currentTimeMillis() - range.millis) }

    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!state.configured) {
            Section("Server not set up") {
                Text("Enter your login and test the connection. Monitoring uses the same secure SSH login as sync.")
                OutlinedButton(onClick = openSettings) { Text("Server settings") }
            }
            return@Column
        }

        Overview(model, state, now, interval, background,
            onRefresh = { scope.launch { repository.refresh(); now = System.currentTimeMillis() } },
            onInterval = { interval = it; model.settings.healthInterval = it },
            onBackground = {
                background = it
                model.settings.healthBackground = it
                HealthWorker.apply(context)
            })

        val s = state.snapshot ?: return@Column
        com.homelab.syncnest.ui.HealthGauges(s, state.rates, diameter = 132.dp)

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HistoryRange.entries.forEach {
                FilterChip(selected = range == it, onClick = { range = it }, label = { Text(it.label) })
            }
        }
        Graphs(samples, range, now)

        Details(s, state.rates)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Overview(
    model: MainViewModel,
    state: HealthState,
    now: Long,
    interval: Int,
    background: Boolean,
    onRefresh: () -> Unit,
    onInterval: (Int) -> Unit,
    onBackground: (Boolean) -> Unit
) {
    val s = state.snapshot
    Section("Server overview") {
        when (state.online) {
            null -> Text("Connecting to ${model.settings.serverName}...")
            true -> Text(
                "● Online" + if (state.host.isNotEmpty()) " · ${state.via} · ${state.host}" else "",
                color = MaterialTheme.colorScheme.secondary
            )
            false -> Text("● Offline", color = MaterialTheme.colorScheme.error)
        }
        state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (s != null) {
            InfoRow("Hostname", s.system.hostname ?: NA)
            InfoRow("Local IP", s.mainInterface?.addresses?.joinToString()?.ifEmpty { null } ?: NA)
            InfoRow("Tailscale IP", s.tailscaleAddress ?: NA)
            InfoRow("Uptime", uptime(s.system.uptimeSeconds))
            InfoRow("Last update", formatTime(s.receivedAt))
            val age = (now - s.receivedAt) / 1000
            if (state.online == false || age > 60) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Old data: the values below are from ${formatDuration(age)} ago.", Modifier.padding(12.dp))
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onRefresh, enabled = !state.refreshing) {
                Text(if (state.refreshing) "Reading..." else "Refresh")
            }
            listOf(5, 10).forEach {
                FilterChip(selected = interval == it, onClick = { onInterval(it) }, label = { Text("Every $it s") })
            }
        }
        SwitchRow("Record history every 15 minutes in the background", background, onBackground)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MetricCards(s: Snapshot, rates: Rates) {
    val net = s.mainInterface?.let { rates.network[it.name] }
    val root = s.mounts.firstOrNull { it.path == "/" } ?: s.mounts.firstOrNull()
    val battery = s.battery
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Equal cards: two across on a phone, four on a tablet.
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            maxItemsInEachRow = if (maxWidth >= 600.dp) 4 else 2
        ) {
            val card = Modifier.weight(1f)
            Metric("CPU", percent(rates.cpuPercent), card,
                s.cpu.load.firstOrNull()?.let { "load ${number(it, 2)}" }.orEmpty())
            Metric("CPU temperature", degrees(s.cpuSensor?.celsius), card)
            Metric("RAM", percent(s.memory.usedPercent), card,
                "${bytes(s.memory.used)} of ${bytes(s.memory.total)}")
            Metric("Storage ${root?.path.orEmpty()}", percent(root?.usedPercent), card,
                root?.let { "${formatBytes(it.available)} free" }.orEmpty())
            Metric("Download", speed(net?.down), card)
            Metric("Upload", speed(net?.up), card)
            Metric("Battery", battery?.percent?.let { percent(it) } ?: NA, card, battery?.status.orEmpty())
            Metric(
                "Power",
                when (s.onMains) { true -> "AC connected"; false -> "On battery"; null -> NA },
                card,
                battery?.watts?.takeIf { battery.status == "Discharging" }?.let { "≈ ${number(it, 1)} W draw" }.orEmpty()
            )
        }
    }
}

@Composable
private fun Graphs(samples: List<SampleEntity>, range: HistoryRange, now: Long) {
    val main = MaterialTheme.colorScheme.primary
    val second = MaterialTheme.colorScheme.secondary
    fun line(name: String, color: androidx.compose.ui.graphics.Color = main, value: (SampleEntity) -> Double?) =
        Line(name, samples.map { Point(it.time, value(it)) }, color)

    val percentLabel: (Double) -> String = { number(it) + " %" }
    val degreeLabel: (Double) -> String = { number(it) + " °C" }
    val speedLabel: (Double) -> String = { formatBytes(it.toLong()) + "/s" }

    LineChart("CPU usage", listOf(line("CPU") { it.cpu }), range, now, percentLabel, top = 100.0)
    LineChart("CPU temperature", listOf(line("CPU") { it.cpuTemp }), range, now, degreeLabel,
        top = maxOf(100.0, samples.mapNotNull { it.cpuTemp }.maxOrNull() ?: 0.0))
    LineChart("NVMe temperature", listOf(line("NVMe") { it.nvmeTemp }), range, now, degreeLabel,
        top = maxOf(100.0, samples.mapNotNull { it.nvmeTemp }.maxOrNull() ?: 0.0))
    LineChart("RAM usage", listOf(line("RAM") { it.ram }), range, now, percentLabel, top = 100.0)
    LineChart("Network", listOf(line("Download") { it.netDown }, line("Upload", second) { it.netUp }),
        range, now, speedLabel)
    LineChart("Disk activity", listOf(line("Read") { it.diskRead }, line("Write", second) { it.diskWrite }),
        range, now, speedLabel)
    LineChart("Storage used", listOf(line("/") { it.diskUsed }), range, now, percentLabel, top = 100.0)
    LineChart("Battery", listOf(line("Battery") { it.battery }), range, now, percentLabel, top = 100.0)
}

@Composable
private fun Details(s: Snapshot, rates: Rates) {
    Section("CPU") {
        InfoRow("Model", s.cpu.model ?: NA)
        InfoRow("Cores / threads", "${s.cpu.cores ?: NA} / ${s.cpu.threads ?: NA}")
        InfoRow("Frequency (average)", s.cpu.mhz?.let { number(it / 1000, 2) + " GHz" } ?: NA)
        InfoRow("Load 1 / 5 / 15 min", if (s.cpu.load.size == 3) s.cpu.load.joinToString(" / ") { number(it, 2) } else NA)
        rates.perCore.forEachIndexed { i, value -> Meter("Thread $i", value, percent(value)) }
    }

    Section("Temperatures") {
        InfoRow("CPU package", degrees(s.cpuSensor?.celsius))
        InfoRow("NVMe SSD", degrees(s.nvmeSensor?.celsius))
        if (s.coreSensors.isEmpty()) InfoRow("Per core", NA)
        s.sensors.filter { it != s.cpuSensor && it != s.nvmeSensor }.forEach {
            InfoRow("${it.chip} · ${it.label}", degrees(it.celsius))
        }
        if (s.sensors.isEmpty()) Text("This server exposes no temperature sensors.", style = MaterialTheme.typography.bodySmall)
    }

    Section("Memory") {
        Meter("RAM", s.memory.usedPercent, percent(s.memory.usedPercent))
        InfoRow("Total", bytes(s.memory.total))
        InfoRow("Used", bytes(s.memory.used))
        InfoRow("Available", bytes(s.memory.available))
        InfoRow("Free", bytes(s.memory.free))
        if (s.memory.swapTotal == 0L) {
            InfoRow("Swap", "Not configured")
        } else {
            InfoRow("Swap total", bytes(s.memory.swapTotal))
            InfoRow("Swap used", bytes(s.memory.swapUsed))
            InfoRow("Swap free", bytes(s.memory.swapFree))
        }
    }

    Section("Storage") {
        if (s.mounts.isEmpty()) Text(NA)
        s.mounts.forEach { m ->
            Text("${m.path} · ${m.type}${m.media?.let { " · $it" }.orEmpty()}", style = MaterialTheme.typography.titleSmall)
            Meter("Used", m.usedPercent, "${percent(m.usedPercent)} · ${formatBytes(m.used)} of ${formatBytes(m.total)}")
            InfoRow("Available", formatBytes(m.available))
            val io = rates.disks[m.path]
            InfoRow("Read / write", if (io == null) NA else "${speed(io.read)} / ${speed(io.write)}")
        }
        s.nvme.forEach { InfoRow(it.name, listOfNotNull(it.model, it.state).joinToString(" · ").ifEmpty { NA }) }
        if (s.nvme.isNotEmpty()) {
            Text("Drive wear (SMART) needs root on the server, so it is not read.",
                style = MaterialTheme.typography.bodySmall)
        }
    }

    Section("Network") {
        InfoRow("Status", s.mainInterface?.let { "${it.name} · ${it.state ?: "unknown"}" } ?: "No default route")
        s.interfaces.forEach { i ->
            Text(i.name + if (i.isDefault) " (default)" else "", style = MaterialTheme.typography.titleSmall)
            InfoRow("Address", i.addresses.joinToString().ifEmpty { NA })
            val now = rates.network[i.name]
            InfoRow("Down / up now", if (now == null) NA else "${speed(now.down)} / ${speed(now.up)}")
            InfoRow("Received since boot", formatBytes(i.received))
            InfoRow("Sent since boot", formatBytes(i.sent))
        }
    }

    Section("Battery and power") {
        InfoRow("AC adapter", when (s.onMains) { true -> "Connected"; false -> "Not connected"; null -> NA })
        if (s.batteries.isEmpty()) Text("This server reports no battery.", style = MaterialTheme.typography.bodySmall)
        s.batteries.forEach { b ->
            Text(listOfNotNull(b.name, b.model).joinToString(" · "), style = MaterialTheme.typography.titleSmall)
            InfoRow("Charge", percent(b.percent))
            InfoRow("Status", b.status ?: NA)
            InfoRow("Voltage (measured)", volts(b.volts))
            InfoRow("Current (measured)", b.amps?.let { number(it, 2) + " A" } ?: NA)
            InfoRow(if (b.wattsCalculated) "Watts (calculated: V × A)" else "Watts (measured)",
                b.watts?.let { number(it, 1) + " W" } ?: NA)
            InfoRow("Health", b.health?.let { "${number(it)} % of design capacity" } ?: NA)
            if (b.full != null && b.design != null) {
                InfoRow("Full / design", "${number(b.full!!, 2)} / ${number(b.design!!, 2)} ${b.unit.orEmpty()}")
            }
            InfoRow("Charge cycles", b.cycles?.toString() ?: NA)
            InfoRow(
                if (b.status == "Charging") "Full in (estimate)" else "Time left (estimate)",
                formatDuration(b.secondsRemaining?.toLong()).takeIf { b.secondsRemaining != null } ?: NA
            )
        }
        val draw = s.battery?.takeIf { it.status == "Discharging" }?.watts
        InfoRow("System power (estimate)", draw?.let { "≈ ${number(it, 1)} W, from battery discharge" } ?: NA)
    }

    Section("System") {
        InfoRow("Operating system", s.system.os ?: NA)
        InfoRow("Kernel", s.system.kernel ?: NA)
        InfoRow("Architecture", s.system.arch ?: NA)
        InfoRow("Booted", s.system.bootTimeSeconds?.let { formatTime(it * 1000) } ?: NA)
        InfoRow("Uptime", uptime(s.system.uptimeSeconds))
        s.services.forEach { InfoRow(it.name, it.state.label) }
        InfoRow(
            "Tailscale network",
            s.tailscale?.let { t ->
                listOfNotNull(t.state, t.online?.let { if (it) "online" else "offline" }).joinToString(" · ")
            }?.ifEmpty { null } ?: NA
        )
        if (s.problems.isNotEmpty()) InfoRow("Could not read", s.problems.joinToString())
    }
}
