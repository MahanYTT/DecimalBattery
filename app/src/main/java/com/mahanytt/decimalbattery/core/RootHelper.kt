package com.mahanytt.decimalbattery.core

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.mahanytt.decimalbattery.BuildConfig
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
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

    fun runSu(command: String): RootCommandResult {
        return try {
            val proc = ProcessBuilder("su", "-c", command)
                .redirectErrorStream(true)
                .start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
            val code = proc.waitFor()
            RootCommandResult(code == 0, out.trim())
        } catch (t: Throwable) {
            RootCommandResult(false, t.message ?: "su execution failed")
        }
    }

    fun hasRoot(): Boolean {
        val res = runSu("id -u")
        return res.success && res.output.trim() == "0"
    }

    fun detectRootManager(): RootManager {
        val res = runSu("su -v 2>/dev/null; ls /data/adb/ 2>/dev/null")
        if (!res.success) return RootManager.NONE
        val out = res.output.lowercase(Locale.US)
        return when {
            out.contains("kernelsu") || out.contains("ksud") -> RootManager.KERNELSU
            out.contains("apatch") || out.contains("apd") -> RootManager.APATCH
            out.contains("magisk") -> RootManager.MAGISK
            else -> RootManager.GENERIC_SU
        }
    }

    fun hasVectorCli(): Boolean {
        return File("/data/adb/lspd/cli").exists() ||
            runSu("test -x /data/adb/lspd/cli").success
    }

    fun getProp(key: String): String? {
        return try {
            val proc = ProcessBuilder("getprop", key).redirectErrorStream(true).start()
            val out = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText().trim() }
            proc.waitFor()
            out.ifEmpty { null }
        } catch (_: Throwable) {
            null
        }
    }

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

    fun detectPixelStatusIcons(context: Context? = null): Boolean {
        if (context != null) {
            val pkgFound = runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo("dev.flexy.pixelstatusicons", 0) != null
            }.getOrDefault(false)
            if (pkgFound) return true

            val unicaEnabled = runCatching {
                Settings.Global.getInt(context.contentResolver, "unica_status_icons", 0) == 1
            }.getOrDefault(false)
            if (unicaEnabled) return true
        }
        val pmPath = runSu("pm path dev.flexy.pixelstatusicons 2>/dev/null")
        return pmPath.success && pmPath.output.isNotBlank()
    }

    fun scanPowerSupplyNodes(): List<String> {
        val direct = runCatching {
            File("/sys/class/power_supply").listFiles()?.map { it.name }?.sorted()
        }.getOrNull()
        if (!direct.isNullOrEmpty()) return direct

        val suRes = runSu("ls /sys/class/power_supply 2>/dev/null")
        if (suRes.success && suRes.output.isNotBlank()) {
            return suRes.output.lines().map { it.trim() }.filter { it.isNotEmpty() }.sorted()
        }
        return emptyList()
    }

    fun inspectEnvironment(context: Context? = null): DeviceEnvironment {
        val rootMgr = detectRootManager()
        val hasVector = hasVectorCli()
        val oneUiProp = getProp("ro.build.version.oneui")
        val sem = getProp("ro.build.version.sem")
        val seRes = runSu("getenforce 2>/dev/null")
        val selinux = if (seRes.success && seRes.output.isNotBlank()) seRes.output else "Unknown"
        val supplies = scanPowerSupplyNodes()
        val hasPixelIcons = detectPixelStatusIcons(context)
        return DeviceEnvironment(
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            device = Build.DEVICE,
            androidRelease = Build.VERSION.RELEASE,
            sdkInt = Build.VERSION.SDK_INT,
            oneUiVersion = formatOneUiVersion(oneUiProp, sem),
            rootManager = rootMgr,
            hasVectorCli = hasVector,
            selinuxMode = selinux,
            powerSupplyList = supplies,
            hasPixelStatusIcons = hasPixelIcons
        )
    }

    fun readFuelGaugeViaRoot(): Map<String, String>? {
        val cmd = """
            b=/sys/class/power_supply/battery
            echo "raw=$(cat ${'$'}b/batt_read_raw_soc 2>/dev/null)"
            echo "max=$(cat ${'$'}b/batt_capacity_max 2>/dev/null)"
            echo "cap=$(cat ${'$'}b/capacity 2>/dev/null)"
            echo "cc=$(cat ${'$'}b/charge_counter 2>/dev/null)"
            echo "cf=$(cat ${'$'}b/charge_full 2>/dev/null)"
            echo "v=$(cat ${'$'}b/voltage_now 2>/dev/null)"
            echo "c=$(cat ${'$'}b/current_now 2>/dev/null)"
            echo "t=$(cat ${'$'}b/temp 2>/dev/null)"
            echo "st=$(cat ${'$'}b/status 2>/dev/null)"
            for dir in /sys/class/power_supply/battery /sys/class/power_supply/bms /sys/class/power_supply/maxfg /sys/class/power_supply/max1720x_battery /sys/class/power_supply/fg /sys/class/power_supply/qcom-battery; do
              for node in capacity_raw soc_decimal; do
                if [ -r "${'$'}dir/${'$'}node" ]; then
                  echo "gen_node=${'$'}(basename ${'$'}dir)/${'$'}node"
                  echo "gen_raw=${'$'}(cat ${'$'}dir/${'$'}node 2>/dev/null)"
                  break 2
                fi
              done
            done
        """.trimIndent()
        val res = runSu(cmd)
        if (!res.success || res.output.isBlank()) return null
        val map = mutableMapOf<String, String>()
        for (line in res.output.lines()) {
            val idx = line.indexOf('=')
            if (idx > 0) {
                map[line.substring(0, idx).trim()] = line.substring(idx + 1).trim()
            }
        }
        return map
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
for d in /sys/class/power_supply/battery /sys/class/power_supply/bms /sys/class/power_supply/maxfg /sys/class/power_supply/max1720x_battery /sys/class/power_supply/fg /sys/class/power_supply/qcom-battery; do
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
            for d in /sys/class/power_supply/battery /sys/class/power_supply/bms /sys/class/power_supply/maxfg /sys/class/power_supply/max1720x_battery /sys/class/power_supply/fg /sys/class/power_supply/qcom-battery; do
              for f in batt_capacity_max batt_read_raw_soc capacity_raw soc_decimal; do
                [ -e "${'$'}d/${'$'}f" ] && chmod 0644 "${'$'}d/${'$'}f" 2>/dev/null || true
              done
            done
            echo "OK: Fuel gauge read-only access enabled (live + persistent module)"
        """.trimIndent()
        return runSu(script)
    }

    fun configureVectorScope(): RootCommandResult {
        val script = """
            CLI=/data/adb/lspd/cli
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
