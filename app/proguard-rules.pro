# Preserve Xposed entry point and hook classes
-keep class com.mahanytt.decimalbattery.xposed.** { *; }

# Preserve self-check hook target so LSPosed / Vector can replace isModuleActive()
-keep class com.mahanytt.decimalbattery.core.ModuleStatus {
    public static boolean isModuleActive();
}

-dontwarn de.robv.android.xposed.**
