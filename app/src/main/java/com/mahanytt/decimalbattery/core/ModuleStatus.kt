package com.mahanytt.decimalbattery.core

object ModuleStatus {
    @JvmStatic
    fun isModuleActive(): Boolean = java.lang.Boolean.getBoolean("com.mahanytt.decimalbattery.hooked")
}
