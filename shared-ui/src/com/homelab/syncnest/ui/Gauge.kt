package com.homelab.syncnest.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.cos
import kotlin.math.sin

private const val START = 135f
private const val SWEEP = 270f

/** Amber used for "getting high" on every theme. */
val WarnColor = Color(0xFFFFB020)

/**
 * A round dial. The needle sweeps in on first show and springs to each new reading; the arc
 * turns amber at [warnAt] and red at [dangerAt]. A null value shows an empty dial with "—".
 *
 * [scale] maps a value onto the dial, for example a square root so that small network speeds
 * are still visible on a gigabit dial.
 */
@Composable
fun RoundGauge(
    title: String,
    value: Double?,
    max: Double,
    format: (Double) -> String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    warnAt: Double? = null,
    dangerAt: Double? = null,
    accent: Color = MaterialTheme.colorScheme.primary,
    scale: (Double) -> Double = { it },
    diameter: Dp = 156.dp
) {
    val target = value?.coerceIn(0.0, max) ?: 0.0
    val anim = remember { Animatable(0f) }
    LaunchedEffect(target) {
        anim.animateTo(
            target.toFloat(),
            spring(dampingRatio = 0.62f, stiffness = Spring.StiffnessVeryLow)
        )
    }
    val shown = anim.value.toDouble()
    val level = when {
        value == null -> MaterialTheme.colorScheme.outline
        dangerAt != null && target >= dangerAt -> MaterialTheme.colorScheme.error
        warnAt != null && target >= warnAt -> WarnColor
        else -> accent
    }
    val color by animateColorAsState(level, tween(600), label = "gauge")
    val track = MaterialTheme.colorScheme.surfaceVariant
    val tick = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    val pulse = rememberInfiniteTransition(label = "glow")
    val glow by pulse.animateFloat(
        0.18f, 0.42f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse), label = "glow"
    )
    val fraction = if (max <= 0) 0f else (scale(shown) / scale(max)).toFloat().coerceIn(0f, 1f)

    Card(
        modifier.width(diameter + 24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = this.size.width * 0.085f
                    val inset = stroke / 2 + this.size.width * 0.05f
                    val arcSize = Size(this.size.width - inset * 2, this.size.height - inset * 2)
                    val topLeft = Offset(inset, inset)
                    val radius = arcSize.width / 2
                    val center = Offset(this.size.width / 2, this.size.height / 2)

                    // Ticks every 10 %.
                    for (i in 0..10) {
                        val angle = Math.toRadians((START + SWEEP * i / 10).toDouble())
                        val outer = radius + stroke * 0.95f
                        val inner = outer - stroke * (if (i % 5 == 0) 0.75f else 0.4f)
                        drawLine(
                            tick,
                            Offset(center.x + cos(angle).toFloat() * inner, center.y + sin(angle).toFloat() * inner),
                            Offset(center.x + cos(angle).toFloat() * outer, center.y + sin(angle).toFloat() * outer),
                            strokeWidth = stroke * 0.12f, cap = StrokeCap.Round
                        )
                    }
                    drawArc(track, START, SWEEP, false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
                    if (value != null && fraction > 0.002f) {
                        rotate(START, center) {
                            val brush = Brush.sweepGradient(
                                0f to color.copy(alpha = 0.35f),
                                (SWEEP / 360f) * fraction to color,
                                1f to color,
                                center = center
                            )
                            // Soft glow under the arc, then the arc itself.
                            drawArc(color.copy(alpha = glow * 0.5f), 0f, SWEEP * fraction, false, topLeft, arcSize,
                                style = Stroke(stroke * 1.9f, cap = StrokeCap.Round))
                            drawArc(brush, 0f, SWEEP * fraction, false, topLeft, arcSize,
                                style = Stroke(stroke, cap = StrokeCap.Round))
                        }
                        val end = Math.toRadians((START + SWEEP * fraction).toDouble())
                        val tip = Offset(center.x + cos(end).toFloat() * radius, center.y + sin(end).toFloat() * radius)
                        drawCircle(color.copy(alpha = glow), stroke * 1.05f, tip)
                        drawCircle(Color.White, stroke * 0.32f, tip)
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        if (value == null) "—" else format(shown),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = (diameter.value * 0.15f).sp,
                        maxLines = 1
                    )
                    if (subtitle.isNotEmpty() || value == null) {
                        Text(
                            if (value == null) "Unavailable" else subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 18.dp)
                        )
                    }
                }
            }
            Text(
                title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** Starts from zero and eases to [target]; used for counters that should roll rather than jump. */
@Composable
fun rememberRolling(target: Float): Float {
    val anim = remember { Animatable(0f) }
    LaunchedEffect(target) { anim.animateTo(target, tween(900, easing = FastOutSlowInEasing)) }
    return anim.value
}
