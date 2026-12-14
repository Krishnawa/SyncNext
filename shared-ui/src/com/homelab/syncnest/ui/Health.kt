package com.homelab.syncnest.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.homelab.tgsync.core.Rates
import com.homelab.tgsync.core.Snapshot
import kotlin.math.sqrt

private const val NA = "Unavailable"
private const val GIGABIT = 125_000_000.0

/** The main readings as round dials. Shared by the Android and desktop apps. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HealthGauges(s: Snapshot, rates: Rates, modifier: Modifier = Modifier, diameter: Dp = 140.dp) {
    val root = s.mounts.firstOrNull { it.path == "/" } ?: s.mounts.firstOrNull()
    val net = s.mainInterface?.let { rates.network[it.name] }
    val cpuTemp = s.cpuSensor
    val battery = s.battery
    val percent: (Double) -> String = { Fmt.number(it) + "%" }
    val degrees: (Double) -> String = { Fmt.number(it) + "°C" }
    val speed: (Double) -> String = { Fmt.speed(it) }
    val secondary = MaterialTheme.colorScheme.secondary
    val tertiary = MaterialTheme.colorScheme.tertiary

    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        RoundGauge("CPU", rates.cpuPercent, 100.0, percent, diameter = diameter,
            subtitle = s.cpu.load.firstOrNull()?.let { "load " + Fmt.number(it, 2) }.orEmpty(),
            warnAt = 70.0, dangerAt = 90.0)
        RoundGauge("RAM", s.memory.usedPercent, 100.0, percent, diameter = diameter,
            subtitle = s.memory.used?.let { Fmt.bytes(it) + " used" }.orEmpty(), warnAt = 75.0, dangerAt = 90.0,
            accent = secondary)
        RoundGauge("CPU temperature", cpuTemp?.celsius, cpuTemp?.critical?.takeIf { it > 40 } ?: 105.0, degrees,
            diameter = diameter, subtitle = cpuTemp?.label.orEmpty(), warnAt = 75.0, dangerAt = 90.0, accent = tertiary)
        RoundGauge("Storage ${root?.path.orEmpty()}", root?.usedPercent, 100.0, percent, diameter = diameter,
            subtitle = root?.let { Fmt.bytes(it.available) + " free" }.orEmpty(), warnAt = 80.0, dangerAt = 92.0)
        RoundGauge("Download", net?.down, GIGABIT, speed, diameter = diameter, subtitle = s.mainInterface?.name.orEmpty(),
            accent = secondary, scale = { sqrt(it) })
        RoundGauge("Upload", net?.up, GIGABIT, speed, diameter = diameter, subtitle = s.mainInterface?.name.orEmpty(),
            accent = tertiary, scale = { sqrt(it) })
        s.nvmeSensor?.let {
            RoundGauge("NVMe temperature", it.celsius, it.critical?.takeIf { c -> c > 40 } ?: 85.0, degrees,
                diameter = diameter, warnAt = 60.0, dangerAt = 75.0, accent = tertiary)
        }
        if (battery != null) {
            RoundGauge("Battery", battery.percent, 100.0, percent, diameter = diameter,
                subtitle = battery.status.orEmpty(), accent = secondary)
        }
    }
}

/** A card with a title that can be folded away. */
@Composable
fun Panel(
    title: String,
    modifier: Modifier = Modifier,
    collapsible: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    var open by rememberSaveable(title) { mutableStateOf(true) }
    Card(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth().then(if (collapsible) Modifier.clickable { open = !open } else Modifier),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (collapsible) {
                    Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null)
                }
            }
            AnimatedVisibility(
                open,
                enter = expandVertically(tween(300)) + fadeIn(tween(300)),
                exit = shrinkVertically(tween(250)) + fadeOut(tween(200))
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
            }
        }
    }
}

@Composable
fun InfoLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(0.42f), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Meter(label: String, percent: Double?, detail: String) {
    Text("$label: $detail", style = MaterialTheme.typography.bodySmall)
    if (percent != null) {
        val shown = rememberRolling((percent / 100).toFloat())
        LinearProgressIndicator(
            progress = { shown.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth(),
            color = when {
                percent >= 90 -> MaterialTheme.colorScheme.error
                percent >= 75 -> WarnColor
                else -> MaterialTheme.colorScheme.primary
            }
        )
    }
}

private fun pct(value: Double?) = value?.let { Fmt.number(it) + " %" } ?: NA
private fun deg(value: Double?) = value?.let { Fmt.number(it) + " °C" } ?: NA
private fun spd(value: Double?) = value?.let { Fmt.speed(it) } ?: NA
private fun byt(value: Long?) = value?.let { Fmt.bytes(it) } ?: NA

fun uptimeText(seconds: Double?): String = seconds?.toLong()?.let { Fmt.duration(it) } ?: NA

/** Every detail the server reports, in foldable sections. */
@Composable
fun HealthDetails(s: Snapshot, rates: Rates) {
    Panel("CPU", collapsible = true) {
        InfoLine("Model", s.cpu.model ?: NA)
        InfoLine("Cores / threads", "${s.cpu.cores ?: NA} / ${s.cpu.threads ?: NA}")
        InfoLine("Frequency (average)", s.cpu.mhz?.let { Fmt.number(it / 1000, 2) + " GHz" } ?: NA)
        InfoLine("Load 1 / 5 / 15 min", if (s.cpu.load.size == 3) s.cpu.load.joinToString(" / ") { Fmt.number(it, 2) } else NA)
        rates.perCore.forEachIndexed { i, value -> Meter("Thread $i", value, pct(value)) }
    }
    Panel("Temperatures", collapsible = true) {
        InfoLine("CPU package", deg(s.cpuSensor?.celsius))
        InfoLine("NVMe SSD", deg(s.nvmeSensor?.celsius))
        s.sensors.filter { it != s.cpuSensor && it != s.nvmeSensor }.forEach {
            InfoLine("${it.chip} · ${it.label}", deg(it.celsius))
        }
        if (s.sensors.isEmpty()) Text("This server exposes no temperature sensors.", style = MaterialTheme.typography.bodySmall)
    }
    Panel("Memory", collapsible = true) {
        Meter("RAM", s.memory.usedPercent, pct(s.memory.usedPercent))
        InfoLine("Total", byt(s.memory.total))
        InfoLine("Used", byt(s.memory.used))
        InfoLine("Available", byt(s.memory.available))
        if (s.memory.swapTotal == 0L) InfoLine("Swap", "Not configured")
        else InfoLine("Swap used", "${byt(s.memory.swapUsed)} of ${byt(s.memory.swapTotal)}")
    }
    Panel("Storage", collapsible = true) {
        if (s.mounts.isEmpty()) Text(NA)
        s.mounts.forEach { m ->
            Text("${m.path} · ${m.type}${m.media?.let { " · $it" }.orEmpty()}", style = MaterialTheme.typography.titleSmall)
            Meter("Used", m.usedPercent, "${pct(m.usedPercent)} · ${Fmt.bytes(m.used)} of ${Fmt.bytes(m.total)}")
            val io = rates.disks[m.path]
            InfoLine("Read / write", if (io == null) NA else "${spd(io.read)} / ${spd(io.write)}")
        }
        s.nvme.forEach { InfoLine(it.name, listOfNotNull(it.model, it.state).joinToString(" · ").ifEmpty { NA }) }
    }
    Panel("Network", collapsible = true) {
        s.interfaces.forEach { i ->
            Text(i.name + if (i.isDefault) " (default)" else "", style = MaterialTheme.typography.titleSmall)
            InfoLine("Address", i.addresses.joinToString().ifEmpty { NA })
            val now = rates.network[i.name]
            InfoLine("Down / up now", if (now == null) NA else "${spd(now.down)} / ${spd(now.up)}")
            InfoLine("Received / sent since boot", "${Fmt.bytes(i.received)} / ${Fmt.bytes(i.sent)}")
        }
    }
    Panel("Battery and power", collapsible = true) {
        InfoLine("AC adapter", when (s.onMains) { true -> "Connected"; false -> "Not connected"; null -> NA })
        if (s.batteries.isEmpty()) Text("This server reports no battery.", style = MaterialTheme.typography.bodySmall)
        s.batteries.forEach { b ->
            InfoLine("Charge", pct(b.percent))
            InfoLine("Status", b.status ?: NA)
            InfoLine("Power", b.watts?.let { Fmt.number(it, 1) + " W" + if (b.wattsCalculated) " (V × A)" else "" } ?: NA)
            InfoLine("Health", b.health?.let { "${Fmt.number(it)} % of design capacity" } ?: NA)
            InfoLine("Charge cycles", b.cycles?.toString() ?: NA)
        }
    }
    Panel("System", collapsible = true) {
        InfoLine("Hostname", s.system.hostname ?: NA)
        InfoLine("Operating system", s.system.os ?: NA)
        InfoLine("Kernel", s.system.kernel ?: NA)
        InfoLine("Uptime", uptimeText(s.system.uptimeSeconds))
        s.services.forEach { InfoLine(it.name, it.state.label) }
        InfoLine("Tailscale", s.tailscaleAddress ?: NA)
        if (s.problems.isNotEmpty()) InfoLine("Could not read", s.problems.joinToString())
    }
}
