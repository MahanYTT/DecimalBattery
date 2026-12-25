package com.mahanytt.decimalbattery.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.HardwareTelemetry
import com.mahanytt.decimalbattery.core.number
import java.util.Locale
import kotlin.math.abs

@Composable
fun LiveTab(
    telemetry: HardwareTelemetry?,
    settings: DecimalBatterySettings,
    trace: List<TraceSample>,
    moduleActive: Boolean,
    hasVectorCli: Boolean,
    busy: Boolean,
    onUpdateSettings: ((DecimalBatterySettings) -> DecimalBatterySettings) -> Unit,
    onConfigureVector: () -> Unit,
    onUnlockSysfs: () -> Unit
) {
    if (telemetry != null && (!moduleActive || !telemetry.directSysfsReadable)) {
        SetupCard(
            moduleActive = moduleActive,
            sysfsUnlocked = telemetry.directSysfsReadable,
            hasVectorCli = hasVectorCli,
            busy = busy,
            onConfigureVector = onConfigureVector,
            onUnlockSysfs = onUnlockSysfs
        )
    }
    BatteryCard(telemetry, settings, trace)
    SectionCard {
        ToggleRow(
            title = "Show decimals",
            subtitle = "Turns every hooked surface on or off right away",
            checked = settings.enabled,
            onCheckedChange = { on -> onUpdateSettings { it.copy(enabled = on) } }
        )
    }
}

@Composable
private fun BatteryCard(telemetry: HardwareTelemetry?, settings: DecimalBatterySettings, trace: List<TraceSample>) {
    val snap = telemetry?.snapshot
    val percent = snap?.percent ?: 0.0
    val charging = telemetry?.status.equals("Charging", ignoreCase = true)
    val color = if (snap == null) Palette.TextMuted else batteryColor(percent, charging)
    val number = if (snap == null) "--" else settings.number(percent)
    val split = number.indexOfAny(charArrayOf('.', ',')).let { if (it < 0) number.length else it }

    SectionCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = snap?.backend?.badgeLabel ?: "Reading fuel gauge",
                fontFamily = BodyFont,
                fontWeight = FontWeight.Medium,
                fontSize = 14.sp,
                color = Palette.TextMuted
            )
            telemetry?.status?.let { StatusChip(it, if (charging) Palette.Volt else Palette.TextMuted) }
        }
        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier
                .padding(top = 6.dp)
                .clearAndSetSemantics { contentDescription = "Battery $number percent" }
        ) {
            BigNumber(number.substring(0, split), 84, Modifier.alignByBaseline())
            BigNumber(number.substring(split), 46, Modifier.alignByBaseline())
            Text(
                text = "%",
                fontFamily = DisplayFont,
                fontWeight = FontWeight.Medium,
                fontSize = 28.sp,
                color = Palette.TextMuted,
                modifier = Modifier.padding(start = 5.dp).alignByBaseline()
            )
        }
        Spacer(Modifier.height(6.dp))
        BatteryGauge(percent, color)
        Spacer(Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Caption("Android reports ${snap?.intCapacity ?: "--"}%")
            Caption(rateLabel(trace))
        }

        Spacer(Modifier.height(16.dp))
        TraceChart(
            samples = trace.map { it.percent },
            color = color,
            description = "Battery level over the last three minutes, ${rateLabel(trace)}"
        )
        Spacer(Modifier.height(16.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            Stat("Voltage", telemetry?.voltageMv.format { "%.2f V".us(it / 1000.0) }, Modifier.weight(1f))
            Stat("Current", telemetry?.currentMa.format { "$it mA" }, Modifier.weight(1.15f))
            Stat("Power", telemetry?.powerWatts.format { "%.1f W".us(abs(it)) }, Modifier.weight(0.9f))
            Stat("Temp", telemetry?.tempCelsius.format { "%.1f\u00B0C".us(it) }, Modifier.weight(0.95f))
        }
    }
}

@Composable
private fun BigNumber(text: String, size: Int, modifier: Modifier) {
    Text(
        text = text,
        fontFamily = DisplayFont,
        fontWeight = FontWeight.SemiBold,
        fontSize = size.sp,
        letterSpacing = (-0.03 * size).sp,
        style = TextStyle(fontFeatureSettings = TABULAR),
        color = Palette.Text,
        maxLines = 1,
        modifier = modifier
    )
}

@Composable
private fun Caption(text: String) {
    Text(
        text = text,
        fontFamily = BodyFont,
        fontSize = 14.sp,
        style = TextStyle(fontFeatureSettings = TABULAR),
        color = Palette.TextMuted
    )
}

private inline fun <T : Any> T?.format(block: (T) -> String): String = this?.let(block) ?: "--"

private fun String.us(value: Double): String = String.format(Locale.US, this, value)

/** Needs half a minute of readings before a rate means anything at 0.01% resolution. */
private fun rateLabel(trace: List<TraceSample>): String {
    val first = trace.firstOrNull() ?: return "Measuring rate"
    val last = trace.last()
    val minutes = (last.timeMs - first.timeMs) / 60_000.0
    if (minutes < 0.5) return "Measuring rate"
    val rate = (last.percent - first.percent) / minutes
    return if (abs(rate) < 0.005) "Holding steady" else "%+.2f%% per min".us(rate)
}

@Composable
private fun SetupCard(
    moduleActive: Boolean,
    sysfsUnlocked: Boolean,
    hasVectorCli: Boolean,
    busy: Boolean,
    onConfigureVector: () -> Unit,
    onUnlockSysfs: () -> Unit
) {
    SectionCard(title = "Finish setup") {
        SetupStep(
            done = moduleActive,
            title = "Enable the module",
            subtitle = if (moduleActive) "Active in LSPosed / Vector"
            else "Turn on Decimal Battery in LSPosed or Vector and scope SystemUI"
        )
        if (!moduleActive && hasVectorCli) {
            Spacer(Modifier.height(10.dp))
            PrimaryAction("Enable in Vector", onConfigureVector, enabled = !busy)
        }
        Spacer(Modifier.height(14.dp))
        SetupStep(
            done = sysfsUnlocked,
            title = "Unlock the fuel gauge",
            subtitle = if (sysfsUnlocked) "Reading the hardware directly"
            else "Grants read-only access to the battery's raw level"
        )
        if (!sysfsUnlocked) {
            Spacer(Modifier.height(10.dp))
            PrimaryAction("Unlock fuel gauge", onUnlockSysfs, enabled = !busy)
        }
    }
}

@Composable
private fun SetupStep(done: Boolean, title: String, subtitle: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(
            imageVector = if (done) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
            contentDescription = if (done) "Done" else "To do",
            tint = if (done) Palette.Volt else Palette.Amber,
            modifier = Modifier.padding(top = 1.dp).size(20.dp)
        )
        Column {
            Text(
                text = title,
                fontFamily = BodyFont,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                color = Palette.Text
            )
            Text(
                text = subtitle,
                fontFamily = BodyFont,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = Palette.TextMuted
            )
        }
    }
}
