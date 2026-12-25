package com.mahanytt.decimalbattery.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class AppTab(val label: String, val icon: ImageVector) {
    LIVE("Live", Icons.Rounded.Speed),
    STYLE("Style", Icons.Rounded.Tune),
    SYSTEM("System", Icons.Rounded.Settings)
}

@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, Palette.Hairline),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            if (title != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = title,
                        fontFamily = DisplayFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 17.sp,
                        color = Palette.Text,
                        modifier = Modifier.semantics { heading() }
                    )
                    trailing?.invoke()
                }
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
fun RowDivider() {
    HorizontalDivider(color = Palette.Hairline, modifier = Modifier.padding(vertical = 6.dp))
}

@Composable
fun FieldLabel(text: String) {
    Text(
        text = text,
        fontFamily = BodyFont,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        color = Palette.TextMuted,
        modifier = Modifier.padding(bottom = 8.dp)
    )
}

@Composable
fun StatusChip(label: String, color: Color) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Box(Modifier.size(7.dp).clip(CircleShape).background(color))
        Text(
            text = label,
            fontFamily = BodyFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            maxLines = 1,
            color = color
        )
    }
}

@Composable
fun PrimaryAction(text: String, onClick: () -> Unit, enabled: Boolean, icon: ImageVector? = null) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.buttonColors(
            containerColor = Palette.Volt,
            contentColor = Palette.OnVolt,
            disabledContainerColor = Palette.Raised,
            disabledContentColor = Palette.TextMuted
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)
    ) { ActionLabel(text, icon) }
}

@Composable
fun SecondaryAction(text: String, onClick: () -> Unit, enabled: Boolean = true, icon: ImageVector? = null) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        border = BorderStroke(1.dp, Palette.HairlineBright),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = Palette.Text,
            disabledContentColor = Palette.TextMuted
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp)
    ) { ActionLabel(text, icon) }
}

@Composable
private fun ActionLabel(text: String, icon: ImageVector?) {
    if (icon != null) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(9.dp))
    }
    Text(
        text = text,
        fontFamily = BodyFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        textAlign = TextAlign.Center
    )
}

/** A battery that fills to the exact fraction, down to a sliver at 0.2%. */
@Composable
fun BatteryGauge(percent: Double, color: Color, modifier: Modifier = Modifier) {
    val fraction by animateFloatAsState((percent / 100.0).toFloat().coerceIn(0f, 1f), label = "gauge")
    Canvas(modifier.fillMaxWidth().height(34.dp)) {
        val nub = 5.dp.toPx()
        val gap = 3.dp.toPx()
        val body = Size(size.width - nub - gap, size.height)
        val radius = CornerRadius(11.dp.toPx())
        val outline = Path().apply { addRoundRect(RoundRect(Rect(Offset.Zero, body), radius)) }

        drawPath(outline, Palette.Raised)
        clipPath(outline) {
            val fill = (body.width * fraction).coerceAtLeast(if (fraction > 0f) 2.dp.toPx() else 0f)
            drawRect(color, size = Size(fill, body.height))
            for (quarter in 1..3) {
                val x = body.width * quarter / 4f
                drawLine(
                    color = Palette.Card.copy(alpha = 0.55f),
                    start = Offset(x, 0f),
                    end = Offset(x, body.height),
                    strokeWidth = 1.5.dp.toPx()
                )
            }
        }
        val nubHeight = size.height * 0.38f
        drawRoundRect(
            color = if (fraction >= 0.999f) color else Palette.Raised,
            topLeft = Offset(size.width - nub, (size.height - nubHeight) / 2f),
            size = Size(nub, nubHeight),
            cornerRadius = CornerRadius(2.5.dp.toPx())
        )
    }
}

/** Percentages over time, oldest first. The line sits in the middle until the level moves. */
@Composable
fun TraceChart(samples: List<Float>, color: Color, description: String, modifier: Modifier = Modifier) {
    Canvas(
        modifier
            .fillMaxWidth()
            .height(72.dp)
            .semantics { contentDescription = description }
    ) {
        val low = samples.minOrNull() ?: 0f
        val high = samples.maxOrNull() ?: 0f
        val span = (high - low).coerceAtLeast(0.06f)
        val middle = (high + low) / 2f
        val padding = 7.dp.toPx()
        val usable = size.height - padding * 2
        fun point(index: Int) = Offset(
            x = if (samples.size < 2) 0f else index * (size.width - padding) / (samples.size - 1),
            y = size.height / 2f - (samples[index] - middle) / span * usable
        )

        drawLine(Palette.Hairline, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
        if (samples.size < 2) return@Canvas

        val line = Path()
        for (i in samples.indices) point(i).let { if (i == 0) line.moveTo(it.x, it.y) else line.lineTo(it.x, it.y) }
        val end = point(samples.lastIndex)
        val area = Path().apply {
            addPath(line)
            lineTo(end.x, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.16f), Color.Transparent)))
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, radius = 3.5.dp.toPx(), center = end)
    }
}

@Composable
fun <T> SegmentedChoice(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Palette.Well)
            .border(1.dp, Palette.Hairline, RoundedCornerShape(14.dp))
            .padding(4.dp)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        for ((value, label) in options) {
            val isSelected = value == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (isSelected) Palette.Raised else Color.Transparent)
                    .selectable(isSelected, role = Role.RadioButton) { onSelect(value) },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontFamily = BodyFont,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    fontSize = 14.sp,
                    style = TextStyle(fontFeatureSettings = TABULAR),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (isSelected) Palette.Volt else Palette.TextMuted
                )
            }
        }
    }
}

@Composable
fun ValueSlider(
    title: String,
    valueLabel: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = title,
                fontFamily = BodyFont,
                fontWeight = FontWeight.Medium,
                fontSize = 15.sp,
                color = Palette.Text
            )
            Text(
                text = valueLabel,
                fontFamily = BodyFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                style = TextStyle(fontFeatureSettings = TABULAR),
                color = Palette.TextMuted
            )
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = Palette.Volt,
                activeTrackColor = Palette.Volt,
                inactiveTrackColor = Palette.Raised
            ),
            modifier = Modifier.semantics { contentDescription = title }
        )
    }
}

@Composable
fun ToggleRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 14.dp)) {
            Text(
                text = title,
                fontFamily = BodyFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                color = Palette.Text
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontFamily = BodyFont,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Palette.TextMuted
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Palette.OnVolt,
                checkedTrackColor = Palette.Volt,
                uncheckedThumbColor = Palette.TextMuted,
                uncheckedTrackColor = Palette.Well,
                uncheckedBorderColor = Palette.HairlineBright
            )
        )
    }
}

@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(text = label, fontFamily = BodyFont, fontSize = 13.sp, color = Palette.TextMuted)
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            fontFamily = DisplayFont,
            fontWeight = FontWeight.Medium,
            fontSize = 17.sp,
            style = TextStyle(fontFeatureSettings = TABULAR),
            color = Palette.Text,
            maxLines = 1
        )
    }
}

@Composable
fun InfoRow(key: String, value: String, valueColor: Color = Palette.Text) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = key, fontFamily = BodyFont, fontSize = 14.sp, color = Palette.TextMuted)
        Text(
            text = value,
            fontFamily = BodyFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            color = valueColor,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun BottomTabs(selected: AppTab, onSelect: (AppTab) -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Palette.Card,
        border = BorderStroke(1.dp, Palette.Hairline),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(6.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            for (tab in AppTab.entries) {
                val isSelected = tab == selected
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 50.dp)
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (isSelected) Palette.Raised else Color.Transparent)
                        .selectable(isSelected, role = Role.Tab) { onSelect(tab) },
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = tab.icon,
                        contentDescription = null,
                        tint = if (isSelected) Palette.Volt else Palette.TextMuted,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = tab.label,
                        fontFamily = BodyFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        color = if (isSelected) Palette.Text else Palette.TextMuted
                    )
                }
            }
        }
    }
}
