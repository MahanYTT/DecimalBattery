package com.mahanytt.decimalbattery.core

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.mahanytt.decimalbattery.BuildConfig
import java.io.File
import java.util.Locale

data class RootCommandResult(
    val success: Boolean,
    val output: String
)

enum class RootManager(val label: String) {
    KERNELSU("KernelSU"),
    MAGISK("Magisk"),
    APATCH("APatch"),
    GENERIC_SU("Root (su)"),
    NONE("No Root")
}

data class DeviceEnvironment(
    val manufacturer: String,
    val model: String,
    val device: String,
    val androidRelease: String,
    val sdkInt: Int,
    val oneUiVersion: String?,
    val rootManager: RootManager,
    val hasVectorCli: Boolean,
    val selinuxMode: String,
    val powerSupplyList: List<String>,
    val hasPixelStatusIcons: Boolean = false
)

/**
 * Multi-OEM Root / KernelSU / Magisk / APatch / Vector CLI helper used by the companion app to:
 * 1. Detect device ROM, root manager, SELinux state, and power_supply nodes
 * 2. Grant read-only SELinux access to fuel gauge sysfs nodes (live + persistent module)
 * 3. Configure Vector/LSPosed scope & restart SystemUI
 * 4. Generate copyable diagnostic reports for GitHub issues
 */
object RootHelper {
    private const val VECTOR_CLI = "/data/adb/lspd/cli"
    private const val PIXEL_ICONS_PACKAGE = "dev.flexy.pixelstatusicons"
    private const val ROOT_RETRY_MS = 30_000L

    fun runSu(command: String): RootCommandResult {
        return try {
            val proc = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            val code = proc.waitFor()
            RootCommandResult(code == 0, out.trim())
        } catch (t: Throwable) {
            RootCommandResult(false, t.message ?: "su execution failed")
        }
    }

    private fun getProp(key: String): String? = runCatching {
        ProcessBuilder("getprop", key).redirectErrorStream(true).start()
            .inputStream.bufferedReader().use { it.readText().trim() }.ifEmpty { null }
    }.getOrNull()

    fun formatOneUiVersion(oneUiIntStr: String?, semIntStr: String?): String? {
        val oneUi = oneUiIntStr?.toIntOrNull()
        val sem = semIntStr?.toIntOrNull()
        if (oneUi != null && oneUi >= 10000) {
            val major = oneUi / 10000
            val minor = (oneUi % 10000) / 100
            val patch = oneUi % 100
            val ver = if (patch > 0) "$major.$minor.$patch" else "$major.$minor"
            return if (sem != null && sem >= 2800) "One UI $ver (SEM $sem)" else "One UI $ver"
        }
        if (sem == null || sem < 2800) return null
        // Samsung SEM version fallback: 3701 -> One UI 9.0, 3601 -> One UI 8.0, 3501 -> One UI 7.0, 3401 -> One UI 6.0
        val major = (sem / 100) - 28
        val minor = (sem % 100) / 10
        return if (major >= 1) "One UI $major.$minor (SEM $sem)" else "SEM $sem"
    }

    private fun hasPixelStatusIcons(context: Context): Boolean {
        val installed = runCatching {
            context.packageManager.getPackageInfo(PIXEL_ICONS_PACKAGE, 0) != null
        }.getOrDefault(false)
        return installed || runCatching {
            Settings.Global.getInt(context.contentResolver, "unica_status_icons", 0) == 1
        }.getOrDefault(false)
    }

    /** Runs one root shell for everything that needs root, since each `su` call is slow. */
    fun inspectEnvironment(context: Context): DeviceEnvironment {
        val probe = runSu(
            """
            echo "su=$(su -v 2>/dev/null)"
            echo "adb=$(ls /data/adb 2>/dev/null | tr '\n' ' ')"
            [ -x $VECTOR_CLI ] && echo "vector=1"
            echo "selinux=$(getenforce 2>/dev/null)"
            echo "icons=$(pm path $PIXEL_ICONS_PACKAGE 2>/dev/null | head -n 1)"
            echo "supplies=$(ls /sys/class/power_supply 2>/dev/null | tr '\n' ' ')"
            """.trimIndent()
        )
        val root = if (probe.success) parseKeyValues(probe.output) else emptyMap()
        val supplies = runCatching {
            File("/sys/class/power_supply").list()?.toList()
        }.getOrNull().orEmpty().ifEmpty {
            root["supplies"].orEmpty().split(' ').filter(String::isNotBlank)
        }
        return DeviceEnvironment(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            device = Build.DEVICE,
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            oneUiVersion = formatOneUiVersion(getProp("ro.build.version.oneui"), getProp("ro.build.version.sem")),
            rootManager = if (probe.success) rootManagerFrom("${root["su"]} ${root["adb"]}") else RootManager.NONE,
            hasVectorCli = root["vector"] == "1",
            selinuxMode = root["selinux"]?.ifBlank { null } ?: "Unknown",
            powerSupplyList = supplies.sorted(),
            hasPixelStatusIcons = hasPixelStatusIcons(context) || !root["icons"].isNullOrBlank()
        )
    }

    private fun rootManagerFrom(evidence: String): RootManager {
        val text = evidence.lowercase(Locale.US)
        return when {
            "kernelsu" in text || "ksud" in text -> RootManager.KERNELSU
            "apatch" in text || "apd" in text -> RootManager.APATCH
            "magisk" in text -> RootManager.MAGISK
            else -> RootManager.GENERIC_SU
        }
    }

    private fun parseKeyValues(output: String): Map<String, String> = output.lineSequence()
        .filter { '=' in it }
        .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }

    @Volatile
    private var rootRetryAtMs = 0L

    /** One root shell per reading, and none for a while after root was refused. */
    fun readFuelGaugeViaRoot(): Map<String, String>? {
        val now = SystemClock.elapsedRealtime()
        if (now < rootRetryAtMs) return null
        val res = runSu(
            """
            cd /sys/class/power_supply/battery 2>/dev/null
            get() { v=; [ -r "${'$'}2" ] && read -r v < "${'$'}2"; echo "${'$'}1=${'$'}v"; }
            get raw batt_read_raw_soc
            get max batt_capacity_max
            get cap capacity
            get v voltage_now
            get c current_now
            get t temp
            get st status
            for d in battery bms maxfg max1720x_battery fg fuelgauge qcom-battery; do
              for n in capacity_raw soc_decimal; do
                [ -r "../${'$'}d/${'$'}n" ] || continue
                echo "gen_node=${'$'}d/${'$'}n"
                get gen_raw "../${'$'}d/${'$'}n"
                break 2
              done
            done
            true
            """.trimIndent()
        )
        if (!res.success || res.output.isBlank()) {
            rootRetryAtMs = now + ROOT_RETRY_MS
            return null
        }
        return parseKeyValues(res.output)
    }

    /**
     * Grants live + persistent (KernelSU / Magisk / APatch module) read-only access on
     * hardware fuel gauge sysfs nodes across Samsung, Pixel, Qualcomm, and AOSP devices.
     */
    fun grantSysfsFuelGaugeAccess(): RootCommandResult {
        val script = """
            set -e
            MOD=/data/adb/modules/decimal_battery_sysfs
            mkdir -p "${'$'}MOD"
            cat > "${'$'}MOD/module.prop" << 'EOF'
id=decimal_battery_sysfs
name=Decimal Battery Fuel Gauge Access
version=v${BuildConfig.VERSION_NAME}
versionCode=${BuildConfig.VERSION_CODE}
author=MahanYTT
description=Grants read-only SELinux and mode access to hardware fuel gauge sysfs nodes for Decimal Battery Xposed module.
EOF

            # Discover live SELinux types used by battery/fuelgauge sysfs nodes on this ROM
            TYPES="sysfs_battery sysfs_batteryinfo sysfs_battery_supply sysfs_bms"
            DISCOVERED=""
            for p in /sys/class/power_supply /sys/class/power_supply/battery /sys/class/power_supply/battery/batt_read_raw_soc /sys/class/power_supply/battery/batt_capacity_max /sys/class/power_supply/bms/capacity_raw /sys/class/power_supply/maxfg/capacity_raw /sys/class/power_supply/max1720x_battery/capacity_raw /sys/class/power_supply/qcom-battery/capacity_raw; do
              if [ -e "${'$'}p" ]; then
                t=${'$'}(ls -dZ "${'$'}p" 2>/dev/null | sed -n 's/.*u:object_r:\([^:]*\):.*/\1/p')
                if [ -n "${'$'}t" ] && [ "${'$'}t" != "sysfs" ]; then
                  DISCOVERED="${'$'}DISCOVERED ${'$'}t"
                fi
              fi
            done

            # Check which types are valid in current sepolicy if ksud sepolicy check exists
            KSUD=""
            if [ -x /data/adb/ksud ]; then
              KSUD=/data/adb/ksud
            elif command -v ksud >/dev/null 2>&1; then
              KSUD=${'$'}(command -v ksud)
            fi

            : > "${'$'}MOD/sepolicy.rule"
            APP_DOM=${'$'}(ps -AZ 2>/dev/null | sed -n 's/^[^:]*:[^:]*:\([^:[:space:]]*\):.*com\.mahanytt\.decimalbattery.*/\1/p' | head -n 1)
            ALL_DOMS=${'$'}(printf "%s\n" platform_app_37 platform_app_36 platform_app_35 platform_app_34 platform_app system_app priv_app untrusted_app untrusted_app_37 untrusted_app_36 untrusted_app_35 untrusted_app_34 untrusted_app_32 untrusted_app_30 ${'$'}APP_DOM | grep -v '^$' | sort -u)
            ALL_TYPES=${'$'}(printf "%s\n" ${'$'}TYPES ${'$'}DISCOVERED | grep -v '^$' | sort -u)
            for T in ${'$'}ALL_TYPES; do
              for DOM in ${'$'}ALL_DOMS; do
                RULE_FILE="allow ${'$'}DOM ${'$'}T file { read open getattr }"
                RULE_DIR="allow ${'$'}DOM ${'$'}T dir { search read open getattr }"
                if [ -n "${'$'}KSUD" ]; then
                  "${'$'}KSUD" sepolicy check "${'$'}RULE_FILE" >/dev/null 2>&1 && echo "${'$'}RULE_FILE" >> "${'$'}MOD/sepolicy.rule" || true
                  "${'$'}KSUD" sepolicy check "${'$'}RULE_DIR" >/dev/null 2>&1 && echo "${'$'}RULE_DIR" >> "${'$'}MOD/sepolicy.rule" || true
                else
                  echo "${'$'}RULE_FILE" >> "${'$'}MOD/sepolicy.rule"
                  echo "${'$'}RULE_DIR" >> "${'$'}MOD/sepolicy.rule"
                fi
              done
            done

            cat > "${'$'}MOD/service.sh" << 'EOF'
#!/system/bin/sh
sleep 5
for d in /sys/class/power_supply/battery /sys/class/power_supply/bms /sys/class/power_supply/maxfg /sys/class/power_supply/max1720x_battery /sys/class/power_supply/fg /sys/class/power_supply/fuelgauge /sys/class/power_supply/qcom-battery; do
  for f in batt_capacity_max batt_read_raw_soc capacity_raw soc_decimal; do
    [ -e "${'$'}d/${'$'}f" ] && chmod 0644 "${'$'}d/${'$'}f" 2>/dev/null || true
  done
done
EOF
            chmod 0755 "${'$'}MOD/service.sh"

            # Apply live right now (no reboot required)
            if [ -n "${'$'}KSUD" ]; then
              "${'$'}KSUD" sepolicy apply "${'$'}MOD/sepolicy.rule" 2>&1 || true
            elif command -v magiskpolicy >/dev/null 2>&1; then
              magiskpolicy --live --apply "${'$'}MOD/sepolicy.rule" 2>&1 || true
            fi

            # Also apply chmod immediately
            for d in /sys/class/power_supply/battery /sys/class/power_supply/bms /sys/class/power_supply/maxfg /sys/class/power_supply/max1720x_battery /sys/class/power_supply/fg /sys/class/power_supply/fuelgauge /sys/class/power_supply/qcom-battery; do
              for f in batt_capacity_max batt_read_raw_soc capacity_raw soc_decimal; do
                [ -e "${'$'}d/${'$'}f" ] && chmod 0644 "${'$'}d/${'$'}f" 2>/dev/null || true
              done
            done
            echo "OK: Fuel gauge read-only access enabled (live + persistent module)"
        """.trimIndent()
        val result = runSu(script)
        rootRetryAtMs = 0L
        FuelGaugeReader.forgetNodes()
        return result
    }

    fun configureVectorScope(): RootCommandResult {
        val script = """
            CLI=$VECTOR_CLI
            if [ ! -x "${'$'}CLI" ]; then
              echo "Vector CLI not found at /data/adb/lspd/cli"
              exit 1
            fi
            "${'$'}CLI" modules enable com.mahanytt.decimalbattery
            SCOPES="com.android.systemui/0 com.android.settings/0 com.mahanytt.decimalbattery/0"
            if pm path com.samsung.android.app.aodservice >/dev/null 2>&1; then
              SCOPES="${'$'}SCOPES com.samsung.android.app.aodservice/0"
            fi
            if pm path com.samsung.android.lool >/dev/null 2>&1; then
              SCOPES="${'$'}SCOPES com.samsung.android.lool/0"
            fi
            "${'$'}CLI" scope set com.mahanytt.decimalbattery ${'$'}SCOPES
            echo "OK: Vector module enabled & scoped (${'$'}SCOPES)"
        """.trimIndent()
        return runSu(script)
    }

    fun restartSystemUi(): RootCommandResult {
        return runSu("killall com.android.systemui")
    }

    fun buildDiagnosticReport(
        env: DeviceEnvironment?,
        telemetry: HardwareTelemetry?,
        moduleActive: Boolean
    ): String {
        val snap = telemetry?.snapshot
        return buildString {
            appendLine("### Decimal Battery Diagnostic Report")
            appendLine("- **App Version**: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("- **Device**: ${env?.manufacturer ?: Build.MANUFACTURER} ${env?.model ?: Build.MODEL} (`${env?.device ?: Build.DEVICE}`)")
            appendLine("- **Android**: ${env?.androidRelease ?: Build.VERSION.RELEASE} (SDK ${env?.sdkInt ?: Build.VERSION.SDK_INT})")
            env?.oneUiVersion?.let { appendLine("- **One UI**: $it") }
            if (env?.hasPixelStatusIcons == true) {
                appendLine("- **Pixel Status Icons (`dev.flexy.pixelstatusicons`)**: Detected")
            }
            appendLine("- **Root Manager**: ${env?.rootManager?.label ?: "Unknown"} | **SELinux**: ${env?.selinuxMode ?: "Unknown"}")
            appendLine("- **Xposed Hook Active**: $moduleActive | **Vector CLI**: ${env?.hasVectorCli ?: false}")
            appendLine("- **Direct Sysfs Readable**: ${telemetry?.directSysfsReadable ?: false}")
            appendLine("- **Active Backend**: ${snap?.backend?.name ?: "Unknown"} (`${snap?.source ?: "none"}`)")
            appendLine("- **Reading**: ${snap?.let { String.format(Locale.US, "%.2f%%", it.percent) } ?: "--"} (OS `${snap?.intCapacity ?: "--"}%`, raw `${snap?.rawSoc ?: "--"}`, capMax `${snap?.capacityMax ?: "--"}`)")
            appendLine("- **Power Supply Nodes**: ${env?.powerSupplyList?.joinToString(", ") ?: "none"}")
        }
    }
}
