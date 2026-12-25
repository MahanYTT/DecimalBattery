package com.mahanytt.decimalbattery.ui

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import com.mahanytt.decimalbattery.R

object Palette {
    val Background = Color(0xFF0A0A0B)
    val Card = Color(0xFF141416)
    val Raised = Color(0xFF232328)
    val Well = Color(0xFF0D0D0F)
    val Hairline = Color(0xFF26262B)
    val HairlineBright = Color(0xFF3A3A42)

    val Text = Color(0xFFF5F5F0)
    val TextMuted = Color(0xFFA0A0A8)

    val Volt = Color(0xFFC8FF32)
    val OnVolt = Color(0xFF0A0D02)
    val Amber = Color(0xFFFFB648)
    val Red = Color(0xFFFF5B4A)
}

/** Colour follows what the battery is doing: nothing special, charging, low or critical. */
fun batteryColor(percent: Double, charging: Boolean): Color = when {
    charging -> Palette.Volt
    percent < 5.0 -> Palette.Red
    percent < 16.0 -> Palette.Amber
    else -> Palette.Text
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
    primary = Palette.Volt,
    onPrimary = Palette.OnVolt,
    secondary = Palette.Amber,
    error = Palette.Red,
    background = Palette.Background,
    surface = Palette.Card,
    surfaceVariant = Palette.Raised,
    onBackground = Palette.Text,
    onSurface = Palette.Text,
    onSurfaceVariant = Palette.TextMuted,
    outline = Palette.HairlineBright,
    inverseSurface = Palette.Raised,
    inverseOnSurface = Palette.Text,
    inversePrimary = Palette.Volt
)

/** Fixed-width digits, so live numbers don't shift sideways as they tick. */
const val TABULAR = "tnum"
