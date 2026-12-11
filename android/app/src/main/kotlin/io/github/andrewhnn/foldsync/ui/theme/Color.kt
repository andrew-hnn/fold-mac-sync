package io.github.andrewhnn.foldsync.ui.theme

import androidx.compose.ui.graphics.Color

// Static fallback palette, seeded from the FoldSync blue (also used by the extend bar's action chip,
// 0xFF3A6FF7). Only used when Material You dynamic color is unavailable or disabled; on the Fold
// (Android 12+) dynamic color normally wins. Values follow the Material 3 tonal roles.

// Light
val md_primary_light = Color(0xFF2F57D4)
val md_onPrimary_light = Color(0xFFFFFFFF)
val md_primaryContainer_light = Color(0xFFDCE1FF)
val md_onPrimaryContainer_light = Color(0xFF001258)
val md_secondary_light = Color(0xFF585E71)
val md_onSecondary_light = Color(0xFFFFFFFF)
val md_secondaryContainer_light = Color(0xFFDCE2F9)
val md_onSecondaryContainer_light = Color(0xFF151B2C)
val md_tertiary_light = Color(0xFF725572)
val md_onTertiary_light = Color(0xFFFFFFFF)
val md_tertiaryContainer_light = Color(0xFFFDD7FA)
val md_onTertiaryContainer_light = Color(0xFF2A122C)
val md_error_light = Color(0xFFBA1A1A)
val md_onError_light = Color(0xFFFFFFFF)
val md_errorContainer_light = Color(0xFFFFDAD6)
val md_onErrorContainer_light = Color(0xFF410002)
val md_background_light = Color(0xFFFAF8FF)
val md_onBackground_light = Color(0xFF1A1B20)
val md_surface_light = Color(0xFFFAF8FF)
val md_onSurface_light = Color(0xFF1A1B20)
val md_surfaceVariant_light = Color(0xFFE1E2EC)
val md_onSurfaceVariant_light = Color(0xFF44464F)
val md_outline_light = Color(0xFF757780)
val md_outlineVariant_light = Color(0xFFC5C6D0)
val md_inverseSurface_light = Color(0xFF2F3036)
val md_inverseOnSurface_light = Color(0xFFF1F0F7)
val md_inversePrimary_light = Color(0xFFB4C5FF)
val md_surfaceTint_light = Color(0xFF2F57D4)

// Dark
val md_primary_dark = Color(0xFFB4C5FF)
val md_onPrimary_dark = Color(0xFF002686)
val md_primaryContainer_dark = Color(0xFF123EBB)
val md_onPrimaryContainer_dark = Color(0xFFDCE1FF)
val md_secondary_dark = Color(0xFFC0C6DD)
val md_onSecondary_dark = Color(0xFF2A3042)
val md_secondaryContainer_dark = Color(0xFF414659)
val md_onSecondaryContainer_dark = Color(0xFFDCE2F9)
val md_tertiary_dark = Color(0xFFE0BBDD)
val md_onTertiary_dark = Color(0xFF412742)
val md_tertiaryContainer_dark = Color(0xFF593D59)
val md_onTertiaryContainer_dark = Color(0xFFFDD7FA)
val md_error_dark = Color(0xFFFFB4AB)
val md_onError_dark = Color(0xFF690005)
val md_errorContainer_dark = Color(0xFF93000A)
val md_onErrorContainer_dark = Color(0xFFFFDAD6)
val md_background_dark = Color(0xFF121318)
val md_onBackground_dark = Color(0xFFE2E2E9)
val md_surface_dark = Color(0xFF121318)
val md_onSurface_dark = Color(0xFFE2E2E9)
val md_surfaceVariant_dark = Color(0xFF44464F)
val md_onSurfaceVariant_dark = Color(0xFFC5C6D0)
val md_outline_dark = Color(0xFF8F909A)
val md_outlineVariant_dark = Color(0xFF44464F)
val md_inverseSurface_dark = Color(0xFFE2E2E9)
val md_inverseOnSurface_dark = Color(0xFF2F3036)
val md_inversePrimary_dark = Color(0xFF2F57D4)
val md_surfaceTint_dark = Color(0xFFB4C5FF)

// Shared status accents (connection state dots). Kept outside the scheme so they read the same in
// light and dark; tuned to sit on either surface.
val StatusOk = Color(0xFF2E7D4F)
val StatusWarn = Color(0xFFB2831A)
val StatusIdle = Color(0xFF8A8D98)
