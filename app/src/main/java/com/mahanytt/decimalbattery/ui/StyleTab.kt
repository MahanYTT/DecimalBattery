package com.mahanytt.decimalbattery.ui

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import kotlin.math.roundToInt

@Composable
fun StyleTab(
    settings: DecimalBatterySettings,
    onUpdateSettings: ((DecimalBatterySettings) -> DecimalBatterySettings) -> Unit
) {
    val separator = if (settings.useCommaDecimal) ',' else '.'
    SectionCard(title = "Number") {
        FieldLabel("Precision")
        SegmentedChoice(
            options = listOf(1 to "41${separator}2", 2 to "41${separator}25"),
            selected = settings.decimalPlaces,
            onSelect = { places -> onUpdateSettings { it.copy(decimalPlaces = places) } }
        )
        Spacer(Modifier.height(16.dp))
        FieldLabel("Decimal separator")
        SegmentedChoice(
            options = listOf(false to "Dot  41.2", true to "Comma  41,2"),
            selected = settings.useCommaDecimal,
            onSelect = { comma -> onUpdateSettings { it.copy(useCommaDecimal = comma) } }
        )
        Spacer(Modifier.height(10.dp))
        ToggleRow(
            title = "Plain 100 when full",
            subtitle = "Shows 100 instead of 100${separator}0",
            checked = settings.keepHundredClean,
            onCheckedChange = { on -> onUpdateSettings { it.copy(keepHundredClean = on) } }
        )
    }

    SectionCard(
        title = "Status bar pill",
        trailing = {
            val defaults = DecimalBatterySettings()
            if (settings.pillWidthBoostPct != defaults.pillWidthBoostPct ||
                settings.pillTextScalePct != defaults.pillTextScalePct
            ) {
                TextButton(onClick = {
                    onUpdateSettings {
                        it.copy(
                            pillWidthBoostPct = defaults.pillWidthBoostPct,
                            pillTextScalePct = defaults.pillTextScalePct
                        )
                    }
                }) {
                    Text("Reset", fontFamily = BodyFont, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                }
            }
        }
    ) {
        ValueSlider(
            title = "Padding",
            valueLabel = if (settings.pillWidthBoostPct > 0) "+${settings.pillWidthBoostPct}%" else "${settings.pillWidthBoostPct}%",
            value = settings.pillWidthBoostPct.toFloat(),
            range = -15f..45f,
            onValueChange = { v -> onUpdateSettings { it.copy(pillWidthBoostPct = v.roundToInt()) } }
        )
        Spacer(Modifier.height(4.dp))
        ValueSlider(
            title = "Font size",
            valueLabel = "${settings.pillTextScalePct}%",
            value = settings.pillTextScalePct.toFloat(),
            range = 75f..105f,
            onValueChange = { v -> onUpdateSettings { it.copy(pillTextScalePct = v.roundToInt()) } }
        )
    }

    SectionCard(title = "Refresh rate") {
        SegmentedChoice(
            options = listOf(250L to "\u00BC s", 500L to "\u00BD s", 1000L to "1 s", 2000L to "2 s"),
            selected = settings.updateIntervalMs,
            onSelect = { ms -> onUpdateSettings { it.copy(updateIntervalMs = ms) } }
        )
        Spacer(Modifier.height(10.dp))
        Text(
            text = "How often the level is read while it changes. It slows to every 3 s when the " +
                "number holds still and stops with the screen off.",
            fontFamily = BodyFont,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = Palette.TextMuted
        )
    }

    SectionCard(title = "Where decimals show") {
        ToggleRow(
            title = "Status bar and Quick Settings",
            subtitle = "One UI 7\u20139 pill, Pixel Status Icons, AOSP battery",
            checked = settings.statusBarEnabled,
            onCheckedChange = { on -> onUpdateSettings { it.copy(statusBarEnabled = on) } }
        )
        RowDivider()
        ToggleRow(
            title = "Lock screen and charging",
            subtitle = "Charging text, Now Bar, status chip, notification",
            checked = settings.lockScreenEnabled,
            onCheckedChange = { on -> onUpdateSettings { it.copy(lockScreenEnabled = on) } }
        )
        RowDivider()
        ToggleRow(
            title = "Always On Display",
            subtitle = "Battery icon and charging info",
            checked = settings.aodEnabled,
            onCheckedChange = { on -> onUpdateSettings { it.copy(aodEnabled = on) } }
        )
        RowDivider()
        ToggleRow(
            title = "Settings and Device Care",
            subtitle = "Battery page and About phone",
            checked = settings.settingsEnabled,
            onCheckedChange = { on -> onUpdateSettings { it.copy(settingsEnabled = on) } }
        )
    }
}
