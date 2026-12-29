package com.mkkh01.livegametranslator.presentation.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable

private val LgtColorScheme = darkColorScheme(
    primary = LgtPrimary,
    onPrimary = LgtOnPrimary,
    secondary = LgtSecondary,
    onSecondary = LgtBackground,
    background = LgtBackground,
    onBackground = LgtOnBackground,
    surface = LgtSurface,
    onSurface = LgtOnBackground,
    surfaceVariant = LgtSurfaceVariant,
    onSurfaceVariant = LgtMuted,
    error = LgtError,
    onError = LgtBackground,
)

@Composable
fun LgtTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LgtColorScheme,
        typography = LgtTypography,
        content = content,
    )
}
