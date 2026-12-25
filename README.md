<div align="center">

# Decimal Battery

**Real `0.01%` hardware-precision decimal battery percentages (`49.27%` / `49,2%`) across Android SystemUI, Lock Screen, Always On Display, and Settings.**

Built natively for **Samsung One UI 7–9 (Android 15–17)** with **`dev.flexy.pixelstatusicons` (Pixel / iOS 27 Status Icons)** compatibility, multi-OEM hardware fuel-gauge probes, and classic AOSP hooks.

[![Latest Release](https://img.shields.io/github/v/release/MahanYTT/DecimalBattery?style=flat-square&color=c8ff32&labelColor=141416)](https://github.com/MahanYTT/DecimalBattery/releases/latest)
[![Build CI](https://img.shields.io/github/actions/workflow/status/MahanYTT/DecimalBattery/build.yml?branch=main&style=flat-square&label=CI%20Build&labelColor=141416)](https://github.com/MahanYTT/DecimalBattery/actions/workflows/build.yml)
[![Android 13-17](https://img.shields.io/badge/Android-13%E2%80%9317%20(SDK%2033%E2%80%9337)-141416?style=flat-square&logo=android&logoColor=c8ff32)](https://github.com/MahanYTT/DecimalBattery)
[![Xposed API 82+](https://img.shields.io/badge/Xposed-API%2082%2B%20(LSPosed%20%2F%20Vector)-141416?style=flat-square)](https://github.com/MahanYTT/DecimalBattery)
[![License: MIT](https://img.shields.io/github/license/MahanYTT/DecimalBattery?style=flat-square&color=94949c&labelColor=141416)](LICENSE)

</div>

---

## Live Hardware Screenshots (Galaxy S26 Ultra · One UI 9 / Android 17)

Live pill padding adjustment (`-15%` to `+40%`) resizes the native Jetpack Compose status-bar battery capsule in real time without restarting `SystemUI`:

| Compact (`-15%` padding · `148 px`) | Default (`0%` padding · `162 px`) | Wide (`+40%` padding · `228 px`) |
| :---: | :---: | :---: |
| ![Compact status bar battery pill showing 55.07](docs/assets/pill-compact.png) | ![Default status bar battery pill showing 49.27](docs/assets/pill-default.png) | ![Wide status bar battery pill showing 55.07](docs/assets/pill-wide.png) |

---

## Features

- **True Hardware Fuel-Gauge Precision (`0.01%`)** — Reads raw capacity registers directly from kernel `sysfs` nodes (`batt_read_raw_soc`, `capacity_raw`, `soc_decimal`) rather than timer-guessing or faking decimals.
- **Native Samsung One UI 9 Compose Pill** — Dynamically expands `BatteryLayoutState.totalWidthPx`, balances icon-to-text padding, optically centers Canvas typography, and flushes updates via Compose `Snapshot.sendApplyNotifications()` for sub-frame latency while the screen is on.
- **Decimals Down to `0.0%`** — At 4% and below One UI adds its "!" to the pill. The decimals stay next to it (`! 4.3`, `! 0.2`).
- **Easy on the Battery** — The fuel gauge is read on a background thread, less often while the number holds still, and never with the screen off.
- **System-Wide Battery Coverage**:
  - **Status Bar & Quick Settings Header** — One UI 8.5 / 9 `SamsungBatteryComposeView`, One UI 7 / 8 / 8.5 `SamsungBatteryMeterDrawable` + `BatteryMeterView`, **`dev.flexy.pixelstatusicons`** (`PixelBattery`), and AOSP `BatteryMeterView.updatePercentText`
  - **Charging Popup Chip & Lock Screen Now Bar** — `SamsungBatteryStatusChip` and `ChargerNowBarView`
  - **Lock Screen & Notifications** — `KeyguardIndicationController` and `ChargingNotificationTextFormatter`
  - **Always On Display (AOD)** — `com.samsung.android.uniform.widget.battery.*` and `ChargingInfoView`
  - **Settings & Device Care** — `BatteryLevelPreferenceController`, `BatteryInfoProgressView` (smooth float progress + Spanned text), AOSP `BatteryInfo`, and battery-scoped `SettingsLib Utils.formatPercentage`
- **Zero-Reboot Live Customization**:
  - Switch between `0.1%` tenths and `0.01%` hundredths
  - Choose dot (`49.27%`) or comma (`49,27%`) decimal separator
  - Keep `100%` clean at full charge (optional)
  - Adjust pill padding (`-15%` to `+45%`), pill font scale (`75%` to `105%`), and refresh rate (`¼ s` to `2 s`)
- **One-Tap Root Setup & Diagnostic Inspector**:
  - Live dashboard (exact level, voltage, current, power, temperature, three-minute trace, rate in `% per min`)
  - Auto-discovers fuel-gauge SELinux file labels and installs a persistent KernelSU / Magisk / APatch module (`/data/adb/modules/decimal_battery_sysfs`)
  - Exports a ready-to-paste Markdown diagnostic report (**System → Copy diagnostic report**)

---

## How Hardware Precision Works

Decimal Battery selects the highest-resolution readable source on your kernel in priority order:

1. **Samsung `sec_battery` / `max77775` (Primary on Samsung Galaxy)**
   Applies the exact kernel scaling formula from `max77775_fg_get_scaled_capacity`:
   ```text
   percent = clamp(batt_read_raw_soc * 10.0 / batt_capacity_max, 0.0, 100.0)
   ```
2. **Qualcomm / Maxim / Pixel / Multi-OEM `capacity_raw` & `soc_decimal`**
   Probes `/sys/class/power_supply/{battery,bms,maxfg,max1720x_battery,fg,fuelgauge,qcom-battery}` and auto-calibrates raw register scaling (`÷100.0`, `÷256.0` for Q8.8 RepSOC, `÷10.0`, or `÷1000.0`) against Android's reported integer `capacity`, and keeps the detected unit for levels below 1% where several would fit.
3. **Universal `charge_counter / charge_full` Fallback**
   Reads `charge_counter` (µAh) and `charge_full` via `sysfs` or `BatteryManager` when raw SOC registers are unavailable, with the rated capacity standing in for an unreadable `charge_full`.

---

## Device & ROM Compatibility

| ROM / Device | Status | What Works | Limitations / Notes |
| :--- | :--- | :--- | :--- |
| **Samsung One UI 9 (Android 17)**<br>Tested on Galaxy S26 Ultra (`SM-S948B`) | **Verified** | Full Compose status bar & QS pill, live pill padding, charging chip, Now Bar, Lock Screen charging text, AOD, Settings & Device Care | — |
| **Samsung One UI 7 / 8 / 8.5**<br>*(incl. `dev.flexy.pixelstatusicons`)* | **Engineered (Community Feedback)** | Dynamic `SamsungBatteryMeterDrawable` & `BatteryMeterView` resizing, symmetric charging bolt alignment, signature-agnostic `BatteryLayoutState` Compose hooks, Pixel / iOS 27 capsule vector decimals, AOD, Device Care & Settings | Implemented from decompiled One UI 8 / 8.5 & `dev.flexy.pixelstatusicons` bytecode; please test and report edge cases with **Copy diagnostic report** |
| **AOSP / LineageOS / Pixel (Android 13–17)** | **Experimental (Hooks Unverified on Device)** | Classic `BatteryMeterView.updatePercentText`, `BatteryInfo`, `SettingsLib Utils.formatPercentage`, and `capacity_raw` / `charge_counter` readers | Newer Pixel Compose `UnifiedBattery` glyph-path icons do not render a `TextView` percentage and are not hooked yet |
| **HyperOS / MIUI / ColorOS / OxygenOS** | **Partial / Untested** | Companion telemetry dashboard + generic `capacity_raw` / `soc_decimal` probing | Heavily customized OEM SystemUI battery views usually need dedicated hook PRs — share your **Diagnostic Report** in an [OEM Support Issue](.github/ISSUE_TEMPLATE/oem_support.yml) |

---

## Requirements & 3-Step Install

- **Root**: KernelSU / KernelSU Next, Magisk, or APatch
- **Xposed Framework**: Vector or LSPosed (API 82+)

1. **Install** the latest APK from [GitHub Releases](https://github.com/MahanYTT/DecimalBattery/releases/latest) (`com.mahanytt.decimalbattery`).
2. **Enable & Scope in Vector / LSPosed**:
   - Enable **Decimal Battery**
   - Scope `com.android.systemui` (plus `com.android.settings`, and `com.samsung.android.app.aodservice` + `com.samsung.android.lool` on Samsung)
   - Or open **Decimal Battery** and tap **Enable in Vector** if `/data/adb/lspd/cli` is installed
3. **Unlock Sysfs & Restart SystemUI**:
   - Tap **Unlock fuel gauge** inside the app (applies live SELinux read-only rules and installs `/data/adb/modules/decimal_battery_sysfs` so permissions survive reboots)
   - Tap **Restart SystemUI** in the **System** tab

---

## Troubleshooting & FAQ

- **Status pill shows whole numbers or integer fallback?**
  Tap **System → Unlock fuel gauge** and check whether **Fuel gauge** says `Unlocked`. If your kernel stores raw SOC under a different node name, expand **Kernel power supplies** and open an [OEM Support Request](.github/ISSUE_TEMPLATE/oem_support.yml).
- **Sliders or formatting toggles don't update immediately?**
  Ensure **Decimal Battery** itself (`com.mahanytt.decimalbattery`) and `com.android.systemui` are both enabled in Vector/LSPosed so `XSharedPreferences` and `ACTION_SETTINGS_CHANGED` stay synced.
- **Android refuses to update from v1.2.0?**
  `v1.2.0` was signed with a temporary CI key. Uninstall it once, then install the current version. `v1.1.0` and `v1.3.0` onwards share the same key (SHA-256 `8fe7a4ae…5dbfa2`) and update in place.

---

## Building from Source

Requires **JDK 21** and **Android SDK 37.2** (`minSdk 33`, `targetSdk 37`).

```bash
git clone https://github.com/MahanYTT/DecimalBattery.git
cd DecimalBattery
./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
```

Optional release signing environment variables (supported both locally and via GitHub Actions repository secrets):

| Variable / Secret | Purpose |
| :--- | :--- |
| `KEYSTORE_BASE64` *(CI only)* | Base64-encoded `.jks` / `.keystore` decoded to `KEYSTORE_PATH` on runner |
| `KEYSTORE_PATH` | Path to local release keystore file |
| `KEYSTORE_PASSWORD` | Keystore store password |
| `KEY_ALIAS` | Signing key alias |
| `KEY_PASSWORD` | Signing key password |

---

## License

Licensed under the [MIT License](LICENSE).
