package com.mahanytt.decimalbattery.ui

import android.app.BroadcastOptions
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mahanytt.decimalbattery.BuildConfig
import com.mahanytt.decimalbattery.core.BatteryConfig
import com.mahanytt.decimalbattery.core.DecimalBatterySettings
import com.mahanytt.decimalbattery.core.DeviceEnvironment
import com.mahanytt.decimalbattery.core.FuelGaugeReader
import com.mahanytt.decimalbattery.core.HardwareTelemetry
import com.mahanytt.decimalbattery.core.ModuleStatus
import com.mahanytt.decimalbattery.core.RootCommandResult
import com.mahanytt.decimalbattery.core.RootHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

data class TraceSample(val timeMs: Long, val percent: Float)

private const val TRACE_LENGTH = 180
private const val TRACE_MAX_GAP_MS = 10_000L

private val HOOKED_TARGET_PACKAGES = arrayOf(
    "com.android.systemui",
    "com.android.settings",
    "com.samsung.android.app.aodservice",
    "com.samsung.android.lool"
)

private fun broadcastConfig(context: Context, s: DecimalBatterySettings) {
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
            // Lets the hooked process verify that the settings really come from this app.
            val identity = BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()
            context.sendBroadcast(intent, null, identity)
        } else {
            context.sendBroadcast(intent)
        }
    }
}

@Composable
private fun DecimalBatteryApp() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val prefs = remember { BatteryConfig.getAppPrefs(context) }
    var settings by remember { mutableStateOf(BatteryConfig.loadFromPrefs(prefs)) }
    var telemetry by remember { mutableStateOf<HardwareTelemetry?>(null) }
    var environment by remember { mutableStateOf<DeviceEnvironment?>(null) }
    var selectedTab by rememberSaveable { mutableStateOf(AppTab.LIVE) }
    var busy by remember { mutableStateOf(false) }
    val trace = remember { mutableStateListOf<TraceSample>() }
    val moduleActive = remember { ModuleStatus.isModuleActive() }
    val snackbar = remember { SnackbarHostState() }
    val scrollStates = AppTab.entries.associateWith { rememberScrollState() }

    fun updateSettings(transform: (DecimalBatterySettings) -> DecimalBatterySettings) {
        val next = transform(settings)
        if (next == settings) return
        settings = next
        BatteryConfig.saveToPrefs(prefs, next)
        broadcastConfig(context, next)
    }

    fun announce(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    fun runRootAction(success: String, failure: String, action: () -> RootCommandResult) {
        if (busy) return
        busy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) { action() }
            if (result.success) {
                environment = withContext(Dispatchers.IO) { RootHelper.inspectEnvironment(context) }
            }
            busy = false
            announce(if (result.success) success else "$failure ${result.output}".trim())
        }
    }

    LaunchedEffect(Unit) {
        environment = withContext(Dispatchers.IO) { RootHelper.inspectEnvironment(context) }
    }

    // Only while visible: without direct access every reading costs a root shell.
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                val reading = withContext(Dispatchers.IO) { FuelGaugeReader.readTelemetry(context) }
                telemetry = reading

                val now = SystemClock.elapsedRealtime()
                if (trace.isNotEmpty() && now - trace.last().timeMs > TRACE_MAX_GAP_MS) trace.clear()
                if (trace.size >= TRACE_LENGTH) trace.removeAt(0)
                trace.add(TraceSample(now, reading.snapshot.percent.toFloat()))

                val capacityMax = reading.snapshot.capacityMax
                if (capacityMax != null && capacityMax in 800..1050) {
                    updateSettings { it.copy(fallbackCapacityMax = capacityMax) }
                }
                delay(if (reading.directSysfsReadable) 1_000L else 3_000L)
            }
        }
    }

    val unlockSysfs = {
        runRootAction("Fuel gauge unlocked", "Couldn't unlock the fuel gauge.", RootHelper::grantSysfsFuelGaugeAccess)
    }
    val configureVector = {
        runRootAction(
            "Module enabled. Restart SystemUI from the System tab.",
            "Couldn't set up Vector.",
            RootHelper::configureVectorScope
        )
    }

    Scaffold(
        containerColor = Palette.Background,
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                BottomTabs(selectedTab, onSelect = { selectedTab = it }, modifier = Modifier.widthIn(max = 640.dp))
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(scrollStates.getValue(selectedTab)),
            contentAlignment = Alignment.TopCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Header(moduleActive)
                when (selectedTab) {
                    AppTab.LIVE -> LiveTab(
                        telemetry = telemetry,
                        settings = settings,
                        trace = trace,
                        moduleActive = moduleActive,
                        hasVectorCli = environment?.hasVectorCli == true,
                        busy = busy,
                        onUpdateSettings = ::updateSettings,
                        onConfigureVector = configureVector,
                        onUnlockSysfs = unlockSysfs
                    )
                    AppTab.STYLE -> StyleTab(settings, ::updateSettings)
                    AppTab.SYSTEM -> SystemTab(
                        telemetry = telemetry,
                        environment = environment,
                        moduleActive = moduleActive,
                        busy = busy,
                        onUnlockSysfs = unlockSysfs,
                        onConfigureVector = configureVector,
                        onRestartSystemUi = {
                            runRootAction("SystemUI restarted", "Couldn't restart SystemUI.", RootHelper::restartSystemUi)
                        },
                        onResetSettings = {
                            val previous = settings
                            updateSettings { DecimalBatterySettings(fallbackCapacityMax = it.fallbackCapacityMax) }
                            scope.launch {
                                snackbar.currentSnackbarData?.dismiss()
                                val result = snackbar.showSnackbar("Settings reset", "Undo", duration = SnackbarDuration.Long)
                                if (result == SnackbarResult.ActionPerformed) updateSettings { previous }
                            }
                        },
                        onCopyDiagnostics = {
                            val report = RootHelper.buildDiagnosticReport(environment, telemetry, moduleActive)
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Decimal Battery diagnostics", report))
                            announce("Report copied")
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun Header(moduleActive: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = "Decimal Battery",
                fontFamily = DisplayFont,
                fontWeight = FontWeight.Bold,
                fontSize = 24.sp,
                letterSpacing = (-0.4).sp,
                color = Palette.Text
            )
            Text(
                text = "Version ${BuildConfig.VERSION_NAME}",
                fontFamily = BodyFont,
                fontSize = 13.sp,
                color = Palette.TextMuted
            )
        }
        StatusChip(
            label = if (moduleActive) "Active" else "Not active",
            color = if (moduleActive) Palette.Volt else Palette.Amber
        )
    }
}
