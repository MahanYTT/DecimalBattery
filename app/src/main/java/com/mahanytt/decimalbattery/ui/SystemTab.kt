package com.mahanytt.decimalbattery.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mahanytt.decimalbattery.core.DeviceEnvironment
import com.mahanytt.decimalbattery.core.HardwareTelemetry
import com.mahanytt.decimalbattery.core.RootManager

@Composable
fun SystemTab(
    telemetry: HardwareTelemetry?,
    environment: DeviceEnvironment?,
    moduleActive: Boolean,
    busy: Boolean,
    onUnlockSysfs: () -> Unit,
    onConfigureVector: () -> Unit,
    onRestartSystemUi: () -> Unit,
    onResetSettings: () -> Unit,
    onCopyDiagnostics: () -> Unit
) {
    val unlocked = telemetry?.directSysfsReadable == true
    fun state(ok: Boolean) = if (ok) Palette.Volt else Palette.Amber

    SectionCard(title = "Status") {
        InfoRow("Module", if (moduleActive) "Active" else "Not active", state(moduleActive))
        InfoRow("Fuel gauge", if (unlocked) "Unlocked" else "Locked", state(unlocked))
        InfoRow("Source", telemetry?.snapshot?.source ?: "--")
        InfoRow(
            "Root",
            environment?.rootManager?.label ?: "Checking",
            if (environment == null) Palette.Text else state(environment.rootManager != RootManager.NONE)
        )
        InfoRow("Device", environment?.let { "${it.manufacturer} ${it.model}" } ?: "--")
        InfoRow(
            "System",
            environment?.let { it.oneUiVersion ?: "Android ${it.androidRelease} (SDK ${it.sdkInt})" } ?: "--"
        )
        if (environment?.hasPixelStatusIcons == true) InfoRow("Icon mod", "Pixel Status Icons")
        InfoRow("SELinux", environment?.selinuxMode ?: "--")
    }

    SectionCard(title = "Actions") {
        if (unlocked) {
            SecondaryAction("Unlock fuel gauge again", onUnlockSysfs, enabled = !busy, icon = Icons.Rounded.LockOpen)
        } else {
            PrimaryAction("Unlock fuel gauge", onUnlockSysfs, enabled = !busy, icon = Icons.Rounded.LockOpen)
        }
        if (environment?.hasVectorCli == true) {
            Spacer(Modifier.height(10.dp))
            SecondaryAction("Set up Vector scope", onConfigureVector, enabled = !busy)
        }
        Spacer(Modifier.height(10.dp))
        SecondaryAction("Restart SystemUI", onRestartSystemUi, enabled = !busy, icon = Icons.Rounded.Refresh)
        Spacer(Modifier.height(10.dp))
        SecondaryAction("Reset settings", onResetSettings, enabled = !busy)
    }

    SectionCard(title = "Reporting a problem") {
        Text(
            text = "The report lists your device, root setup and battery source. Paste it into a GitHub issue.",
            fontFamily = BodyFont,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = Palette.TextMuted
        )
        Spacer(Modifier.height(12.dp))
        SecondaryAction("Copy diagnostic report", onCopyDiagnostics, icon = Icons.Rounded.ContentCopy)
        PowerSupplies(environment?.powerSupplyList.orEmpty())
    }
}

@Composable
private fun PowerSupplies(names: List<String>) {
    if (names.isEmpty()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .padding(top = 6.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClickLabel = if (expanded) "Collapse" else "Expand") { expanded = !expanded }
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Kernel power supplies (${names.size})",
            fontFamily = BodyFont,
            fontWeight = FontWeight.Medium,
            fontSize = 14.sp,
            color = Palette.Text,
            modifier = Modifier.weight(1f)
        )
        Icon(
            imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
            contentDescription = null,
            tint = Palette.TextMuted
        )
    }
    AnimatedVisibility(visible = expanded) {
        Text(
            text = names.joinToString("\n"),
            fontFamily = MonoFont,
            fontSize = 13.sp,
            lineHeight = 20.sp,
            color = Palette.Text,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(Palette.Well)
                .padding(14.dp)
        )
    }
}
