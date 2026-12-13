package com.mahanytt.decimalbattery.ui

import android.app.BroadcastOptions
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mahanytt.decimalbattery.BuildConfig
import com.mahanytt.decimalbattery.core.BatteryConfig
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.DeviceEnvironment
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.HardwareTelemetry
import com.mahanytt.decimalbattery.core.ModuleStatus
import com.mahanytt.decimalbattery.core.RootHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            MaterialTheme(colorScheme = DecimalBatteryDarkScheme) {
                DecimalBatteryApp()
            }
        }
    }
}

private val HOOKED_TARGET_PACKAGES = arrayOf(
    "com.android.systemui",
    "com.android.settings",
    "com.samsung.android.app.aodservice",
    "com.samsung.android.lool"
)

private fun broadcastConfig(context: Context, s: DecimalBatterySettings) {
    val shareOpts = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
    } else {
        null
    }
    for (targetPkg in HOOKED_TARGET_PACKAGES) {
        val intent = Intent(BatteryConfig.ACTION_SETTINGS_CHANGED).apply {
            setPackage(targetPkg)
            putExtra(BatteryConfig.KEY_ENABLED, s.enabled)
            putExtra(BatteryConfig.KEY_DECIMAL_PLACES, s.decimalPlaces)
            putExtra(BatteryConfig.KEY_STATUS_BAR, s.statusBarEnabled)
            putExtra(BatteryConfig.KEY_LOCK_SCREEN, s.lockScreenEnabled)
            putExtra(BatteryConfig.KEY_AOD, s.aodEnabled)
            putExtra(BatteryConfig.KEY_SETTINGS_UI, s.settingsEnabled)
            putExtra(BatteryConfig.KEY_PILL_WIDTH_BOOST, s.pillWidthBoostPct)
            putExtra(BatteryConfig.KEY_PILL_TEXT_SCALE, s.pillTextScalePct)
            putExtra(BatteryConfig.KEY_UPDATE_INTERVAL, s.updateIntervalMs)
            putExtra(BatteryConfig.KEY_CAPACITY_MAX, s.fallbackCapacityMax)
            putExtra(BatteryConfig.KEY_KEEP_HUNDRED_CLEAN, s.keepHundredClean)
            putExtra(BatteryConfig.KEY_USE_COMMA_DECIMAL, s.useCommaDecimal)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            context.sendBroadcast(intent, null, shareOpts)
        } else {
            context.sendBroadcast(intent)
        }
    }
}

@Composable
private fun DecimalBatteryApp() {
    val context = LocalContext.current
    val prefs = remember { BatteryConfig.getAppPrefs(context) }
    var settings by remember { mutableStateOf(BatteryConfig.loadFromPrefs(prefs)) }
    var telemetry by remember { mutableStateOf<HardwareTelemetry?>(null) }
    var environment by remember { mutableStateOf<DeviceEnvironment?>(null) }
    var selectedTab by remember { mutableStateOf(AppTab.LIVE) }
    var actionBanner by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val samples = remember { mutableStateListOf<Float>() }
    val sampleTimesMs = remember { mutableStateListOf<Long>() }
    val moduleActive = remember { ModuleStatus.isModuleActive() }
    val scope = rememberCoroutineScope()

    fun updateSettings(transform: (DecimalBatterySettings) -> DecimalBatterySettings) {
        val next = transform(settings)
        settings = next
        BatteryConfig.saveToPrefs(prefs, next)
        broadcastConfig(context, next)
    }

    LaunchedEffect(Unit) {
        environment = withContext(Dispatchers.IO) { RootHelper.inspectEnvironment(context) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val t = withContext(Dispatchers.IO) { FuelGaugeReader.readTelemetry(context) }
            telemetry = t
            val pct = t.snapshot.percent.toFloat()
            val nowMs = System.currentTimeMillis()
            samples.add(pct)
            sampleTimesMs.add(nowMs)
            if (samples.size > 60) {
                samples.removeAt(0)
                sampleTimesMs.removeAt(0)
            }
            val capMax = t.snapshot.capacityMax
            if (capMax != null && capMax in 800..1050 && capMax != settings.fallbackCapacityMax) {
                updateSettings { it.copy(fallbackCapacityMax = capMax) }
            }
            delay(500L)
        }
    }

    val ratePerMin = remember(samples.size) {
        if (samples.size >= 4) {
            val dtMs = (sampleTimesMs.last() - sampleTimesMs.first()).coerceAtLeast(1000L)
            val dp = samples.last() - samples.first()
            dp / (dtMs / 60_000.0)
        } else {
            null
        }
    }

    Scaffold(
        containerColor = InstrumentPalette.BgCarbon,
        bottomBar = {
            Box(modifier = Modifier.navigationBarsPadding()) {
                BottomInstrumentNav(
                    selectedTab = selectedTab,
                    onSelectTab = { selectedTab = it }
                )
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(InstrumentPalette.BgCarbon)
                .statusBarsPadding()
                .padding(bottom = innerPadding.calculateBottomPadding())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Precision Wordmark Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "DECIMAL BATTERY",
                        fontFamily = DisplayFont,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp,
                        letterSpacing = 0.8.sp,
                        color = InstrumentPalette.BoneWhite
                    )
                    Surface(
                        color = InstrumentPalette.SurfaceElevated,
                        shape = RoundedCornerShape(6.dp),
                        border = BorderStroke(1.dp, InstrumentPalette.HairlineBorder)
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            fontFamily = MonoFont,
                            fontSize = 10.sp,
                            color = InstrumentPalette.TitaniumGray,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                StatusLedChip(
                    label = if (moduleActive) "Hooked" else "Inactive",
                    active = moduleActive
                )
            }

            if (actionBanner != null) {
                Surface(
                    color = InstrumentPalette.SurfaceElevated,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, InstrumentPalette.SignalVolt.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = actionBanner ?: "",
                        fontFamily = BodyFont,
                        fontSize = 13.sp,
                        color = InstrumentPalette.SignalVolt,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            when (selectedTab) {
                AppTab.LIVE -> LiveTab(
                    telemetry = telemetry,
                    environment = environment,
                    settings = settings,
                    samples = samples,
                    ratePerMin = ratePerMin,
                    moduleActive = moduleActive,
                    busy = busy,
                    onUpdateSettings = ::updateSettings,
                    onConfigureVector = {
                        if (busy) return@LiveTab
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { RootHelper.configureVectorScope() }
                            actionBanner = if (res.success) {
                                "Vector enabled & scoped. Restart SystemUI in SYSTEM tab to activate."
                            } else {
                                "Vector CLI failed: ${res.output}"
                            }
                            busy = false
                        }
                    },
                    onUnlockSysfs = {
                        if (busy) return@LiveTab
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { RootHelper.grantSysfsFuelGaugeAccess() }
                            actionBanner = if (res.success) {
                                "Hardware fuel gauge access unlocked (live + persistent module)."
                            } else {
                                "Root unlock failed: ${res.output}"
                            }
                            busy = false
                        }
                    }
                )

                AppTab.STYLE -> StyleTab(
                    settings = settings,
                    onUpdateSettings = ::updateSettings
                )

                AppTab.SYSTEM -> SystemTab(
                    telemetry = telemetry,
                    environment = environment,
                    moduleActive = moduleActive,
                    busy = busy,
                    onUnlockSysfs = {
                        if (busy) return@SystemTab
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { RootHelper.grantSysfsFuelGaugeAccess() }
                            actionBanner = if (res.success) {
                                "Fuel gauge SELinux policy & permissions applied."
                            } else {
                                "Root command failed: ${res.output}"
                            }
                            environment = withContext(Dispatchers.IO) { RootHelper.inspectEnvironment() }
                            busy = false
                        }
                    },
                    onConfigureVector = {
                        if (busy) return@SystemTab
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { RootHelper.configureVectorScope() }
                            actionBanner = if (res.success) {
                                "Vector module enabled & scoped."
                            } else {
                                "Vector CLI failed: ${res.output}"
                            }
                            busy = false
                        }
                    },
                    onRestartSystemUi = {
                        if (busy) return@SystemTab
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { RootHelper.restartSystemUi() }
                            actionBanner = if (res.success) {
                                "SystemUI restarted."
                            } else {
                                "Failed to restart SystemUI: ${res.output}"
                            }
                            busy = false
                        }
                    },
                    onResetAllSettings = {
                        updateSettings {
                            DecimalBatterySettings(fallbackCapacityMax = it.fallbackCapacityMax)
                        }
                        actionBanner = "All settings restored to precision defaults."
                    },
                    onCopyDiagnostics = {
                        val report = RootHelper.buildDiagnosticReport(environment, telemetry, moduleActive)
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Decimal Battery Diagnostics", report))
                        actionBanner = "Diagnostic report copied to clipboard."
                    }
                )
            }

            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun LiveTab(
    telemetry: HardwareTelemetry?,
    environment: DeviceEnvironment?,
    settings: DecimalBatterySettings,
    samples: List<Float>,
    ratePerMin: Double?,
    moduleActive: Boolean,
    busy: Boolean,
    onUpdateSettings: ((DecimalBatterySettings) -> DecimalBatterySettings) -> Unit,
    onConfigureVector: () -> Unit,
    onUnlockSysfs: () -> Unit
) {
    val snap = telemetry?.snapshot
    val pct = snap?.percent ?: 0.0
    val formatted = FuelGaugeReader.formatNumber(
        percent = pct,
        decimalPlaces = settings.decimalPlaces,
        keepHundredClean = settings.keepHundredClean,
        useCommaDecimal = settings.useCommaDecimal
    )
    val sepChar = if (settings.useCommaDecimal) ',' else '.'
    val sepIdx = formatted.indexOf(sepChar)
    val wholePart = if (sepIdx >= 0) formatted.substring(0, sepIdx) else formatted
    val fracPart = if (sepIdx >= 0) formatted.substring(sepIdx) + "%" else "%"

    val isCharging = telemetry?.status.equals("Charging", ignoreCase = true)
    val accent = if (isCharging) InstrumentPalette.SignalVolt else InstrumentPalette.SignalOrange
    val directOk = telemetry?.directSysfsReadable == true

    // Guided Setup Banner (auto-hides once hooked + direct sysfs unlocked)
    if (!moduleActive || !directOk) {
        SetupStepperCard(
            moduleActive = moduleActive,
            directSysfsOk = directOk,
            hasVectorCli = environment?.hasVectorCli == true,
            busy = busy,
            onConfigureVector = onConfigureVector,
            onUnlockSysfs = onUnlockSysfs
        )
    }

    // Hero Telemetry Instrument Stage
    InstrumentCard(
        eyebrow = snap?.backend?.badgeLabel ?: "PROBING SENSOR",
        trailing = {
            StatusLedChip(
                label = telemetry?.status ?: "Unknown",
                active = isCharging,
                accentOverride = accent
            )
        }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = wholePart,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.Bold,
                    fontSize = 68.sp,
                    letterSpacing = (-2.5).sp,
                    color = InstrumentPalette.BoneWhite
                )
                Text(
                    text = fracPart,
                    fontFamily = DisplayFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 36.sp,
                    letterSpacing = (-1).sp,
                    color = accent,
                    modifier = Modifier.padding(bottom = 10.dp)
                )
            }
            Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(bottom = 12.dp)) {
                Text(
                    text = "OS REPORTED",
                    fontFamily = MonoFont,
                    fontSize = 10.sp,
                    color = InstrumentPalette.MutedSteel
                )
                Text(
                    text = "${snap?.intCapacity ?: "--"}%",
                    fontFamily = MonoFont,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    color = InstrumentPalette.TitaniumGray
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        LiveSparklineCanvas(
            samples = samples,
            isCharging = isCharging,
            ratePerMin = ratePerMin
        )

        Spacer(Modifier.height(14.dp))
        HorizontalDivider(color = InstrumentPalette.HairlineBorder)
        Spacer(Modifier.height(12.dp))

        // 4-cell hairline-divided hardware strip
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            TelemetryCell(
                label = "RAW SOC",
                value = snap?.rawSoc?.let {
                    if (snap.capacityMax != null) String.format(Locale.US, "%.2f%%", it / 100.0)
                    else it.toString()
                } ?: "--",
                modifier = Modifier.weight(1f)
            )
            TelemetryCell(
                label = "VOLTAGE",
                value = telemetry?.voltageMv?.let { String.format(Locale.US, "%.3fV", it / 1000.0) } ?: "--",
                modifier = Modifier.weight(1f)
            )
            TelemetryCell(
                label = "POWER",
                value = telemetry?.powerWatts?.let { String.format(Locale.US, "%.1fW", abs(it)) } ?: "--",
                accent = accent,
                modifier = Modifier.weight(1f)
            )
            TelemetryCell(
                label = "TEMP",
                value = telemetry?.tempCelsius?.let { String.format(Locale.US, "%.1f\u00B0C", it) } ?: "--",
                modifier = Modifier.weight(1f)
            )
        }
    }

    // Quick Controls
    InstrumentCard(eyebrow = "QUICK CONTROLS") {
        SurfaceToggleRow(
            title = "Enable Decimal Battery",
            subtitle = "Broadcasts live changes directly to SystemUI & AOD",
            checked = settings.enabled,
            onCheckedChange = { v -> onUpdateSettings { it.copy(enabled = v) } }
        )

        HorizontalDivider(color = InstrumentPalette.HairlineBorder, modifier = Modifier.padding(vertical = 8.dp))

        Text(
            text = "PRECISION",
            fontFamily = MonoFont,
            fontSize = 11.sp,
            letterSpacing = 0.9.sp,
            color = InstrumentPalette.TitaniumGray
        )
        Spacer(Modifier.height(8.dp))
        SegmentedTrack(
            options = listOf(
                1 to "1 DECIMAL (${FuelGaugeReader.formatPercent(pct, 1, settings.keepHundredClean, settings.useCommaDecimal)})",
                2 to "2 DECIMALS (${FuelGaugeReader.formatPercent(pct, 2, settings.keepHundredClean, settings.useCommaDecimal)})"
            ),
            selected = settings.decimalPlaces,
            onSelect = { places -> onUpdateSettings { it.copy(decimalPlaces = places) } }
        )

        Spacer(Modifier.height(14.dp))
        Text(
            text = "REFRESH RATE (SCREEN ON)",
            fontFamily = MonoFont,
            fontSize = 11.sp,
            letterSpacing = 0.9.sp,
            color = InstrumentPalette.TitaniumGray
        )
        Spacer(Modifier.height(8.dp))
        SegmentedTrack(
            options = listOf(250L to "250MS", 500L to "500MS", 1000L to "1S", 2000L to "2S"),
            selected = settings.updateIntervalMs,
            onSelect = { ms -> onUpdateSettings { it.copy(updateIntervalMs = ms) } }
        )
    }
}

@Composable
private fun StyleTab(
    settings: DecimalBatterySettings,
    onUpdateSettings: ((DecimalBatterySettings) -> DecimalBatterySettings) -> Unit
) {
    InstrumentCard(eyebrow = "NUMBER FORMATTING") {
        Text(
            text = "DECIMAL PLACES",
            fontFamily = MonoFont,
            fontSize = 11.sp,
            color = InstrumentPalette.TitaniumGray
        )
        Spacer(Modifier.height(8.dp))
        SegmentedTrack(
            options = listOf(1 to "0.1% (TENTHS)", 2 to "0.01% (HUNDREDTHS)"),
            selected = settings.decimalPlaces,
            onSelect = { d -> onUpdateSettings { it.copy(decimalPlaces = d) } }
        )

        Spacer(Modifier.height(14.dp))
        Text(
            text = "DECIMAL SEPARATOR",
            fontFamily = MonoFont,
            fontSize = 11.sp,
            color = InstrumentPalette.TitaniumGray
        )
        Spacer(Modifier.height(8.dp))
        SegmentedTrack(
            options = listOf(false to "DOT (41.2)", true to "COMMA (41,2)"),
            selected = settings.useCommaDecimal,
            onSelect = { comma -> onUpdateSettings { it.copy(useCommaDecimal = comma) } }
        )

        HorizontalDivider(color = InstrumentPalette.HairlineBorder, modifier = Modifier.padding(vertical = 10.dp))
        SurfaceToggleRow(
            title = "Show 100 Cleanly at Full Charge",
            subtitle = "Render \"100\" instead of \"100.0\" when at 100%",
            checked = settings.keepHundredClean,
            onCheckedChange = { v -> onUpdateSettings { it.copy(keepHundredClean = v) } }
        )
    }

    InstrumentCard(
        eyebrow = "PILL GEOMETRY",
        trailing = {
            Text(
                text = "RESET",
                fontFamily = MonoFont,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                color = InstrumentPalette.SignalVolt,
                modifier = Modifier.clickable {
                    onUpdateSettings { it.copy(pillWidthBoostPct = 0, pillTextScalePct = 95) }
                }
            )
        }
    ) {
        PrecisionSlider(
            title = "Pill Padding Adjustment",
            valueLabel = if (settings.pillWidthBoostPct >= 0) "+${settings.pillWidthBoostPct}%" else "${settings.pillWidthBoostPct}%",
            value = settings.pillWidthBoostPct.toFloat(),
            range = -15f..45f,
            onValueChange = { v -> onUpdateSettings { it.copy(pillWidthBoostPct = v.roundToInt()) } },
            onReset = { onUpdateSettings { it.copy(pillWidthBoostPct = 0) } }
        )
        Spacer(Modifier.height(6.dp))
        PrecisionSlider(
            title = "Pill Font Scale",
            valueLabel = "${settings.pillTextScalePct}%",
            value = settings.pillTextScalePct.toFloat(),
            range = 75f..105f,
            onValueChange = { v -> onUpdateSettings { it.copy(pillTextScalePct = v.roundToInt()) } },
            onReset = { onUpdateSettings { it.copy(pillTextScalePct = 95) } }
        )
    }

    InstrumentCard(eyebrow = "UI SURFACES") {
        SurfaceToggleRow(
            title = "Status Bar & Quick Settings",
            subtitle = "One UI 7\u20139 pill, Pixel Status Icons & AOSP BatteryMeterView",
            checked = settings.statusBarEnabled,
            onCheckedChange = { v -> onUpdateSettings { it.copy(statusBarEnabled = v) } }
        )
        HorizontalDivider(color = InstrumentPalette.HairlineBorder, modifier = Modifier.padding(vertical = 4.dp))
        SurfaceToggleRow(
            title = "Lock Screen & Charging Pill",
            subtitle = "Charging text, Now Bar pill, status chip & notification",
            checked = settings.lockScreenEnabled,
            onCheckedChange = { v -> onUpdateSettings { it.copy(lockScreenEnabled = v) } }
        )
        HorizontalDivider(color = InstrumentPalette.HairlineBorder, modifier = Modifier.padding(vertical = 4.dp))
        SurfaceToggleRow(
            title = "Always On Display (AOD)",
            subtitle = "AOD battery icon & bottom charging info",
            checked = settings.aodEnabled,
            onCheckedChange = { v -> onUpdateSettings { it.copy(aodEnabled = v) } }
        )
        HorizontalDivider(color = InstrumentPalette.HairlineBorder, modifier = Modifier.padding(vertical = 4.dp))
        SurfaceToggleRow(
            title = "Settings & Device Care",
            subtitle = "Battery usage header, About Phone & AOSP BatteryInfo",
            checked = settings.settingsEnabled,
            onCheckedChange = { v -> onUpdateSettings { it.copy(settingsEnabled = v) } }
        )
    }
}

@Composable
private fun SystemTab(
    telemetry: HardwareTelemetry?,
    environment: DeviceEnvironment?,
    moduleActive: Boolean,
    busy: Boolean,
    onUnlockSysfs: () -> Unit,
    onConfigureVector: () -> Unit,
    onRestartSystemUi: () -> Unit,
    onResetAllSettings: () -> Unit,
    onCopyDiagnostics: () -> Unit
) {
    var showNodes by remember { mutableStateOf(false) }
    val directOk = telemetry?.directSysfsReadable == true

    InstrumentCard(eyebrow = "ENVIRONMENT & COMPATIBILITY") {
        InfoKeyValueRow(
            key = "Device",
            value = environment?.let { "${it.manufacturer} ${it.model}" } ?: "Detecting..."
        )
        InfoKeyValueRow(
            key = "Android / ROM",
            value = environment?.let { it.oneUiVersion ?: "Android ${it.androidRelease} (SDK ${it.sdkInt})" } ?: "--"
        )
        InfoKeyValueRow(
            key = "Root Manager",
            value = environment?.rootManager?.label ?: "Checking...",
            valueColor = if (environment?.rootManager?.name != "NONE") InstrumentPalette.SignalVolt else InstrumentPalette.SignalOrange
        )
        InfoKeyValueRow(
            key = "Xposed Hook",
            value = if (moduleActive) "Active" else "Inactive",
            valueColor = if (moduleActive) InstrumentPalette.SignalVolt else InstrumentPalette.SignalOrange
        )
        if (environment?.hasPixelStatusIcons == true) {
            InfoKeyValueRow(
                key = "Status Icon Mod",
                value = "Pixel Status Icons (Hooked)",
                valueColor = InstrumentPalette.SignalVolt
            )
        }
        InfoKeyValueRow(
            key = "Fuel Gauge Backend",
            value = telemetry?.snapshot?.source ?: "--"
        )
        InfoKeyValueRow(
            key = "Direct Sysfs Access",
            value = if (directOk) "Unlocked (0.01%)" else "Restricted (Fallback)",
            valueColor = if (directOk) InstrumentPalette.SignalVolt else InstrumentPalette.SignalOrange
        )
        InfoKeyValueRow(
            key = "SELinux Mode",
            value = environment?.selinuxMode ?: "--"
        )
    }

    InstrumentCard(eyebrow = "ROOT & SYSTEM ACTIONS") {
        Button(
            onClick = onUnlockSysfs,
            enabled = !busy,
            colors = ButtonDefaults.buttonColors(
                containerColor = InstrumentPalette.SignalVolt,
                contentColor = InstrumentPalette.OnSignalVolt
            ),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(48.dp)
        ) {
            Icon(Icons.Rounded.Security, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (directOk) "Re-apply Sysfs SELinux Policy" else "Unlock Hardware Fuel Gauge",
                fontFamily = BodyFont,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp
            )
        }

        if (environment?.hasVectorCli == true) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = onConfigureVector,
                enabled = !busy,
                border = BorderStroke(1.dp, InstrumentPalette.HairlineBright),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(46.dp)
            ) {
                Text(
                    "Auto-Configure Vector Scope",
                    fontFamily = BodyFont,
                    fontWeight = FontWeight.SemiBold,
                    color = InstrumentPalette.BoneWhite
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onRestartSystemUi,
            enabled = !busy,
            border = BorderStroke(1.dp, InstrumentPalette.HairlineBright),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(46.dp)
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = null, tint = InstrumentPalette.BoneWhite, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "Restart SystemUI",
                fontFamily = BodyFont,
                fontWeight = FontWeight.SemiBold,
                color = InstrumentPalette.BoneWhite
            )
        }

        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onResetAllSettings,
            enabled = !busy,
            border = BorderStroke(1.dp, InstrumentPalette.HairlineBorder),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(44.dp)
        ) {
            Text(
                "Reset All Settings to Defaults",
                fontFamily = BodyFont,
                fontWeight = FontWeight.Medium,
                color = InstrumentPalette.TitaniumGray
            )
        }
    }

    InstrumentCard(
        eyebrow = "POWER SUPPLY INSPECTOR",
        trailing = {
            Icon(
                imageVector = if (showNodes) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = InstrumentPalette.TitaniumGray,
                modifier = Modifier
                    .size(22.dp)
                    .clickable { showNodes = !showNodes }
            )
        }
    ) {
        Text(
            text = "${environment?.powerSupplyList?.size ?: 0} kernel power_supply entries detected. Useful when reporting compatibility for other phones on GitHub.",
            fontFamily = BodyFont,
            fontSize = 12.sp,
            color = InstrumentPalette.TitaniumGray
        )

        AnimatedVisibility(visible = showNodes) {
            Column(modifier = Modifier.padding(top = 10.dp)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = InstrumentPalette.WellRecessed,
                    border = BorderStroke(1.dp, InstrumentPalette.HairlineBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = environment?.powerSupplyList?.joinToString("\n") { "\u2022 /sys/class/power_supply/$it" }
                            ?: "No entries readable",
                        fontFamily = MonoFont,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                        color = InstrumentPalette.BoneWhite,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onCopyDiagnostics,
            border = BorderStroke(1.dp, InstrumentPalette.SignalVolt.copy(alpha = 0.45f)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().height(46.dp)
        ) {
            Icon(Icons.Rounded.ContentCopy, contentDescription = null, tint = InstrumentPalette.SignalVolt, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                "Copy Diagnostic Report (Markdown)",
                fontFamily = BodyFont,
                fontWeight = FontWeight.SemiBold,
                color = InstrumentPalette.SignalVolt
            )
        }
    }
}
