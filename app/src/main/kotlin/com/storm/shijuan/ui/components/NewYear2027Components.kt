package com.storm.shijuan.ui.components

import android.content.ContentValues
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.storm.shijuan.R
import com.storm.shijuan.data.core.Summary2026
import java.util.Locale
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor

/** 当前界面是否激活了「欢度 2027！」全局限定背景（用于让外层容器透出壁纸）。 */
val LocalNewYear2027BgActive = staticCompositionLocalOf { false }

private val NewYearCrimson = Color(0xFFC83E37)
private val NewYearGold = Color(0xFFE7C17A)

/**
 * 2027 新年老用户限定全局背景：
 * - 自动根据横竖屏切换 2K 横版/竖版插画
 * - 叠加自适应柔和蒙层，确保浅色与深色模式下所有文字与封面依然清晰锐利
 */
@Composable
fun NewYear2027GlobalBackground(modifier: Modifier = Modifier) {
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val drawableRes = if (isLandscape) {
        R.drawable.bg_new_year_2027_landscape
    } else {
        R.drawable.bg_new_year_2027_portrait
    }
    val bgColor = MaterialTheme.colorScheme.background
    val isDark = bgColor.luminance() < 0.5f
    val scrimAlpha = if (isDark) 0.78f else 0.70f

    Box(modifier = modifier.fillMaxSize()) {
        Image(
            painter = painterResource(id = drawableRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(bgColor.copy(alpha = scrimAlpha)),
        )
    }
}

/** 格式化 2026 阅读简报主文案（供弹窗与纪念贺卡共用）。 */
fun formatNewYear2026SummaryText(summary2026: Summary2026): String =
    if (summary2026.hasReadingData) {
        val hours = String.format(Locale.US, "%.1f", summary2026.totalHours)
        "2026 年你在拾卷共读了 ${summary2026.booksCount} 本书 · $hours 小时"
    } else {
        "岁启新卷，愿 2027 与你共赴下一段好故事"
    }

/**
 * 2027 新年一次性祝福弹窗：
 * - 禁用点击外部与返回键误关，确保用户完整收下祝福
 * - 支持一键保存 1280×960 精装纪念贺卡至相册
 * - 2027 前老用户可直接一键开启「欢度 2027」限定全局背景
 */
@Composable
fun NewYear2027GreetingDialog(
    isVeteran: Boolean,
    summary2026: Summary2026,
    onSaveCard: () -> Unit,
    onEnableBgAndDismiss: () -> Unit,
    onDismissOnly: () -> Unit,
) {
    val summaryLine = formatNewYear2026SummaryText(summary2026)

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            dismissOnClickOutside = false,
            dismissOnBackPress = false,
            usePlatformDefaultWidth = false,
        ),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.90f)
                .widthIn(max = 420.dp),
            shape = RoundedCornerShape(26.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 8.dp,
            shadowElevation = 16.dp,
            border = BorderStroke(1.dp, NewYearGold.copy(alpha = 0.45f)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                // 顶部 16:9 贺岁插画头图 + 柔和渐变 + 节日徽章
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f),
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.bg_new_year_2027_landscape),
                        contentDescription = "2027 新年贺岁插画",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Transparent,
                                        0.52f to Color(0x331B0B0A),
                                        1.0f to Color(0xD91A0908),
                                    ),
                                ),
                            ),
                    )
                    Surface(
                        color = NewYearCrimson.copy(alpha = 0.92f),
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, NewYearGold.copy(alpha = 0.78f)),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(horizontal = 18.dp, vertical = 14.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = NewYearGold,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = "2027 新年快乐",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.6.sp,
                            )
                        }
                    }
                }

                // 正文祝福与 2026 年度简报胶囊
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 22.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "岁启新卷，万事顺遂",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "感谢这一年与拾卷相伴的每一段阅读时光。新的一年，愿好书常在手边，山海皆可平。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        lineHeight = 22.sp,
                    )

                    Spacer(Modifier.height(14.dp))

                    Surface(
                        color = NewYearCrimson.copy(alpha = 0.10f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, NewYearCrimson.copy(alpha = 0.24f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = summaryLine,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }

                    Spacer(Modifier.height(18.dp))

                    // 轻巧保存贺卡按钮
                    OutlinedButton(
                        onClick = onSaveCard,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "保存贺卡",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }

                    Spacer(Modifier.height(10.dp))

                    if (isVeteran) {
                        Button(
                            onClick = onEnableBgAndDismiss,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NewYearCrimson,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "开启「欢度 2027」背景并进入",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        TextButton(
                            onClick = onDismissOnly,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "仅收下祝福",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 13.sp,
                            )
                        }
                    } else {
                        Button(
                            onClick = onDismissOnly,
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NewYearCrimson,
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "收下祝福，开启 2027",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 绘制并保存 1280×960 的 2027 拾卷新年纪念贺卡到相册 `Pictures/Shijuan`。
 */
fun saveNewYear2027Card(context: Context, summary2026: Summary2026): Boolean =
    runCatching {
        val w = 1280
        val h = 960
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        canvas.drawColor(AndroidColor.parseColor("#1D0B0A"))

        val art = BitmapFactory.decodeResource(context.resources, R.drawable.bg_new_year_2027_landscape)
        if (art != null) {
            // Center-crop 插画铺满整张贺卡
            val srcRatio = art.width.toFloat() / art.height.toFloat().coerceAtLeast(1f)
            val dstRatio = w.toFloat() / h.toFloat()
            val srcRect = if (srcRatio > dstRatio) {
                val cropW = (art.height * dstRatio).toInt().coerceAtMost(art.width)
                val left = (art.width - cropW) / 2
                Rect(left, 0, left + cropW, art.height)
            } else {
                val cropH = (art.width / dstRatio).toInt().coerceAtMost(art.height)
                val top = (art.height - cropH) / 2
                Rect(0, top, art.width, top + cropH)
            }
            val dstRect = Rect(0, 0, w, h)
            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(art, srcRect, dstRect, imgPaint)
            art.recycle()
        }

        // 底部暖红深暗渐变遮罩，保证祝福文案高对比度清晰可读
        val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f,
                h * 0.36f,
                0f,
                h.toFloat(),
                intArrayOf(
                    AndroidColor.parseColor("#001B0B0A"),
                    AndroidColor.parseColor("#BB220A09"),
                    AndroidColor.parseColor("#F2170706"),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), scrimPaint)

        // 精致细金边外框
        val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = AndroidColor.parseColor("#B8E7C17A")
        }
        canvas.drawRoundRect(RectF(28f, 28f, w - 28f, h - 28f), 28f, 28f, framePaint)

        // 左下角节日徽章
        val badgeLeft = 72f
        val badgeTop = 588f
        val badgeRect = RectF(badgeLeft, badgeTop, badgeLeft + 258f, badgeTop + 56f)
        val badgeFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#E6C83E37")
        }
        val badgeBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = AndroidColor.parseColor("#FFE7C17A")
        }
        canvas.drawRoundRect(badgeRect, 28f, 28f, badgeFill)
        canvas.drawRoundRect(badgeRect, 28f, 28f, badgeBorder)

        val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 26f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText("2027 新年快乐", badgeRect.centerX(), badgeRect.centerY() + 9f, badgeTextPaint)

        // 主标题
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = 62f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        canvas.drawText("岁启新卷 · 万事顺遂", badgeLeft, 722f, titlePaint)

        // 2026 年度阅读简报
        val summaryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#FFF5E3C2")
            textSize = 32f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL)
        }
        canvas.drawText(formatNewYear2026SummaryText(summary2026), badgeLeft, 786f, summaryPaint)

        // 底部品牌水印
        val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.parseColor("#B8FFFFFF")
            textSize = 24f
        }
        canvas.drawText("拾卷 · Shijuan   2027 岁朝纪念贺卡", badgeLeft, 886f, footerPaint)

        val fileName = "Shijuan_NewYear_2027_${System.currentTimeMillis()}.png"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/Shijuan")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        if (uri == null) {
            bmp.recycle()
            return false
        }
        try {
            resolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 96, out)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            }
        } finally {
            bmp.recycle()
        }
        true
    }.getOrDefault(false)
