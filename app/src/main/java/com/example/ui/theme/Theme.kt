package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val HaiTvDarkColorScheme =
  darkColorScheme(
    primary = CoralPrimary,
    onPrimary = CrispWhite,
    primaryContainer = CoralPrimaryContainer,
    onPrimaryContainer = CrispWhite,
    secondary = ElectricViolet,
    onSecondary = CrispWhite,
    secondaryContainer = VioletContainer,
    onSecondaryContainer = CrispWhite,
    background = MidnightBg,
    onBackground = CrispWhite,
    surface = MidnightSurface,
    onSurface = CrispWhite,
    surfaceVariant = MidnightSurfaceVariant,
    onSurfaceVariant = MutedLavender,
    outline = MidnightOutline,
  )

private val HaiTvLightColorScheme =
  lightColorScheme(
    primary = CoralPrimary,
    onPrimary = LightSurface,
    secondary = ElectricViolet,
    onSecondary = LightSurface,
    background = LightBg,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
  )

val HaiTvShapes =
  Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
  )

@Composable
fun HaiTvTheme(
  darkTheme: Boolean = true,
  content: @Composable () -> Unit,
) {
  val colorScheme = if (darkTheme) HaiTvDarkColorScheme else HaiTvLightColorScheme

  MaterialTheme(
    colorScheme = colorScheme,
    typography = HaiTvTypography,
    shapes = HaiTvShapes,
    content = content,
  )
}
