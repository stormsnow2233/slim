package com.storm.shijuan.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min

/**
 * Prism 主题的默认种子色。
 * 相比旧的赭石色，更接近 prism_ui 的冷调靛蓝纸张风格。
 */
val PrismDefaultSeed = Color(0xFF4F6EF7)

/**
 * 连续圆角（squircle）形状。
 * 用三次贝塞尔近似 superellipse 的转角，视觉上比普通圆弧更像 iOS / prism_ui 的卡片。
 */
class SquircleShape(private val radius: Dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = with(density) { radius.toPx() }.coerceAtMost(min(size.width, size.height) / 2f)
        if (r <= 0f || size.width <= 0f || size.height <= 0f) {
            return Outline.Rectangle(Rect(0f, 0f, size.width, size.height))
        }
        val c = r * 0.42f
        val path = Path().apply {
            moveTo(r, 0f)
            lineTo(size.width - r, 0f)
            cubicTo(size.width - r + c, 0f, size.width, r - c, size.width, r)
            lineTo(size.width, size.height - r)
            cubicTo(size.width, size.height - r + c, size.width - r + c, size.height, size.width - r, size.height)
            lineTo(r, size.height)
            cubicTo(r - c, size.height, 0f, size.height - r + c, 0f, size.height - r)
            lineTo(0f, r)
            cubicTo(0f, r - c, r - c, 0f, r, 0f)
            close()
        }
        return Outline.Generic(path)
    }

    override fun equals(other: Any?): Boolean = other is SquircleShape && other.radius == radius
    override fun hashCode(): Int = radius.hashCode()
}

fun prismShape(radius: Dp): Shape = SquircleShape(radius)

/** prism_ui 的圆角梯度：4 / 8 / 16 / 20 / 24 / 28 */
val PrismShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
)

enum class PrismColorStyle { Vivid, Tinted, Soft, Monochrome }

/**
 * 移植自 prism_ui/color.dart 的配色思想：
 * - 主色来自种子色，并在深色模式下提升亮度；
 * - 表面使用极低饱和度的“纸面”中性色（Prism 的 paperChroma=1.5，surfaceChroma=3）；
 * - container 比 Material 更克制，避免大面积高饱和色块。
 */
object PrismColors {
    fun scheme(
        seed: Color,
        dark: Boolean,
        style: PrismColorStyle = PrismColorStyle.Vivid,
    ): ColorScheme {
        val seedHsl = ThemeColorGenerator.colorToHsl(seed)
        val h = seedHsl[0]
        val seedSat = seedHsl[1]
        val seedLight = seedHsl[2]

        val styleFactor = when (style) {
            PrismColorStyle.Vivid -> 1f
            PrismColorStyle.Tinted -> 0.80f
            PrismColorStyle.Soft -> 0.58f
            PrismColorStyle.Monochrome -> 0f
        }
        val monochrome = style == PrismColorStyle.Monochrome

        fun c(hue: Float, sat: Float, light: Float, alpha: Float = 1f): Color {
            val wrapped = ((hue % 360f) + 360f) % 360f
            return ThemeColorGenerator.hslToColor(
                h = wrapped,
                s = if (monochrome) 0f else sat.coerceIn(0f, 1f),
                l = light.coerceIn(0f, 1f),
                alpha = alpha,
            )
        }

        val primarySat = max(seedSat, 0.56f) * styleFactor
        val primaryLight = if (dark) 0.74f else seedLight.coerceIn(0.38f, 0.55f)
        val onPrimary = c(h, primarySat * 0.30f, if (dark) 0.13f else 0.985f)
        val primaryContainer = c(h, primarySat * 0.72f, if (dark) 0.26f else 0.90f)
        val onPrimaryContainer = c(h, primarySat * 0.65f, if (dark) 0.90f else 0.20f)

        val neutralSat = if (monochrome) 0f else if (dark) 0.055f else 0.035f
        // FlClash 表面层级：page 94/6、card 98/15、block 94/21、inset 90/27。
        val background = c(h, neutralSat, if (dark) 0.060f else 0.940f)
        val surface = c(h, neutralSat, if (dark) 0.060f else 0.940f)
        val onBackground = c(h, neutralSat * 2.2f, if (dark) 0.93f else 0.14f)
        val onSurface = c(h, neutralSat * 2.2f, if (dark) 0.95f else 0.12f)
        val onSurfaceVariant = c(h, neutralSat * 3.0f, if (dark) 0.72f else 0.40f)

        val secondary = c(h + 12f, primarySat * 0.34f, if (dark) 0.72f else 0.46f)
        val onSecondary = c(h + 12f, 0f, if (dark) 0.14f else 0.985f)
        val secondaryContainer = c(h + 12f, primarySat * 0.28f, if (dark) 0.26f else 0.91f)
        val onSecondaryContainer = c(h + 12f, primarySat * 0.28f, if (dark) 0.90f else 0.20f)

        val tertiary = c(h + 64f, primarySat * 0.50f, if (dark) 0.75f else 0.47f)
        val onTertiary = c(h + 64f, 0f, if (dark) 0.14f else 0.985f)
        val tertiaryContainer = c(h + 64f, primarySat * 0.42f, if (dark) 0.27f else 0.90f)
        val onTertiaryContainer = c(h + 64f, primarySat * 0.38f, if (dark) 0.90f else 0.20f)

        val error = c(6f, if (monochrome) 0f else 0.72f, if (dark) 0.75f else 0.48f)
        val onError = c(6f, 0f, if (dark) 0.14f else 0.985f)
        val errorContainer = c(6f, if (monochrome) 0f else 0.55f, if (dark) 0.28f else 0.90f)
        val onErrorContainer = c(6f, if (monochrome) 0f else 0.45f, if (dark) 0.92f else 0.20f)

        val outline = c(h, neutralSat * 2.5f, if (dark) 0.40f else 0.74f)
        val outlineVariant = c(h, neutralSat * 2.0f, if (dark) 0.23f else 0.87f)

        val scheme = if (dark) {
            darkColorScheme(
                primary = c(h, primarySat, primaryLight),
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                inversePrimary = c(h, primarySat, 0.46f),
                secondary = secondary,
                onSecondary = onSecondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                tertiary = tertiary,
                onTertiary = onTertiary,
                tertiaryContainer = tertiaryContainer,
                onTertiaryContainer = onTertiaryContainer,
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = c(h, neutralSat, 0.16f),
                onSurfaceVariant = onSurfaceVariant,
                surfaceTint = c(h, primarySat, primaryLight),
                inverseSurface = c(h, neutralSat, 0.92f),
                inverseOnSurface = c(h, neutralSat, 0.12f),
                error = error,
                onError = onError,
                errorContainer = errorContainer,
                onErrorContainer = onErrorContainer,
                outline = outline,
                outlineVariant = outlineVariant,
                scrim = Color.Black,
                surfaceBright = c(h, neutralSat, 0.18f),
                surfaceContainer = c(h, neutralSat, 0.15f),
                surfaceContainerHigh = c(h, neutralSat, 0.21f),
                surfaceContainerHighest = c(h, neutralSat, 0.27f),
                surfaceContainerLow = c(h, neutralSat, 0.10f),
                surfaceContainerLowest = c(h, neutralSat, 0.06f),
            )
        } else {
            lightColorScheme(
                primary = c(h, primarySat, primaryLight),
                onPrimary = onPrimary,
                primaryContainer = primaryContainer,
                onPrimaryContainer = onPrimaryContainer,
                inversePrimary = c(h, primarySat, 0.74f),
                secondary = secondary,
                onSecondary = onSecondary,
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = onSecondaryContainer,
                tertiary = tertiary,
                onTertiary = onTertiary,
                tertiaryContainer = tertiaryContainer,
                onTertiaryContainer = onTertiaryContainer,
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = c(h, neutralSat, 0.92f),
                onSurfaceVariant = onSurfaceVariant,
                surfaceTint = c(h, primarySat, primaryLight),
                inverseSurface = c(h, neutralSat, 0.14f),
                inverseOnSurface = c(h, neutralSat, 0.94f),
                error = error,
                onError = onError,
                errorContainer = errorContainer,
                onErrorContainer = onErrorContainer,
                outline = outline,
                outlineVariant = outlineVariant,
                scrim = Color.Black,
                surfaceBright = c(h, neutralSat, 0.980f),
                surfaceContainer = c(h, neutralSat, 0.940f),
                surfaceContainerHigh = c(h, neutralSat, 0.920f),
                surfaceContainerHighest = c(h, neutralSat, 0.900f),
                surfaceContainerLow = c(h, neutralSat, 0.960f),
                surfaceContainerLowest = c(h, neutralSat, 1.0f),
            )
        }
        return scheme
    }
}

/**
 * 移植自 prism_ui/motion.dart 的运动语言：
 * critical damped 的页面弹簧、droplet 弹簧与 emphasized 缓动。
 */
object PrismMotion {
    val EmphasizedEasing = CubicBezierEasing(0.05f, 0.70f, 0.10f, 1.00f)
    val StandardEasing = CubicBezierEasing(0.20f, 0.00f, 0.00f, 1.00f)
    val QuickEasing = CubicBezierEasing(0.30f, 0.80f, 0.40f, 1.00f)

    /** iOS 27 push/pop：临界阻尼 0.3s 的 Compose 等价弹簧。 */
    val PageSpring = spring<Float>(dampingRatio = 1f, stiffness = 520f)
    val PageOffsetSpring = spring<IntOffset>(dampingRatio = 1f, stiffness = 520f)
    val SectionOffsetSpring = spring<IntOffset>(dampingRatio = 1f, stiffness = 650f)

    /** prism_ui dropletSpring: mass 1, stiffness 165, ratio 0.8 */
    val DropletSpring = spring<Float>(dampingRatio = 0.8f, stiffness = 165f)

    /** 控件点击 / 开关切换：轻快、不过冲。 */
    val SnappySpring = spring<Float>(dampingRatio = 0.82f, stiffness = 650f)
    val SoftSpring = spring<Float>(dampingRatio = 0.90f, stiffness = 380f)
    val ContentSizeSpring = spring<androidx.compose.ui.unit.IntSize>(dampingRatio = 0.86f, stiffness = 400f)
}
