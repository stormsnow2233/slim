package com.storm.shijuan.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.Shapes
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.storm.shijuan.R

// ── 主题风格枚举 ──
enum class AppThemeStyle(val id: Int, val title: String, val subtitle: String) {
    Classic(0, "经典书卷", "国风暖玉"),
    MiuiX(1, "MiuiX 极简", "澎湃蔚蓝");

    companion object {
        fun fromId(id: Int): AppThemeStyle = entries.find { it.id == id } ?: Classic
    }
}

// ── 深浅色模式枚举 ──
enum class AppThemeMode(val id: Int, val title: String) {
    System(0, "跟随系统"),
    Light(1, "浅色模式"),
    Dark(2, "深色模式");

    companion object {
        fun fromId(id: Int): AppThemeMode = entries.find { it.id == id } ?: System
    }
}

val LocalAppThemeStyle = compositionLocalOf { AppThemeStyle.Classic }
val LocalAppThemeSeedColor = compositionLocalOf<Color?> { null }
val LocalEinkMode = compositionLocalOf { false }
val LocalEinkDark = compositionLocalOf { false }
val LocalM3ExpressiveEnabled = compositionLocalOf { false }
val LocalMd2Mode = compositionLocalOf { false }

// ── 经典书卷色：暖米白 + 赭石 ──
val Paper = Color(0xFFF8F3EA)
val PaperDeep = Color(0xFFF0E7D8)
val Ink = Color(0xFF2B241C)
val InkSoft = Color(0xFF6B5D4C)
val Cinnabar = Color(0xFF9C4A2F)
val CinnabarLight = Color(0xFFC46B45)
val Bamboo = Color(0xFF5C7A5A)

// ── 经典 Material Design 2 (Android 6/7) 配色 ──
private val Md2LightColors = lightColorScheme(
    primary = Color(0xFF009688),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF00796B),
    onPrimaryContainer = Color.White,
    secondary = Color(0xFFFF5722),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0E0E0),
    onSecondaryContainer = Color(0xFF212121),
    background = Color(0xFFEEEEEE),
    onBackground = Color(0xFF212121),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF212121),
    surfaceVariant = Color(0xFFE0E0E0),
    onSurfaceVariant = Color(0xFF757575),
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFF5F5F5),
    outline = Color(0xFFBDBDBD),
    outlineVariant = Color(0xFFE0E0E0),
    error = Color(0xFFD32F2F),
)

private val Md2DarkColors = darkColorScheme(
    primary = Color(0xFF80CBC4),
    onPrimary = Color(0xFF003731),
    primaryContainer = Color(0xFF00695C),
    onPrimaryContainer = Color(0xFFE0F2F1),
    secondary = Color(0xFFFF8A65),
    onSecondary = Color(0xFF4E1500),
    secondaryContainer = Color(0xFF424242),
    onSecondaryContainer = Color(0xFFFFFFFF),
    background = Color(0xFF303030),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF424242),
    onSurface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF525252),
    onSurfaceVariant = Color(0xFFBDBDBD),
    surfaceTint = Color.Transparent,
    surfaceContainerLowest = Color(0xFF303030),
    surfaceContainerLow = Color(0xFF383838),
    surfaceContainer = Color(0xFF424242),
    surfaceContainerHigh = Color(0xFF424242),
    surfaceContainerHighest = Color(0xFF4D4D4D),
    outline = Color(0xFF616161),
    outlineVariant = Color(0xFF525252),
    error = Color(0xFFEF5350),
)

private val ClassicLightColors = lightColorScheme(
    primary = Cinnabar,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF3D9CE),
    onPrimaryContainer = Color(0xFF3B1408),
    secondary = Bamboo,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE7DA),
    onSecondaryContainer = Color(0xFF17251A),
    background = Paper,
    onBackground = Ink,
    surface = Color(0xFFFDFAF4),
    onSurface = Ink,
    surfaceVariant = PaperDeep,
    onSurfaceVariant = InkSoft,
    outline = Color(0xFFD5C7B2),
    outlineVariant = Color(0xFFE8DDCB),
    error = Color(0xFFB3261E),
)

private val ClassicDarkColors = darkColorScheme(
    primary = Color(0xFFE8A884),
    onPrimary = Color(0xFF44200F),
    primaryContainer = Color(0xFF5E2E18),
    onPrimaryContainer = Color(0xFFFFDBCB),
    secondary = Color(0xFFA8C4A6),
    onSecondary = Color(0xFF17311B),
    background = Color(0xFF15120E),
    onBackground = Color(0xFFEDE4D7),
    surface = Color(0xFF1D1913),
    onSurface = Color(0xFFEDE4D7),
    surfaceVariant = Color(0xFF2A241C),
    onSurfaceVariant = Color(0xFFBDAE9A),
    outline = Color(0xFF4A4034),
    outlineVariant = Color(0xFF332B22),
)

// ── MiuiX (HyperOS / MIUI 极简设计系统) ──
// 采用 compose-miuix-ui 官方设计规范
val MiuixBlue = Color(0xFF3482FF)
val MiuixDarkBlue = Color(0xFF277AF7)
val MiuixTeal = Color(0xFF00C4B4)

private val MiuixLightColors = lightColorScheme(
    primary = MiuixBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEAF2FF),
    onPrimaryContainer = Color(0xFF0056C7),
    secondary = MiuixTeal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF0F0F0),
    onSecondaryContainer = Color(0xFF303030),
    tertiary = Color(0xFFFF6900),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFEDE0),
    onTertiaryContainer = Color(0xFF6B2600),
    background = Color(0xFFF7F7F7),
    onBackground = Color(0xFF111111),
    surface = Color.White,
    onSurface = Color(0xFF111111),
    surfaceVariant = Color(0xFFEDEDF0),
    onSurfaceVariant = Color(0xFF8C93B0),
    outline = Color(0xFFD9D9D9),
    outlineVariant = Color(0xFFE5E5EA),
    error = Color(0xFFE94634),
    onError = Color.White,
    errorContainer = Color(0xFFFFF0EE),
    onErrorContainer = Color(0xFFB01D11),
)

private val MiuixDarkColors = darkColorScheme(
    primary = MiuixDarkBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF1E3A63),
    onPrimaryContainer = Color(0xFF99C7F1),
    secondary = MiuixTeal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF434343),
    onSecondaryContainer = Color(0xFFD9D9D9),
    tertiary = Color(0xFFFF7A22),
    onTertiary = Color(0xFF3E1400),
    tertiaryContainer = Color(0xFF4F2208),
    onTertiaryContainer = Color(0xFFFFDBCB),
    background = Color(0xFF141414),
    onBackground = Color(0xE6FFFFFF),
    surface = Color(0xFF242424),
    onSurface = Color(0xFFF2F2F2),
    surfaceVariant = Color(0xFF2D2D2D),
    onSurfaceVariant = Color(0xFF959595),
    outline = Color(0xFF404040),
    outlineVariant = Color(0xFF333333),
    error = Color(0xFFF12522),
    onError = Color.White,
    errorContainer = Color(0xFF3D0C0A),
    onErrorContainer = Color(0xFFFFDAD6),
)

// ── 字体定义（Google Sans & MiSans 级联回退） ──
val GoogleSansFontFamily = FontFamily(
    Font(R.font.google_sans_regular, weight = FontWeight.Normal),
    Font(R.font.google_sans_medium, weight = FontWeight.Medium),
    Font(R.font.google_sans_bold, weight = FontWeight.Bold),
    Font(DeviceFontFamilyName("google-sans"), weight = FontWeight.Normal),
    Font(DeviceFontFamilyName("google-sans-medium"), weight = FontWeight.Medium),
    Font(DeviceFontFamilyName("google-sans-bold"), weight = FontWeight.Bold),
    Font(DeviceFontFamilyName("sans-serif"), weight = FontWeight.Normal),
)

val MiSansFontFamily = FontFamily(
    Font(DeviceFontFamilyName("misans"), weight = FontWeight.Normal),
    Font(DeviceFontFamilyName("misans-normal"), weight = FontWeight.Normal),
    Font(DeviceFontFamilyName("misans-medium"), weight = FontWeight.Medium),
    Font(DeviceFontFamilyName("misans-semibold"), weight = FontWeight.SemiBold),
    Font(DeviceFontFamilyName("misans-bold"), weight = FontWeight.Bold),
    Font(R.font.misans_latin, weight = FontWeight.Normal),
    Font(R.font.misans_latin, weight = FontWeight.Medium),
    Font(R.font.misans_latin, weight = FontWeight.Bold),
    Font(DeviceFontFamilyName("sans-serif"), weight = FontWeight.Normal),
)

fun buildMiuixTextStyles(fontFamily: FontFamily): top.yukonga.miuix.kmp.theme.TextStyles {
    val base = top.yukonga.miuix.kmp.theme.defaultTextStyles()
    return base.copy(
        main = base.main.copy(fontFamily = fontFamily),
        paragraph = base.paragraph.copy(fontFamily = fontFamily),
        body1 = base.body1.copy(fontFamily = fontFamily),
        body2 = base.body2.copy(fontFamily = fontFamily),
        button = base.button.copy(fontFamily = fontFamily),
        footnote1 = base.footnote1.copy(fontFamily = fontFamily),
        footnote2 = base.footnote2.copy(fontFamily = fontFamily),
        headline1 = base.headline1.copy(fontFamily = fontFamily),
        headline2 = base.headline2.copy(fontFamily = fontFamily),
        subtitle = base.subtitle.copy(fontFamily = fontFamily),
        title1 = base.title1.copy(fontFamily = fontFamily),
        title2 = base.title2.copy(fontFamily = fontFamily),
        title3 = base.title3.copy(fontFamily = fontFamily),
        title4 = base.title4.copy(fontFamily = fontFamily),
    )
}

private fun createTypography(fontFamily: FontFamily, isMiuix: Boolean): Typography {
    return Typography(
        headlineLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = if (isMiuix) 30.sp else 28.sp,
            fontWeight = if (isMiuix) FontWeight.Bold else FontWeight.SemiBold,
            letterSpacing = 0.sp
        ),
        headlineMedium = TextStyle(
            fontFamily = fontFamily,
            fontSize = if (isMiuix) 24.sp else 23.sp,
            fontWeight = if (isMiuix) FontWeight.Bold else FontWeight.SemiBold
        ),
        headlineSmall = TextStyle(
            fontFamily = fontFamily,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold
        ),
        titleLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = if (isMiuix) 21.sp else 20.sp,
            fontWeight = FontWeight.SemiBold
        ),
        titleMedium = TextStyle(
            fontFamily = fontFamily,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium
        ),
        titleSmall = TextStyle(
            fontFamily = fontFamily,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium
        ),
        bodyLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = 16.sp,
            lineHeight = 24.sp
        ),
        bodyMedium = TextStyle(
            fontFamily = fontFamily,
            fontSize = 14.sp,
            lineHeight = 21.sp
        ),
        bodySmall = TextStyle(
            fontFamily = fontFamily,
            fontSize = 12.sp,
            lineHeight = 16.sp
        ),
        labelLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = 14.sp,
            fontWeight = if (isMiuix) FontWeight.SemiBold else FontWeight.Medium
        ),
        labelMedium = TextStyle(
            fontFamily = fontFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        ),
        labelSmall = TextStyle(
            fontFamily = fontFamily,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium
        ),
    )
}

private val MiuixShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(22.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(34.dp),
)

private val EinkLightColors = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEAEAEA),
    onPrimaryContainer = Color.Black,
    secondary = Color(0xFF333333),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF0F0F0),
    onSecondaryContainer = Color.Black,
    tertiary = Color(0xFF222222),
    onTertiary = Color.White,
    background = Color.White,
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color(0xFFF3F3F3),
    onSurfaceVariant = Color(0xFF444444),
    outline = Color(0xFF999999),
    outlineVariant = Color(0xFFD5D5D5),
    error = Color.Black,
    onError = Color.White,
)

private val EinkDarkColors = darkColorScheme(
    primary = Color(0xFFE0E0E0),
    onPrimary = Color.Black,
    primaryContainer = Color(0xFF1A1A1A),
    onPrimaryContainer = Color(0xFFE0E0E0),
    secondary = Color(0xFFBDBDBD),
    onSecondary = Color.Black,
    secondaryContainer = Color(0xFF141414),
    onSecondaryContainer = Color(0xFFE0E0E0),
    tertiary = Color(0xFF9E9E9E),
    onTertiary = Color.Black,
    background = Color.Black,
    onBackground = Color(0xFFE0E0E0),
    surface = Color.Black,
    onSurface = Color(0xFFE0E0E0),
    surfaceVariant = Color(0xFF0E0E0E),
    onSurfaceVariant = Color(0xFF9E9E9E),
    outline = Color(0xFF444444),
    outlineVariant = Color(0xFF222222),
    error = Color(0xFFE0E0E0),
    onError = Color.Black,
)

@Composable
fun ShijuanTheme(
    style: Int = 0,
    dark: Boolean = isSystemInDarkTheme(),
    customSeedColor: Int? = null,
    isLiquidGlass: Boolean = true,
    isEinkMode: Boolean = false,
    isEinkDark: Boolean = false,
    isM3Expressive: Boolean = false,
    isMd2Mode: Boolean = false,
    content: @Composable () -> Unit
) {
    val themeStyle = AppThemeStyle.fromId(style)
    val effectiveDark = if (isEinkMode) isEinkDark else dark
    val md2Active = themeStyle == AppThemeStyle.Classic && isMd2Mode && !isEinkMode
    val (colors, miuixColors) = remember(themeStyle, effectiveDark, customSeedColor, isEinkMode, isEinkDark, md2Active) {
        if (isEinkMode) {
            if (isEinkDark) {
                val mColors = top.yukonga.miuix.kmp.theme.darkColorScheme().copy(
                    primary = Color(0xFFE0E0E0),
                    onPrimary = Color.Black,
                    primaryContainer = Color(0xFF1A1A1A),
                    onPrimaryContainer = Color(0xFFE0E0E0),
                    surface = Color.Black,
                    onSurface = Color(0xFFE0E0E0),
                    background = Color.Black,
                    onBackground = Color(0xFFE0E0E0),
                    dividerLine = Color(0xFF222222),
                )
                Pair(EinkDarkColors, mColors)
            } else {
                val mColors = top.yukonga.miuix.kmp.theme.lightColorScheme().copy(
                    primary = Color.Black,
                    onPrimary = Color.White,
                    primaryContainer = Color(0xFFEAEAEA),
                    onPrimaryContainer = Color.Black,
                    surface = Color.White,
                    onSurface = Color.Black,
                    background = Color.White,
                    onBackground = Color.Black,
                    dividerLine = Color(0xFFD5D5D5),
                )
                Pair(EinkLightColors, mColors)
            }
        } else if (customSeedColor != null) {
            val seed = Color(customSeedColor)
            when (themeStyle) {
                AppThemeStyle.Classic -> {
                    val m3Scheme = if (md2Active) {
                        ThemeColorGenerator.generateMd2Scheme(seed, effectiveDark)
                    } else {
                        ThemeColorGenerator.generateMaterialScheme(seed, effectiveDark)
                    }
                    val baseMiuix = if (effectiveDark) top.yukonga.miuix.kmp.theme.darkColorScheme() else top.yukonga.miuix.kmp.theme.lightColorScheme()
                    val mColors = baseMiuix.copy(
                        primary = m3Scheme.primary,
                        onPrimary = m3Scheme.onPrimary,
                        primaryContainer = m3Scheme.primaryContainer,
                        onPrimaryContainer = m3Scheme.onPrimaryContainer,
                        surface = m3Scheme.surface,
                        onSurface = m3Scheme.onSurface,
                        background = m3Scheme.background,
                        onBackground = m3Scheme.onBackground,
                        dividerLine = m3Scheme.outlineVariant,
                    )
                    Pair(m3Scheme, mColors)
                }
                AppThemeStyle.MiuiX -> {
                    ThemeColorGenerator.generateMiuixScheme(seed, effectiveDark)
                }
            }
        } else {
            val m3Scheme = when (themeStyle) {
                AppThemeStyle.Classic -> when {
                    md2Active -> if (effectiveDark) Md2DarkColors else Md2LightColors
                    effectiveDark -> ClassicDarkColors
                    else -> ClassicLightColors
                }
                AppThemeStyle.MiuiX -> if (effectiveDark) MiuixDarkColors else MiuixLightColors
            }
            val mColors = if (effectiveDark) top.yukonga.miuix.kmp.theme.darkColorScheme()
                          else top.yukonga.miuix.kmp.theme.lightColorScheme()
            Pair(m3Scheme, mColors)
        }
    }
    val currentFontFamily = if (themeStyle == AppThemeStyle.MiuiX) MiSansFontFamily else GoogleSansFontFamily
    val miuixTextStyles = remember(currentFontFamily) { buildMiuixTextStyles(currentFontFamily) }
    val typography = remember(currentFontFamily, themeStyle) {
        createTypography(currentFontFamily, isMiuix = themeStyle == AppThemeStyle.MiuiX)
    }

    val view = LocalView.current
    val context = LocalContext.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            val md2DarkToolbar = md2Active && !effectiveDark && ThemeColorGenerator.calculateLuminance(colors.primary) <= 0.55f
            controller.isAppearanceLightStatusBars = !effectiveDark && !md2DarkToolbar
            controller.isAppearanceLightNavigationBars = !effectiveDark
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.Transparent.toArgb()
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.Transparent.toArgb()
            val lp = window.attributes
            if (lp.screenBrightness != android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) {
                lp.screenBrightness = android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = lp
            }
        }
    }
    val expressiveActive = themeStyle == AppThemeStyle.Classic && isM3Expressive && !isEinkMode && !md2Active
    val md2Shapes = remember {
        Shapes(
            extraSmall = RoundedCornerShape(2.dp),
            small = RoundedCornerShape(4.dp),
            medium = RoundedCornerShape(4.dp),
            large = RoundedCornerShape(4.dp),
            extraLarge = RoundedCornerShape(6.dp),
        )
    }
    val activeShapes = when {
        themeStyle == AppThemeStyle.MiuiX -> MiuixShapes
        md2Active -> md2Shapes
        expressiveActive -> ExpressiveShapes
        else -> Shapes()
    }
    CompositionLocalProvider(
        LocalAppThemeStyle provides themeStyle,
        LocalAppThemeSeedColor provides (customSeedColor?.let { Color(it) }),
        LocalLiquidGlassEnabled provides (isLiquidGlass && !isEinkMode && !md2Active),
        LocalEinkMode provides isEinkMode,
        LocalEinkDark provides isEinkDark,
        LocalM3ExpressiveEnabled provides expressiveActive,
        LocalMd2Mode provides md2Active,
        androidx.compose.material3.LocalTextStyle provides androidx.compose.material3.LocalTextStyle.current.copy(fontFamily = currentFontFamily),
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = typography,
            shapes = activeShapes,
        ) {
            // Keep the content at the same composition location when switching styles,
            // so remembered navigation and screen state are not discarded.
            val materialIndication = androidx.compose.foundation.LocalIndication.current
            top.yukonga.miuix.kmp.theme.MiuixTheme(
                colors = miuixColors,
                textStyles = miuixTextStyles,
            ) {
                CompositionLocalProvider(
                    androidx.compose.foundation.LocalIndication provides
                        if (themeStyle == AppThemeStyle.MiuiX) androidx.compose.foundation.LocalIndication.current
                        else materialIndication
                ) {
                    androidx.compose.foundation.layout.Box {
                        content()
                        if (themeStyle == AppThemeStyle.MiuiX) {
                            top.yukonga.miuix.kmp.utils.MiuixPopupUtils.MiuixPopupHost()
                        }
                    }
                }
            }
        }
    }
}

/** 阅读器配色方案 */
data class ReaderTheme(
    val name: String,
    val bg: Color,
    val text: Color,
    val bar: Color,
)

val EinkReaderTheme = ReaderTheme("水墨", Color.White, Color.Black, Color(0xFFF3F3F3))
val EinkDarkReaderTheme = ReaderTheme("墨水·暗", Color.Black, Color(0xFFD8D8D8), Color(0xFF0A0A0A))

val ReaderThemes = listOf(
    ReaderTheme("纸白", Color(0xFFF8F3EA), Color(0xFF2B241C), Color(0xFFEFE6D8)),
    ReaderTheme("米黄", Color(0xFFF5E6C8), Color(0xFF3A2F22), Color(0xFFE8D6B4)),
    ReaderTheme("护眼绿", Color(0xFFCCE8CF), Color(0xFF23301F), Color(0xFFB9D9BD)),
    ReaderTheme("夜间", Color(0xFF171512), Color(0xFFA8A296), Color(0xFF232019)),
    ReaderTheme("纯黑", Color(0xFF000000), Color(0xFF8C8C8C), Color(0xFF141414)),
    ReaderTheme("MiuiX蓝", Color(0xFFF5F8FF), Color(0xFF1B2A40), Color(0xFFE3EDFA)),
    ReaderTheme("HyperOS黑", Color(0xFF181A1D), Color(0xFFB8C0CC), Color(0xFF22262C)),
)
