# Contributing to Decimal Battery

Contributions, OEM fuel-gauge mappings, and SystemUI hook PRs are welcome.

## Development Setup

1. Install **JDK 21** and **Android SDK 37.2** (`minSdk 33`, `targetSdk 37`).
2. Clone the repository and build locally:

```bash
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

## Architecture Overview

- `core/FuelGaugeReader.kt` — Kernel `sysfs` fuel-gauge probes (`sec_battery` `batt_read_raw_soc`, generic `capacity_raw` / `soc_decimal`, `charge_counter / charge_full`, and `BatteryManager` telemetry).
- `core/RawSocCalibration.kt`, `core/BatteryFormat.kt`, `core/SamplingPolicy.kt` — Unit detection, number formatting and polling delays. Pure functions with unit tests.
- `core/RootHelper.kt` — Root manager detection, live + persistent SELinux `sepolicy.rule` module installer (`/data/adb/modules/decimal_battery_sysfs`), Vector CLI scoping, and Markdown diagnostic export.
- `core/BatteryConfig.kt` — `XSharedPreferences` persistence + `XposedConfig` live in-memory overrides updated via `ACTION_SETTINGS_CHANGED`.
- `xposed/SystemUiBatteryHooks.kt` — SystemUI entry point, plus the AOSP `BatteryMeterView`, charging chip, Now Bar, Keyguard indication and notification hooks.
- `xposed/ComposePillHooks.kt` & `xposed/PillGeometry.kt` — One UI 8.5 / 9 Compose pill (`BatteryLayoutState`, `SamsungBatteryMeasurePolicy`, `SamsungBatteryComposeViewKt`) and its layout maths.
- `xposed/LegacyMeterHooks.kt` — One UI 7 / 8 / 8.5 `SamsungBatteryMeterDrawable` & `BatteryMeterView`.
- `xposed/LiveSampler.kt` — Background fuel gauge polling while the screen is on.
- `xposed/FlexyPixelBatteryBridge.kt` & `xposed/PixelStyleBatteryRenderer.kt` — Integration and vector decimal capsule renderer for `dev.flexy.pixelstatusicons` (both ROM-integrated and standalone LSPosed module deployments).
- `xposed/AodBatteryHooks.kt`, `SettingsBatteryHooks.kt`, `DeviceCareBatteryHooks.kt` — AOD, Settings (`BatteryLevelPreferenceController`, AOSP `BatteryInfo`, `SettingsLib Utils`), and Samsung Device Care hooks.

## Adding Support for a New Device / ROM

1. Inspect `su -c 'ls /sys/class/power_supply/*'` and find the raw fuel-gauge node (`capacity_raw`, `soc_decimal`, `rsoc`, etc.).
2. If SystemUI uses a custom Compose or View battery class on your OEM skin, pull `/system_ext/priv-app/SystemUI/SystemUI.apk` (or `/system/priv-app/SystemUI/SystemUI.apk`) on your device to identify the exact battery text/canvas classes, or attach **System → Copy diagnostic report** in an **OEM Support Request** issue.
3. Verify both `:app:assembleDebug` and R8-minified `:app:assembleRelease` before opening a PR (ensure `ModuleStatus.isModuleActive` remains preserved in release builds).
