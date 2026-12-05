# Changelog

All notable changes to **Decimal Battery** are documented here.

## [v1.1.0] - 2026-12-05

### Added
- **Package ID**: Renamed module and application package to `com.mahanytt.decimalbattery`.
- **Comma Separator Option**: Toggle between dot (`41.2%`) and comma (`41,2%`) formatting across Status Bar, Lock Screen, AOD, Settings, and Device Care.
- **Multi-OEM Fuel Gauge Probes**: Added auto-calibrated `capacity_raw` / `soc_decimal` reader (0.01%, Q8.8 RepSOC, 0.1%, 0.001%) and `charge_counter / charge_full` fallback alongside Samsung `max77775` (`batt_read_raw_soc / batt_capacity_max`).
- **AOSP Hooks**: Added `BatteryMeterView.updatePercentText`, `SettingsLib Utils.formatPercentage`, and AOSP `BatteryInfo` hooks alongside Samsung One UI hooks.
- **Root Setup & Diagnostics**: Added multi-root manager detection (KernelSU, Magisk, APatch), dynamic SELinux type discovery for persistent `sepolicy.rule` module creation, Power Supply Inspector, and Markdown diagnostic export.

### Fixed
- **Live Pill Padding Adjustment**: Fixed Kotlin `data class` `hashCode()` invalidation by replacing `WeakHashMap` with an identity-keyed `WeakIdentityMap` for `BatteryLayoutState`, balanced left/gap/right padding allocation, and registered a process-safe `ACTION_SETTINGS_CHANGED` receiver in `SystemUIApplication`.
- **R8 Release Self-Hook**: Prevented R8 from inlining or stripping `ModuleStatus.isModuleActive()` in minified release APKs.
- **Hardware Telemetry Scaling & Throttling**: Preserved the 60-second `batt_capacity_max` cache during live ticks, handled mV/mA vs uV/uA sysfs units cleanly, scoped `DeviceCareBatteryHooks` SettingsLib formatting to battery callers, and fixed non-Samsung Vector scope configuration.
- **UI Streamlining**: Removed the unused interactive pill bench preview card from the `STYLE` tab and bundled Space Grotesk, Plus Jakarta Sans, and JetBrains Mono fonts.

## [v1.0.0] - 2026-11-25

### Added
- Initial One UI 9 (Android 17) hardware decimal battery prototype for Galaxy S26 Ultra (`SM-S948B`).
- Compose pill width expansion, optical typography centering, 120Hz `Snapshot.sendApplyNotifications()` live refresh, and charging chip / Now Bar / Lock Screen / AOD / Settings / Device Care hooks.
