package you.deepfuck.shortvideo.ui.dualtrack

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import you.deepfuck.shortvideo.data.V1ThemeMode

@Immutable
data class DualTrackColors(
    val isDark: Boolean,
    val bgBase: Color,
    val bgCard: Color,
    val bgPanel: Color,
    val bgGlass: Color,
    val bgHover: Color,
    val bgActive: Color,
    val borderSubtle: Color,
    val borderFocus: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val textOnAccent: Color,
    val accent: Color,
    val accentHover: Color,
    val accentSoft: Color,
    val accentBorder: Color,
    val ok: Color,
    val okSoft: Color,
    val warn: Color,
    val warnSoft: Color,
    val danger: Color,
    val dangerSoft: Color,
    val backdrop: Color,
)

private val DarkPalette = DualTrackColors(
    isDark = true,
    bgBase = Color(0xFF090A0B),
    bgCard = Color(0xFF16161A),
    bgPanel = Color(0xFF222228),
    bgGlass = Color(0xEB16161A),
    bgHover = Color(0x0FFFFFFF),
    bgActive = Color(0x1FFFFFFF),
    borderSubtle = Color(0xFF2A2A34),
    borderFocus = Color(0xFFE11D48),
    textPrimary = Color(0xFFF3F4F6),
    textSecondary = Color(0xFF9CA3AF),
    textTertiary = Color(0xFF6B7280),
    textOnAccent = Color(0xFFFFFFFF),
    accent = Color(0xFFE11D48),
    accentHover = Color(0xFFBE123C),
    accentSoft = Color(0x26E11D48),
    accentBorder = Color(0x6BE11D48),
    ok = Color(0xFF10B981),
    okSoft = Color(0x2410B981),
    warn = Color(0xFFF59E0B),
    warnSoft = Color(0x24F59E0B),
    danger = Color(0xFFEF4444),
    dangerSoft = Color(0x24EF4444),
    backdrop = Color(0x70000000),
)

private val LightPalette = DualTrackColors(
    isDark = false,
    bgBase = Color(0xFFF6F6F4),
    bgCard = Color(0xFFFFFFFF),
    bgPanel = Color(0xFFEEEEEC),
    bgGlass = Color(0xEBF6F6F4),
    bgHover = Color(0x0B000000),
    bgActive = Color(0x17000000),
    borderSubtle = Color(0xFFE2E3E8),
    borderFocus = Color(0xFFBE123C),
    textPrimary = Color(0xFF14161A),
    textSecondary = Color(0xFF525866),
    textTertiary = Color(0xFF7C8496),
    textOnAccent = Color(0xFFFFFFFF),
    accent = Color(0xFFE11D48),
    accentHover = Color(0xFFBE123C),
    accentSoft = Color(0x1AE11D48),
    accentBorder = Color(0x59E11D48),
    ok = Color(0xFF059669),
    okSoft = Color(0x1A059669),
    warn = Color(0xFFD97706),
    warnSoft = Color(0x1AD97706),
    danger = Color(0xFFDC2626),
    dangerSoft = Color(0x1ADC2626),
    backdrop = Color(0x610A0A0C),
)

val LocalDualTrackColors = staticCompositionLocalOf { DarkPalette }

@Composable
fun DualTrackTheme(
    mode: V1ThemeMode,
    motionSkinEnabled: Boolean = false,
    content: @Composable () -> Unit,
) {
    val palette = if (mode == V1ThemeMode.DARK) DarkPalette else LightPalette
    val motionSkin = if (motionSkinEnabled) MotionSkinConfig.Motion else MotionSkinConfig.Default
    val colorScheme = if (palette.isDark) {
        darkColorScheme(
            primary = palette.accent,
            onPrimary = palette.textOnAccent,
            primaryContainer = palette.accentSoft,
            onPrimaryContainer = palette.textPrimary,
            secondary = palette.textSecondary,
            onSecondary = palette.bgBase,
            background = palette.bgBase,
            onBackground = palette.textPrimary,
            surface = palette.bgCard,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.bgPanel,
            onSurfaceVariant = palette.textSecondary,
            surfaceContainer = palette.bgCard,
            surfaceContainerLow = palette.bgBase,
            surfaceContainerHigh = palette.bgPanel,
            surfaceContainerHighest = palette.bgPanel,
            outline = palette.borderSubtle,
            outlineVariant = palette.borderSubtle,
            error = palette.danger,
        )
    } else {
        lightColorScheme(
            primary = palette.accent,
            onPrimary = palette.textOnAccent,
            primaryContainer = palette.accentSoft,
            onPrimaryContainer = palette.textPrimary,
            secondary = palette.textSecondary,
            onSecondary = palette.bgBase,
            background = palette.bgBase,
            onBackground = palette.textPrimary,
            surface = palette.bgCard,
            onSurface = palette.textPrimary,
            surfaceVariant = palette.bgPanel,
            onSurfaceVariant = palette.textSecondary,
            surfaceContainer = palette.bgCard,
            surfaceContainerLow = palette.bgBase,
            surfaceContainerHigh = palette.bgPanel,
            surfaceContainerHighest = palette.bgPanel,
            outline = palette.borderSubtle,
            outlineVariant = palette.borderSubtle,
            error = palette.danger,
        )
    }

    CompositionLocalProvider(
        LocalDualTrackColors provides palette,
        LocalMotionSkin provides motionSkin,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
