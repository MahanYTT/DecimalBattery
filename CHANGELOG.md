# Changelog

All notable changes to **Decimal Battery** are documented here.

## [v1.2.0] - 2026-12-13

### Added
- **Flexy Pixel / iOS 27 Status Icons Compatibility (`dev.flexy.pixelstatusicons`)**:
  - Added `PixelStyleBatteryRenderer` and `FlexyPixelBatteryBridge` supporting both ROM-integrated builds (UN1CA / ProjectZesT `NativeIconsBridge`) and standalone LSPosed installations.
  - Dynamically expands the Pixel / iOS capsule width, fractional fill bar, inline charging bolt, terminal nub spacing, and `DST_OUT` vector text path rendering to fit real `0.1%` / `0.01%` decimals without triggering `PixelBatteryArt.DIGITS` out-of-bounds crashes.
  - Supports text-only (`hideBackground`) mode, icon-only status bar + dual Quick Settings shade mode, and live padding/scale slider updates.
- **Full Samsung One UI 7 / 8 / 8.5 Support**:
  - Overhauled `SamsungBatteryMeterDrawable` and `BatteryMeterView` hooks with dynamic `textPaint` width measurement, balanced symmetric icon + decimal text block alignment (`getTextBounds`, `getTextOriginX`, `getChargingIconBounds`), One UI 8.5 background-off (`"91%"`) support, and bidirectional (grow + shrink) live `scaleBatteryMeterViewsLegacy` / `scaleBatteryMeterViews` container resizing.
  - Made `BatteryLayoutState` hooks resilient to constructor parameter count / signature changes across One UI 8.5 and One UI 9 builds by reading fields by name rather than fixed constructor indices, and widened synthetic draw-lambda lookup (`0..15`).
  - Added `ro.build.version.oneui` parsing (correctly reporting e.g. `One UI 8.5`), Android 14/15 `sysfs` SELinux domains (`platform_app_34` / `35`), and `Status Icon Mod` detection in the companion app & diagnostic report.

### Security & Performance
- Authenticated `ACTION_SETTINGS_CHANGED` live config broadcasts on Android 14+ using `BroadcastOptions.setShareIdentityEnabled(true)` and `getSentFromPackage()` verification.
- Lazily arm the legacy `Canvas.drawText` hook only when `SamsungBatteryMeterDrawable` is instantiated or draws, and dynamically discover the running app SELinux domain via `ps -AZ` for `sepolicy.rule`.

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
