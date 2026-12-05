package com.mahanytt.decimalbattery.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.mahanytt.decimalbattery.R

object InstrumentPalette {
    val BgCarbon = Color(0xFF0A0A0B)
    val SurfaceMachined = Color(0xFF141416)
    val SurfaceElevated = Color(0xFF1B1B1F)
    val WellRecessed = Color(0xFF0E0E10)
    val HairlineBorder = Color(0xFF26262B)
    val HairlineBright = Color(0xFF34343B)

    val BoneWhite = Color(0xFFF5F5F0)
    val TitaniumGray = Color(0xFF94949C)
    val MutedSteel = Color(0xFF5C5C64)

    val SignalVolt = Color(0xFFC8FF32)
    val OnSignalVolt = Color(0xFF0A0D02)
    val SignalOrange = Color(0xFFFF5A1F)
    val SignalCyan = Color(0xFF4ADE80)
}

@OptIn(ExperimentalTextApi::class)
val DisplayFont = FontFamily(
    Font(
        resId = R.font.space_grotesk,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500))
    ),
    Font(
        resId = R.font.space_grotesk,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600))
    ),
    Font(
        resId = R.font.space_grotesk,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700))
    )
)

@OptIn(ExperimentalTextApi::class)
val BodyFont = FontFamily(
    Font(
        resId = R.font.plus_jakarta_sans,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400))
    ),
    Font(
        resId = R.font.plus_jakarta_sans,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500))
    ),
    Font(
        resId = R.font.plus_jakarta_sans,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600))
    ),
    Font(
        resId = R.font.plus_jakarta_sans,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700))
    )
)

@OptIn(ExperimentalTextApi::class)
val MonoFont = FontFamily(
    Font(
        resId = R.font.jetbrains_mono,
        weight = FontWeight.Normal,
        variationSettings = FontVariation.Settings(FontVariation.weight(400))
    ),
    Font(
        resId = R.font.jetbrains_mono,
        weight = FontWeight.Medium,
        variationSettings = FontVariation.Settings(FontVariation.weight(500))
    ),
    Font(
        resId = R.font.jetbrains_mono,
        weight = FontWeight.SemiBold,
        variationSettings = FontVariation.Settings(FontVariation.weight(600))
    ),
    Font(
        resId = R.font.jetbrains_mono,
        weight = FontWeight.Bold,
        variationSettings = FontVariation.Settings(FontVariation.weight(700))
    )
)

val DecimalBatteryDarkScheme = darkColorScheme(
    primary = InstrumentPalette.SignalVolt,
    onPrimary = InstrumentPalette.OnSignalVolt,
    secondary = InstrumentPalette.SignalOrange,
    background = InstrumentPalette.BgCarbon,
    surface = InstrumentPalette.SurfaceMachined,
    surfaceVariant = InstrumentPalette.SurfaceElevated,
    onBackground = InstrumentPalette.BoneWhite,
    onSurface = InstrumentPalette.BoneWhite,
    outline = InstrumentPalette.HairlineBorder
)
