package com.mahanytt.decimalbattery.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

enum class AppTab(val label: String, val icon: ImageVector) {
    LIVE("LIVE", Icons.Rounded.Speed),
    STYLE("STYLE", Icons.Rounded.Tune),
    SYSTEM("SYSTEM", Icons.Rounded.Settings)
}

@Composable
fun InstrumentCard(
    eyebrow: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = InstrumentPalette.SurfaceMachined,
        border = BorderStroke(1.dp, InstrumentPalette.HairlineBorder),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (eyebrow != null || trailing != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (eyebrow != null) {
                        Text(
                            text = eyebrow.uppercase(Locale.US),
                            fontFamily = MonoFont,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                            letterSpacing = 1.2.sp,
                            color = InstrumentPalette.TitaniumGray
                        )
                    }
                    if (trailing != null) {
                        trailing()
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            content()
        }
    }
}

@Composable
fun StatusLedChip(
    label: String,
    active: Boolean,
    accentOverride: Color? = null
) {
    val dotColor = accentOverride ?: if (active) InstrumentPalette.SignalVolt else InstrumentPalette.SignalOrange
    val bgColor = dotColor.copy(alpha = 0.12f)
    Surface(
        color = bgColor,
        shape = CircleShape,
        border = BorderStroke(1.dp, dotColor.copy(alpha = 0.38f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Text(
                text = label.uppercase(Locale.US),
                fontFamily = MonoFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                letterSpacing = 0.8.sp,
                color = dotColor
            )
        }
    }
}

@Composable
fun SetupStepperCard(
    moduleActive: Boolean,
    directSysfsOk: Boolean,
    hasVectorCli: Boolean,
    busy: Boolean,
    onConfigureVector: () -> Unit,
    onUnlockSysfs: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = InstrumentPalette.SurfaceElevated,
        border = BorderStroke(1.dp, InstrumentPalette.SignalOrange.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "SETUP CHECKLIST",
                    fontFamily = MonoFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 11.sp,
                    letterSpacing = 1.2.sp,
                    color = InstrumentPalette.SignalOrange
                )
                Text(
                    text = "${(if (moduleActive) 1 else 0) + (if (directSysfsOk) 1 else 0)}/2 READY",
                    fontFamily = MonoFont,
                    fontSize = 11.sp,
                    color = InstrumentPalette.TitaniumGray
                )
            }

            StepRow(
                done = moduleActive,
                title = "Enable Xposed Module & Scope",
                subtitle = if (moduleActive) "Hooks active in SystemUI"
                else "Enable Decimal Battery in LSPosed / Vector & scope SystemUI"
            )
            if (!moduleActive && hasVectorCli) {
                Button(
                    onClick = onConfigureVector,
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = InstrumentPalette.SignalVolt,
                        contentColor = InstrumentPalette.OnSignalVolt
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(44.dp)
                ) {
                    Text(
                        "Auto-Enable in Vector",
                        fontFamily = BodyFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            StepRow(
                done = directSysfsOk,
                title = "Unlock Hardware Fuel Gauge",
                subtitle = if (directSysfsOk) "Direct 0.01% sysfs read access active"
                else "Grant read-only SELinux access for 0.01% raw SOC precision"
            )
            if (!directSysfsOk) {
                Button(
                    onClick = onUnlockSysfs,
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = InstrumentPalette.SignalVolt,
                        contentColor = InstrumentPalette.OnSignalVolt
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().height(44.dp)
                ) {
                    Text(
                        "Unlock Hardware Fuel Gauge",
                        fontFamily = BodyFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun StepRow(done: Boolean, title: String, subtitle: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(
            imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = null,
            tint = if (done) InstrumentPalette.SignalVolt else InstrumentPalette.SignalOrange,
            modifier = Modifier.size(18.dp)
        )
        Column {
            Text(
                text = title,
                fontFamily = BodyFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
                color = InstrumentPalette.BoneWhite
            )
            Text(
                text = subtitle,
                fontFamily = BodyFont,
                fontSize = 12.sp,
                color = InstrumentPalette.TitaniumGray
            )
        }
    }
}

@Composable
fun LiveSparklineCanvas(
    samples: List<Float>,
    isCharging: Boolean,
    ratePerMin: Double?
) {
    val lineColor = if (isCharging) InstrumentPalette.SignalVolt else InstrumentPalette.SignalOrange
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(InstrumentPalette.WellRecessed)
            .border(1.dp, InstrumentPalette.HairlineBorder, RoundedCornerShape(12.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "LIVE SOC TRACE (${samples.size} SAMPLES)",
                fontFamily = MonoFont,
                fontSize = 10.sp,
                letterSpacing = 0.9.sp,
                color = InstrumentPalette.MutedSteel
            )
            val rateLabel = when {
                ratePerMin == null -> "SAMPLING..."
                ratePerMin >= 0.005 -> String.format(Locale.US, "+%.2f%%/min", ratePerMin)
                ratePerMin <= -0.005 -> String.format(Locale.US, "%.2f%%/min", ratePerMin)
                else -> "0.00%/min"
            }
            Text(
                text = rateLabel,
                fontFamily = MonoFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 11.sp,
                color = lineColor
            )
        }

        Spacer(Modifier.height(8.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
        ) {
            val w = size.width
            val h = size.height
            // Subtle technical hairline grid
            for (i in 1..3) {
                val y = h * (i / 4f)
                drawLine(
                    color = Color(0xFF1D1D22),
                    start = Offset(0f, y),
                    end = Offset(w, y),
                    strokeWidth = 1f
                )
            }

            if (samples.size < 2) {
                val midY = h * 0.5f
                drawLine(
                    color = lineColor.copy(alpha = 0.4f),
                    start = Offset(0f, midY),
                    end = Offset(w, midY),
                    strokeWidth = 2f
                )
                return@Canvas
            }

            val minV = samples.minOrNull() ?: 0f
            val maxV = samples.maxOrNull() ?: 100f
            val span = (maxV - minV).coerceAtLeast(0.05f)
            val padY = h * 0.14f
            val usableH = (h - padY * 2f).coerceAtLeast(8f)

            val strokePath = Path()
            val fillPath = Path()
            var lastPt = Offset.Zero

            samples.forEachIndexed { idx, v ->
                val x = (idx.toFloat() / (samples.size - 1).coerceAtLeast(1)) * w
                val norm = (v - minV) / span
                val y = h - padY - (norm * usableH)
                val pt = Offset(x, y)
                if (idx == 0) {
                    strokePath.moveTo(pt.x, pt.y)
                    fillPath.moveTo(pt.x, h)
                    fillPath.lineTo(pt.x, pt.y)
                } else {
                    strokePath.lineTo(pt.x, pt.y)
                    fillPath.lineTo(pt.x, pt.y)
                }
                lastPt = pt
            }
            fillPath.lineTo(lastPt.x, h)
            fillPath.close()

            drawPath(
                path = fillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        lineColor.copy(alpha = 0.22f),
                        Color.Transparent
                    )
                )
            )
            drawPath(
                path = strokePath,
                color = lineColor,
                style = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawCircle(
                color = lineColor.copy(alpha = 0.28f),
                radius = 9f,
                center = lastPt
            )
            drawCircle(
                color = lineColor,
                radius = 4.5f,
                center = lastPt
            )
        }
    }
}

@Composable
fun <T> SegmentedTrack(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(InstrumentPalette.WellRecessed)
            .border(1.dp, InstrumentPalette.HairlineBorder, RoundedCornerShape(12.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { (value, label) ->
            val isSelected = value == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(
                        if (isSelected) InstrumentPalette.SignalVolt else Color.Transparent
                    )
                    .clickable { onSelect(value) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontFamily = MonoFont,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (isSelected) InstrumentPalette.OnSignalVolt else InstrumentPalette.TitaniumGray
                )
            }
        }
    }
}

@Composable
fun PrecisionSlider(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onReset: (() -> Unit)? = null
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                fontFamily = BodyFont,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                color = InstrumentPalette.BoneWhite
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = valueLabel,
                    fontFamily = MonoFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = InstrumentPalette.SignalVolt
                )
                if (onReset != null) {
                    Icon(
                        imageVector = Icons.Rounded.RestartAlt,
                        contentDescription = "Reset",
                        tint = InstrumentPalette.TitaniumGray,
                        modifier = Modifier
                            .size(18.dp)
                            .clickable(onClick = onReset)
                    )
                }
            }
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = InstrumentPalette.SignalVolt,
                activeTrackColor = InstrumentPalette.SignalVolt,
                inactiveTrackColor = InstrumentPalette.WellRecessed
            )
        )
    }
}

@Composable
fun SurfaceToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(
                text = title,
                fontFamily = BodyFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                color = InstrumentPalette.BoneWhite
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontFamily = BodyFont,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = InstrumentPalette.TitaniumGray
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = InstrumentPalette.OnSignalVolt,
                checkedTrackColor = InstrumentPalette.SignalVolt,
                uncheckedThumbColor = InstrumentPalette.TitaniumGray,
                uncheckedTrackColor = InstrumentPalette.WellRecessed,
                uncheckedBorderColor = InstrumentPalette.HairlineBorder
            )
        )
    }
}

@Composable
fun TelemetryCell(
    label: String,
    value: String,
    accent: Color = InstrumentPalette.BoneWhite,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = label.uppercase(Locale.US),
            fontFamily = MonoFont,
            fontWeight = FontWeight.Medium,
            fontSize = 10.sp,
            letterSpacing = 0.8.sp,
            color = InstrumentPalette.MutedSteel
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = value,
            fontFamily = MonoFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            color = accent,
            maxLines = 1
        )
    }
}

@Composable
fun InfoKeyValueRow(key: String, value: String, valueColor: Color = InstrumentPalette.BoneWhite) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = key,
            fontFamily = BodyFont,
            fontSize = 13.sp,
            color = InstrumentPalette.TitaniumGray
        )
        Text(
            text = value,
            fontFamily = MonoFont,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun BottomInstrumentNav(
    selectedTab: AppTab,
    onSelectTab: (AppTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = InstrumentPalette.SurfaceElevated.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, InstrumentPalette.HairlineBright),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            AppTab.entries.forEach { tab ->
                val selected = tab == selectedTab
                val bg = if (selected) InstrumentPalette.SignalVolt else Color.Transparent
                val fg = if (selected) InstrumentPalette.OnSignalVolt else InstrumentPalette.TitaniumGray
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(bg)
                        .clickable { onSelectTab(tab) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = tab.label,
                        tint = fg,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = tab.label,
                        fontFamily = MonoFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        letterSpacing = 0.8.sp,
                        color = fg
                    )
                }
            }
        }
    }
}
