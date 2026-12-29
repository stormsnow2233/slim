package com.storm.shijuan.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.storm.shijuan.R
import kotlinx.coroutines.delay
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import com.storm.shijuan.ui.theme.AppThemeStyle
import com.storm.shijuan.ui.theme.LocalAppThemeStyle
import com.storm.shijuan.ui.theme.LocalEinkMode
import com.storm.shijuan.ui.theme.LocalMascotEnabled
import com.storm.shijuan.ui.theme.prismShape

/**
 * 看板娘「SLIM酱」多场景组件集合：
 * 1. [SlimSplashOverlay]      启动页迎宾立绘（呼吸缩放 + 飘浮星点 + 一键跳过）
 * 2. [SlimShelfCompanionCard] 书架页随机表情互动（6 种表情随机出现，点按换表情与台词）
 * 3. [SlimReaderTipOverlay]   阅读页低打扰小提示（2 帧眨眼灯泡 Q 版，自动淡出）
 * 4. [SlimEmptyCompanion]     空状态陪伴动画（2 帧坐书堆抱猫眨眼 Q 版）
 * 5. [SlimLoadingIndicator]   加载动画（4 帧抱书眨眼轻晃 Q 版）
 *
 * 所有组件均自动遵循 [LocalMascotEnabled]（设置开关开启且非墨水屏模式），关闭后优雅退回原生极简样式。
 */

private data class SlimExpressionItem(
    val resId: Int,
    val tag: String,
    val quotes: List<String>,
)

private val SLIM_EXPRESSIONS = listOf(
    SlimExpressionItem(
        resId = R.drawable.slim_expr_0,
        tag = "开心",
        quotes = listOf(
            "呀~♡ 今天也要好好看书哦！",
            "欢迎回来~ 书架都帮你理好啦♡",
        ),
    ),
    SlimExpressionItem(
        resId = R.drawable.slim_expr_1,
        tag = "傲娇",
        quotes = listOf(
            "哼，才不是专门在这里等你打开书架呢！",
            "拖了这么久才来看下一章，真是拿你没办法…",
        ),
    ),
    SlimExpressionItem(
        resId = R.drawable.slim_expr_2,
        tag = "惊喜",
        quotes = listOf(
            "咦！？发现一本超对胃口的新书吗？",
            "哇，今天阅读热情满满呢！",
        ),
    ),
    SlimExpressionItem(
        resId = R.drawable.slim_expr_3,
        tag = "惬意",
        quotes = listOf(
            "…呼~ 抱着小猫陪你一起看书最舒服了",
            "累了就放慢节奏，慢慢翻页就好~",
        ),
    ),
    SlimExpressionItem(
        resId = R.drawable.slim_expr_4,
        tag = "好奇",
        quotes = listOf(
            "嗯？偷偷看看你今天打算翻开哪一本…",
            "下一章的剧情发展，我也有点好奇呢",
        ),
    ),
    SlimExpressionItem(
        resId = R.drawable.slim_expr_5,
        tag = "元气",
        quotes = listOf(
            "太好了！今天也要一起发现更大的世界♡",
            "翻开书页的瞬间，心情都会变好呢！",
        ),
    ),
)

private val SLIM_LOAD_FRAMES = intArrayOf(
    R.drawable.slim_load_0,
    R.drawable.slim_load_1,
    R.drawable.slim_load_2,
    R.drawable.slim_load_3,
)

private val SLIM_EMPTY_FRAMES = intArrayOf(
    R.drawable.slim_empty_0,
    R.drawable.slim_empty_1,
)

private val SLIM_TIP_FRAMES = intArrayOf(
    R.drawable.slim_tip_0,
    R.drawable.slim_tip_1,
)

object SlimMascotTips {
    val readingDiscoveryTips = listOf(
        "小提示：长按正文段落可以复制、划线或生成精美书摘卡片哦",
        "小提示：开启漠北离线语音，锁屏也能流畅听书~",
        "小提示：读完一本书后，可以在右上角菜单记录专属读完日期♡",
        "小提示：字号、行距和页边距都能在阅读菜单里微调到最舒服的比例",
        "小提示：遇到章节加载慢或断更，点「换源」就能一键无缝续读",
    )

    fun eyeCareTip(minutes: Int): String =
        "已经连续阅读 $minutes 分钟啦，抬头远眺 20 秒歇歇眼睛吧♡"

    fun lateNightTip(): String =
        "夜深啦，记得调低屏幕亮度，看完这一章就早点休息哦~"

    fun chapterMilestoneTip(chaptersRead: Int): String =
        "一口气连读 $chaptersRead 章啦！SLIM酱为你点个赞✨"

    const val EASTER_EGG_LAUNCH_INTERVAL = 10

    fun isEasterEggLaunch(launchCount: Int): Boolean =
        launchCount > 0 && launchCount % EASTER_EGG_LAUNCH_INTERVAL == 0

    fun easterEggGreeting(launchCount: Int): String {
        val lines = listOf(
            "第 $launchCount 次启动！今天也要「以下犯上」，把书单全刷爆！",
            "哼哼，已经第 $launchCount 次见面了呢——看我以下犯上！",
            "第 $launchCount 次打开拾卷，这波自信拉满，继续冲下一章！",
            "都第 $launchCount 次启动啦，书荒？不存在的，全场看我发挥！",
        )
        val idx = ((launchCount / EASTER_EGG_LAUNCH_INTERVAL) - 1).coerceAtLeast(0) % lines.size
        return lines[idx]
    }

    const val NEW_YEAR_2027_SPLASH_SUBTITLE = "2027 新年快乐 · 岁启新卷"

    val newYear2027ShelfQuotes = listOf(
        "2027 新年快乐！岁启新卷，今年也一起看更多好书吧♡",
        "新年第一页已经翻开啦✨ 愿你 2027 万事顺遂、书荒退散！",
        "跨年快乐~ SLIM酱已经帮你把 2027 的书架收拾得漂漂亮亮啦♡",
        "新岁平安喜乐！累了就窝在被窝里，陪我一起读几章好故事吧~",
    )

    fun splashGreeting(nowMs: Long = System.currentTimeMillis()): String =
        if (com.storm.shijuan.data.core.NewYear2027Manager.isHolidayWindow(nowMs)) {
            NEW_YEAR_2027_SPLASH_SUBTITLE
        } else {
            timeGreeting()
        }

    fun timeGreeting(): String {
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 5..10 -> "早安~ 欢迎回来，今天也要好好看书哦♡"
            in 11..13 -> "午间小憩，顺手翻几页喜欢的书吧♡"
            in 14..17 -> "下午好~ 和我一起发现更大的世界吧♡"
            in 18..22 -> "晚上好~ 欢迎回到属于你的静谧书房♡"
            else -> "夜深了，SLIM酱陪你再读一会儿吧♡"
        }
    }
}

/* ────────────────────── 1. 启动页迎宾立绘 ────────────────────── */

@Composable
fun SlimSplashOverlay(
    visible: Boolean,
    onDismiss: () -> Unit,
    easterEgg: Boolean = false,
    launchCount: Int = 0,
) {
    val mascotEnabled = LocalMascotEnabled.current
    if (!mascotEnabled) return

    // 常规 1.35 秒轻盈退场；每 10 次启动的隐藏彩蛋停留 2.1 秒以便欣赏，随时点击可立即跳过
    LaunchedEffect(visible, easterEgg) {
        if (visible) {
            delay(if (easterEgg) 2100L else 1350L)
            onDismiss()
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(340, easing = FastOutSlowInEasing)) +
            scaleOut(targetScale = 1.04f, animationSpec = tween(340, easing = FastOutSlowInEasing)),
        modifier = Modifier.fillMaxSize(),
    ) {
        var entered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered = true }

        val heroScale by animateFloatAsState(
            targetValue = if (entered) 1.0f else if (easterEgg) 1.10f else 1.06f,
            animationSpec = tween(if (easterEgg) 900 else 1200, easing = FastOutSlowInEasing),
            label = "splash-hero-scale",
        )
        val greeting = remember(easterEgg, launchCount) {
            if (easterEgg && launchCount > 0) {
                SlimMascotTips.easterEggGreeting(launchCount)
            } else {
                SlimMascotTips.splashGreeting()
            }
        }
        val badgeText = remember(easterEgg, launchCount) {
            if (easterEgg) {
                if (launchCount > 0) "✨ 隐藏彩蛋 · 第 $launchCount 次启动" else "✨ SLIM酱 · 隐藏彩蛋"
            } else {
                "SLIM酱 · 专属阅读伙伴"
            }
        }
        val splashDrawable = if (easterEgg) R.drawable.slim_splash_easter else R.drawable.slim_splash_welcome
        val inf = rememberInfiniteTransition(label = "splash-sparkles")
        val phase by inf.animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(if (easterEgg) 2600 else 3600, easing = LinearEasing)),
            label = "splash-phase",
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xFFEBE7FA), Color(0xFFCBC3F0), Color(0xFF7B73BA)),
                    ),
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        ) {
            Image(
                painter = painterResource(id = splashDrawable),
                contentDescription = if (easterEgg) "SLIM酱隐藏彩蛋迎宾" else "SLIM酱迎宾",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = heroScale
                        scaleY = heroScale
                    },
            )

            // 飘浮淡紫光尘粒子（彩蛋模式下增加微金星光层次）
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val seeds = arrayOf(
                    floatArrayOf(0.16f, 0.24f, 5f, 0f),
                    floatArrayOf(0.84f, 0.20f, 6.5f, 1.4f),
                    floatArrayOf(0.22f, 0.56f, 4.5f, 2.7f),
                    floatArrayOf(0.79f, 0.48f, 5.5f, 3.9f),
                    floatArrayOf(0.50f, 0.14f, 4f, 5.1f),
                    floatArrayOf(0.32f, 0.72f, 5f, 0.8f),
                    floatArrayOf(0.70f, 0.68f, 4.5f, 2.1f),
                )
                for ((i, s) in seeds.withIndex()) {
                    val driftY = sin(phase + s[3]) * 14f
                    val alpha = (0.35f + 0.45f * ((sin(phase * 1.3f + s[3]) + 1f) * 0.5f))
                    val tint = if (easterEgg && i % 2 == 0) Color(0xFFFFF0C2) else Color.White
                    drawCircle(
                        color = tint.copy(alpha = alpha),
                        radius = s[2] * density,
                        center = Offset(w * s[0], h * s[1] + driftY),
                    )
                }
            }

            // 底部渐变遮罩，确保品牌标题清晰可读
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                Color(0xAA251F47),
                                Color(0xEE1A1536),
                            ),
                        ),
                    ),
            )

            // 右上角轻巧跳过提示
            Surface(
                color = Color(0x551B1638),
                shape = RoundedCornerShape(999.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(top = 14.dp, end = 18.dp),
            ) {
                Text(
                    text = "跳过",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                )
            }

            // 底部迎宾文案与拾卷标识
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 28.dp, vertical = 34.dp),
            ) {
                Surface(
                    color = if (easterEgg) Color(0x33D8B8FF) else Color.White.copy(alpha = 0.16f),
                    shape = RoundedCornerShape(999.dp),
                    modifier = Modifier.border(
                        width = if (easterEgg) 1.dp else 0.8.dp,
                        color = if (easterEgg) Color(0xAAFFE6A8) else Color.White.copy(alpha = 0.28f),
                        shape = RoundedCornerShape(999.dp),
                    ),
                ) {
                    Text(
                        text = badgeText,
                        color = Color.White.copy(alpha = 0.96f),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "拾卷",
                    color = Color.White,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = greeting,
                    color = Color.White.copy(alpha = 0.88f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Normal,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/* ────────────────────── 2. 书架页随机表情互动卡 ────────────────────── */

@Composable
fun SlimShelfCompanionCard(
    totalBookCount: Int,
    modifier: Modifier = Modifier,
) {
    if (!LocalMascotEnabled.current) return
    val ctx = LocalContext.current
    val isPrism = LocalAppThemeStyle.current == AppThemeStyle.Prism && !LocalEinkMode.current

    val isHoliday2027 = remember { com.storm.shijuan.data.core.NewYear2027Manager.isHolidayWindow() }
    var exprIndex by remember { mutableIntStateOf(Random.nextInt(SLIM_EXPRESSIONS.size)) }
    var quotePick by remember {
        mutableIntStateOf(
            Random.nextInt(
                if (isHoliday2027) SlimMascotTips.newYear2027ShelfQuotes.size else 2,
            ),
        )
    }
    var tapPulse by remember { mutableIntStateOf(0) }

    val item = SLIM_EXPRESSIONS[exprIndex]
    val quote = remember(exprIndex, quotePick, totalBookCount, isHoliday2027) {
        if (isHoliday2027) {
            SlimMascotTips.newYear2027ShelfQuotes[quotePick % SlimMascotTips.newYear2027ShelfQuotes.size]
        } else if (totalBookCount == 0 && tapPulse == 0) {
            "书架还是空空的呀，快点挑一本好书进来吧♡"
        } else {
            item.quotes[quotePick % item.quotes.size]
        }
    }

    val inf = rememberInfiniteTransition(label = "shelf-mascot-breath")
    val breathY by inf.animateFloat(
        initialValue = 0f,
        targetValue = -3.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "shelf-breath-y",
    )

    val cardShape = if (isPrism) prismShape(18.dp) else RoundedCornerShape(16.dp)
    val accentBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)

    SurfaceCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 6.dp),
        shape = cardShape,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable {
                    HapticUtil.tick(ctx)
                    val next = (exprIndex + 1 + Random.nextInt(SLIM_EXPRESSIONS.size - 1)) % SLIM_EXPRESSIONS.size
                    exprIndex = next
                    quotePick = if (isHoliday2027) {
                        (quotePick + 1) % SlimMascotTips.newYear2027ShelfQuotes.size
                    } else {
                        Random.nextInt(SLIM_EXPRESSIONS[next].quotes.size)
                    }
                    tapPulse++
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(accentBg)
                    .border(1.2.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f), CircleShape),
                contentAlignment = Alignment.BottomCenter,
            ) {
                AnimatedContent(
                    targetState = exprIndex,
                    transitionSpec = {
                        (fadeIn(tween(220)) + scaleIn(
                            initialScale = 0.84f,
                            animationSpec = spring(dampingRatio = 0.62f, stiffness = 420f),
                        )) togetherWith (fadeOut(tween(140)) + scaleOut(targetScale = 0.92f))
                    },
                    label = "shelf-expr-switch",
                ) { idx ->
                    Image(
                        painter = painterResource(id = SLIM_EXPRESSIONS[idx].resId),
                        contentDescription = "SLIM酱 ${SLIM_EXPRESSIONS[idx].tag}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(52.dp)
                            .graphicsLayer { translationY = breathY },
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "SLIM酱",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            text = item.tag,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "点我互动",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    )
                }
                Spacer(Modifier.height(3.dp))
                AnimatedContent(
                    targetState = quote,
                    transitionSpec = {
                        (fadeIn(tween(200)) + slideInVertically { it / 3 }) togetherWith
                            (fadeOut(tween(120)) + slideOutVertically { -it / 3 })
                    },
                    label = "shelf-quote-switch",
                ) { text ->
                    Text(
                        text = text,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/* ────────────────────── 3. 加载动画：抱着一本书等待加载 ────────────────────── */

@Composable
fun SlimLoadingIndicator(
    message: String = "正在翻找书页…",
    size: Dp = 96.dp,
    tint: Color = MaterialTheme.colorScheme.primary,
    textColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier: Modifier = Modifier,
) {
    if (!LocalMascotEnabled.current) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                strokeWidth = 2.4.dp,
                color = tint,
            )
            if (message.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(message, fontSize = 12.sp, color = textColor)
            }
        }
        return
    }

    // 自然眨眼+轻晃帧序列：睁眼 -> 半闭 -> 闭眼笑 -> 半闭 -> 亮眼星光
    var step by remember { mutableIntStateOf(0) }
    var dotStep by remember { mutableIntStateOf(0) }
    val frameOrder = remember { intArrayOf(0, 1, 2, 1, 3) }
    val frameDurations = remember { longArrayOf(650L, 110L, 420L, 110L, 620L) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(frameDurations[step])
            step = (step + 1) % frameOrder.size
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(420L)
            dotStep = (dotStep + 1) % 4
        }
    }

    val inf = rememberInfiniteTransition(label = "slim-load-motion")
    val bobY by inf.animateFloat(
        initialValue = 0f,
        targetValue = -6f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "slim-load-bob",
    )
    val swayDeg by inf.animateFloat(
        initialValue = -2.4f,
        targetValue = 2.4f,
        animationSpec = infiniteRepeatable(
            animation = tween(1600, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "slim-load-sway",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            contentAlignment = Alignment.BottomCenter,
            modifier = Modifier.size(size + 10.dp),
        ) {
            // 随跳动缩放的柔和地影
            val shadowScale = 1f + (bobY / 26f)
            Box(
                modifier = Modifier
                    .padding(bottom = 2.dp)
                    .width(size * 0.48f)
                    .height(8.dp)
                    .graphicsLayer {
                        scaleX = shadowScale.coerceIn(0.75f, 1.05f)
                        alpha = (0.18f * shadowScale).coerceIn(0.08f, 0.22f)
                    }
                    .clip(CircleShape)
                    .background(tint),
            )
            Image(
                painter = painterResource(id = SLIM_LOAD_FRAMES[frameOrder[step]]),
                contentDescription = "SLIM酱抱着书等待加载",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .size(size)
                    .graphicsLayer {
                        translationY = bobY * density
                        rotationZ = swayDeg
                    },
            )
        }
        if (message.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            val cleanBase = message.trimEnd('.', '…')
            val dots = ".".repeat(dotStep)
            Text(
                text = "$cleanBase$dots",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = textColor,
            )
        }
    }
}

/* ────────────────────── 4. 空状态陪伴 Q 版动画 ────────────────────── */

@Composable
fun SlimEmptyCompanion(
    size: Dp = 132.dp,
    modifier: Modifier = Modifier,
) {
    var frameIdx by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(if (frameIdx == 0) 2400L else 680L)
            frameIdx = 1 - frameIdx
        }
    }

    val inf = rememberInfiniteTransition(label = "slim-empty-float")
    val floatY by inf.animateFloat(
        initialValue = 0f,
        targetValue = -4.5f,
        animationSpec = infiniteRepeatable(
            animation = tween(1900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "slim-empty-y",
    )

    Box(
        contentAlignment = Alignment.BottomCenter,
        modifier = modifier.size(size + 8.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(bottom = 2.dp)
                .width(size * 0.56f)
                .height(9.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
        )
        Image(
            painter = painterResource(id = SLIM_EMPTY_FRAMES[frameIdx]),
            contentDescription = "SLIM酱陪伴等待",
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    translationY = floatY * density
                },
        )
    }
}

/* ────────────────────── 5. 阅读页低打扰小提示浮层 ────────────────────── */

@Composable
fun SlimReaderTipOverlay(
    visible: Boolean,
    text: String,
    onDismiss: () -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    if (!LocalMascotEnabled.current) return

    var frameIdx by remember { mutableIntStateOf(0) }
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        while (true) {
            delay(if (frameIdx == 0) 1100L else 550L)
            frameIdx = 1 - frameIdx
        }
    }

    AnimatedVisibility(
        visible = visible && text.isNotBlank(),
        enter = fadeIn(tween(260)) + slideInVertically(
            initialOffsetY = { it / 2 },
            animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = 360f),
        ),
        exit = fadeOut(tween(240)) + slideOutVertically(
            targetOffsetY = { it / 2 },
            animationSpec = tween(240),
        ),
        modifier = modifier,
    ) {
        Surface(
            color = containerColor,
            shape = RoundedCornerShape(20.dp),
            shadowElevation = 6.dp,
            modifier = Modifier
                .padding(horizontal = 20.dp)
                .border(
                    width = 1.dp,
                    color = accentColor.copy(alpha = 0.24f),
                    shape = RoundedCornerShape(20.dp),
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismiss,
                ),
        ) {
            Row(
                modifier = Modifier.padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(id = SLIM_TIP_FRAMES[frameIdx]),
                    contentDescription = "SLIM酱阅读提示",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(46.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = "SLIM酱提醒",
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = accentColor,
                    )
                    Spacer(Modifier.height(1.dp))
                    Text(
                        text = text,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = contentColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
