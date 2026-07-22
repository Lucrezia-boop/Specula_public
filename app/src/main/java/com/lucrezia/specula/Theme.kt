package com.lucrezia.specula

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily

val Rubik = FontFamily(Font(R.font.rubik))

private fun Typography.withRubik(): Typography = Typography(
    displayLarge = displayLarge.copy(fontFamily = Rubik),
    displayMedium = displayMedium.copy(fontFamily = Rubik),
    displaySmall = displaySmall.copy(fontFamily = Rubik),
    headlineLarge = headlineLarge.copy(fontFamily = Rubik),
    headlineMedium = headlineMedium.copy(fontFamily = Rubik),
    headlineSmall = headlineSmall.copy(fontFamily = Rubik),
    titleLarge = titleLarge.copy(fontFamily = Rubik),
    titleMedium = titleMedium.copy(fontFamily = Rubik),
    titleSmall = titleSmall.copy(fontFamily = Rubik),
    bodyLarge = bodyLarge.copy(fontFamily = Rubik),
    bodyMedium = bodyMedium.copy(fontFamily = Rubik),
    bodySmall = bodySmall.copy(fontFamily = Rubik),
    labelLarge = labelLarge.copy(fontFamily = Rubik),
    labelMedium = labelMedium.copy(fontFamily = Rubik),
    labelSmall = labelSmall.copy(fontFamily = Rubik)
)

@Composable
fun SpeculaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val ctx = LocalContext.current
    val scheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        if (dark) darkColorScheme() else lightColorScheme()
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography().withRubik(),
        content = content
    )
}
