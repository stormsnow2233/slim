package com.storm.shijuan.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.drawable.GradientDrawable
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.Scroller
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** 统一分页控制句柄：兼容 HorizontalPager 与仿真翻书 CurlView */
interface ReaderPagerHandle {
    val isScrollInProgress: Boolean
    val settledPage: Int
    suspend fun scrollToPage(page: Int)
    suspend fun animateScrollToPage(page: Int)
}

class PagerStateHandle(private val state: PagerState) : ReaderPagerHandle {
    override val isScrollInProgress: Boolean get() = state.isScrollInProgress
    override val settledPage: Int get() = state.settledPage
    override suspend fun scrollToPage(page: Int) {
        state.scrollToPage(page)
    }
    override suspend fun animateScrollToPage(page: Int) {
        state.animateScrollToPage(page)
    }
}

/**
 * 真实贝塞尔曲线仿真翻书视图（无透字、带纸张背面折页、书脊阴影与跟手物理卷页）。
 * 通过 [pageBitmapProvider] 按需渲染当前页与目标页位图，拖拽期间零额外排版开销。
 */
class BookCurlView(context: Context) : View(context) {

    var totalPages: Int = 1
        set(value) {
            val next = value.coerceAtLeast(1)
            if (field == next) return
            field = next
            if (currentPage >= field) currentPage = field - 1
            invalidatePageCache()
            invalidate()
        }

    var hasNextChapterPlaceholder: Boolean = false
    var curlEnabled: Boolean = true
    var currentPage: Int = 0
        private set

    var bgColorInt: Int = android.graphics.Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            isDarkPaper = Color(value).luminance() < 0.35f
            invalidatePageCache()
            invalidate()
        }

    private var isDarkPaper: Boolean = false

    var pageBitmapProvider: ((pageIndex: Int, width: Int, height: Int) -> Bitmap?)? = null
    var onPageSettled: ((Int) -> Unit)? = null
    var onNextChapterRequested: (() -> Unit)? = null
    var onPrevChapterRequested: (() -> Unit)? = null
    var onCenterTap: (() -> Unit)? = null
    var onMiddleTap: ((pageIndex: Int, normY: Float) -> Boolean)? = null
    var onSingleTapIntercept: ((pageIndex: Int, x: Float, y: Float) -> Boolean)? = null
    var onDoubleTap: (() -> Unit)? = null
    var onLongPress: ((pageIndex: Int, x: Float, y: Float) -> Unit)? = null

    private var viewW = 0
    private var viewH = 0

    // 缓存当前页与目标页 Bitmap
    private var cachedCurIdx = -1
    private var cachedCurBmp: Bitmap? = null
    private var cachedNextIdx = -1
    private var cachedNextBmp: Bitmap? = null

    // 翻页动画与触摸状态
    private enum class DragDir { NONE, NEXT, PREV }
    private var dragDir = DragDir.NONE
    private var isDragging = false
    private var isAnimating = false
    private var pendingCommit = false
    private var pendingTargetPage = 0

    private val touchPt = PointF()
    private val startPt = PointF()
    private val cornerPt = PointF()

    // 贝塞尔几何控制点
    private val bezierStart1 = PointF()
    private val bezierControl1 = PointF()
    private val bezierVertex1 = PointF()
    private val bezierEnd1 = PointF()

    private val bezierStart2 = PointF()
    private val bezierControl2 = PointF()
    private val bezierVertex2 = PointF()
    private val bezierEnd2 = PointF()

    private var middleX = 0f
    private var middleY = 0f
    private var degrees = 0f
    private var touchToCornerDis = 0f

    private val pathA = Path()
    private val pathB = Path()
    private val pathC = Path()

    private val matrixMirror = Matrix()
    private val backPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { alpha = 52 }
    private val paperBackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val creasePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val scroller = Scroller(context, DecelerateInterpolator(1.4f))
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocityTracker: VelocityTracker? = null
    private var lastTapTimeMs = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var pendingSingleTap: Runnable? = null
    private var pendingLongPress: Runnable? = null
    private var longPressTriggered = false

    private fun cancelPendingLongPress() {
        pendingLongPress?.let { removeCallbacks(it) }
        pendingLongPress = null
    }

    private val shadowDrawableRight = GradientDrawable(
        GradientDrawable.Orientation.LEFT_RIGHT,
        intArrayOf(0x55000000, 0x00000000),
    )
    private val shadowDrawableLeft = GradientDrawable(
        GradientDrawable.Orientation.RIGHT_LEFT,
        intArrayOf(0x55000000, 0x00000000),
    )

    val pagerHandle: ReaderPagerHandle = object : ReaderPagerHandle {
        override val isScrollInProgress: Boolean
            get() = isDragging || isAnimating
        override val settledPage: Int
            get() = currentPage

        override suspend fun scrollToPage(page: Int) {
            jumpToPage(page)
        }

        override suspend fun animateScrollToPage(page: Int) {
            animateToPage(page)
        }
    }

    fun invalidatePageCache() {
        cachedCurIdx = -1
        cachedCurBmp = null
        cachedNextIdx = -1
        cachedNextBmp = null
    }

    override fun onDetachedFromWindow() {
        pendingSingleTap?.let { removeCallbacks(it) }
        pendingSingleTap = null
        cancelPendingLongPress()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }

    fun jumpToPage(page: Int) {
        val target = page.coerceIn(0, totalPages - 1)
        if (!scroller.isFinished) scroller.abortAnimation()
        isDragging = false
        isAnimating = false
        dragDir = DragDir.NONE
        if (currentPage != target) {
            currentPage = target
            invalidatePageCache()
            onPageSettled?.invoke(target)
        }
        invalidate()
    }

    fun animateToPage(page: Int) {
        val maxPage = if (hasNextChapterPlaceholder) totalPages else totalPages - 1
        val target = page.coerceIn(0, maxPage)
        if (target == currentPage && !isAnimating) return
        if (viewW <= 0 || viewH <= 0) {
            if (target >= totalPages && hasNextChapterPlaceholder) {
                onNextChapterRequested?.invoke()
            } else {
                jumpToPage(target)
            }
            return
        }
        if (!scroller.isFinished) scroller.abortAnimation()
        isDragging = false
        if (target > currentPage) {
            dragDir = DragDir.NEXT
            pendingTargetPage = target
            pendingCommit = true
            cornerPt.set(viewW.toFloat(), viewH.toFloat())
            touchPt.set(viewW - 40f, viewH - 40f)
            startAnimTo(-viewW * 0.9f, viewH.toFloat(), 360)
        } else {
            dragDir = DragDir.PREV
            pendingTargetPage = target
            pendingCommit = true
            cornerPt.set(viewW.toFloat(), viewH.toFloat())
            touchPt.set(-viewW * 0.65f, viewH * 0.85f)
            startAnimTo(viewW.toFloat(), viewH.toFloat(), 340)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        viewW = w
        viewH = h
        invalidatePageCache()
    }

    private fun getBitmapFor(idx: Int): Bitmap? {
        if (viewW <= 0 || viewH <= 0) return null
        if (idx == cachedCurIdx && cachedCurBmp != null) return cachedCurBmp
        if (idx == cachedNextIdx && cachedNextBmp != null) return cachedNextBmp
        val bmp = pageBitmapProvider?.invoke(idx, viewW, viewH) ?: return null
        if (idx == currentPage) {
            cachedCurIdx = idx
            cachedCurBmp = bmp
        } else {
            cachedNextIdx = idx
            cachedNextBmp = bmp
        }
        return bmp
    }

    private fun performSingleTap(x: Float, y: Float) {
        if (viewW <= 0 || viewH <= 0) return
        if (onSingleTapIntercept?.invoke(currentPage, x, y) == true) return
        when {
            x < viewW * 0.30f -> {
                when {
                    currentPage > 0 -> animateToPage(currentPage - 1)
                    onPrevChapterRequested != null -> onPrevChapterRequested?.invoke()
                    else -> onCenterTap?.invoke()
                }
            }
            x > viewW * 0.70f -> {
                val maxPage = if (hasNextChapterPlaceholder) totalPages else totalPages - 1
                if (currentPage < maxPage) animateToPage(currentPage + 1)
                else onCenterTap?.invoke()
            }
            else -> {
                val normY = (y / viewH.toFloat()).coerceIn(0f, 1f)
                val handled = onMiddleTap?.invoke(currentPage, normY) == true
                if (!handled) onCenterTap?.invoke()
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (viewW <= 0 || viewH <= 0 || !curlEnabled) return false
        if (event.pointerCount >= 2 || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            pendingSingleTap?.let { removeCallbacks(it) }
            pendingSingleTap = null
            cancelPendingLongPress()
            if (isDragging) {
                isDragging = false
                dragDir = DragDir.NONE
                invalidate()
            }
            parent?.requestDisallowInterceptTouchEvent(false)
            return false
        }
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) {
                    scroller.abortAnimation()
                    finishAnimation()
                }
                startPt.set(event.x, event.y)
                touchPt.set(event.x, event.y)
                isDragging = false
                dragDir = DragDir.NONE
                longPressTriggered = false
                cancelPendingLongPress()
                if (onLongPress != null) {
                    val lp = Runnable {
                        pendingLongPress = null
                        if (!isDragging && !isAnimating) {
                            longPressTriggered = true
                            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            onLongPress?.invoke(currentPage, startPt.x, startPt.y)
                        }
                    }
                    pendingLongPress = lp
                    postDelayed(lp, ViewConfiguration.getLongPressTimeout().toLong())
                }
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - startPt.x
                val dy = event.y - startPt.y
                if (!isDragging && hypot(dx, dy) > touchSlop) {
                    pendingSingleTap?.let { removeCallbacks(it) }
                    pendingSingleTap = null
                    cancelPendingLongPress()
                    if (longPressTriggered) return true
                    if (dx < 0f) {
                        val maxPage = if (hasNextChapterPlaceholder) totalPages else totalPages - 1
                        if (currentPage < maxPage) {
                            dragDir = DragDir.NEXT
                            pendingTargetPage = currentPage + 1
                            isDragging = true
                            val cy = if (startPt.y < viewH * 0.45f) 0f else viewH.toFloat()
                            cornerPt.set(viewW.toFloat(), cy)
                        }
                    } else if (dx > 0f && currentPage > 0) {
                        dragDir = DragDir.PREV
                        pendingTargetPage = currentPage - 1
                        isDragging = true
                        cornerPt.set(viewW.toFloat(), viewH.toFloat())
                    }
                }
                if (isDragging) {
                    if (dragDir == DragDir.NEXT) {
                        touchPt.set(
                            event.x.coerceIn(-viewW * 0.8f, viewW - 2f),
                            clampTouchY(event.y),
                        )
                    } else if (dragDir == DragDir.PREV) {
                        val mappedX = (event.x * 1.45f - viewW * 0.65f).coerceIn(-viewW * 0.8f, viewW.toFloat())
                        touchPt.set(mappedX, (viewH - 32f).coerceAtLeast(10f))
                    }
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                cancelPendingLongPress()
                parent?.requestDisallowInterceptTouchEvent(false)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                velocityTracker?.recycle()
                velocityTracker = null

                if (longPressTriggered) {
                    longPressTriggered = false
                    return true
                }

                if (isDragging) {
                    isDragging = false
                    if (dragDir == DragDir.NEXT) {
                        val commit = vx < -600f || touchPt.x < viewW * 0.72f
                        pendingCommit = commit
                        val endX = if (commit) -viewW * 0.9f else viewW.toFloat()
                        startAnimTo(endX, cornerPt.y, 280)
                    } else if (dragDir == DragDir.PREV) {
                        val commit = vx > 600f || event.x > viewW * 0.25f
                        pendingCommit = commit
                        val endX = if (commit) viewW.toFloat() else -viewW * 0.9f
                        startAnimTo(endX, cornerPt.y, 280)
                    }
                } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                    val x = event.x
                    val y = event.y
                    val dbl = onDoubleTap
                    if (dbl != null) {
                        val now = android.os.SystemClock.uptimeMillis()
                        if (now - lastTapTimeMs < 260L && hypot(x - lastTapX, y - lastTapY) < touchSlop * 4f) {
                            pendingSingleTap?.let { removeCallbacks(it) }
                            pendingSingleTap = null
                            lastTapTimeMs = 0L
                            dbl.invoke()
                        } else {
                            lastTapTimeMs = now
                            lastTapX = x
                            lastTapY = y
                            pendingSingleTap?.let { removeCallbacks(it) }
                            val r = Runnable {
                                pendingSingleTap = null
                                performSingleTap(x, y)
                            }
                            pendingSingleTap = r
                            postDelayed(r, 240L)
                        }
                    } else {
                        performSingleTap(x, y)
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun clampTouchY(y: Float): Float {
        val cy = cornerPt.y
        return if (abs(y - cy) < 12f) {
            if (cy <= 1f) 12f else cy - 12f
        } else {
            y.coerceIn(12f, (viewH - 12f).coerceAtLeast(12f))
        }
    }

    private fun startAnimTo(endX: Float, endY: Float, durationMs: Int) {
        isAnimating = true
        val sx = touchPt.x.toInt()
        val sy = touchPt.y.toInt()
        scroller.startScroll(sx, sy, (endX - sx).toInt(), (endY - sy).toInt(), durationMs)
        postInvalidateOnAnimation()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            touchPt.set(scroller.currX.toFloat(), scroller.currY.toFloat())
            postInvalidateOnAnimation()
        } else if (isAnimating) {
            finishAnimation()
        }
    }

    private fun finishAnimation() {
        isAnimating = false
        val dir = dragDir
        val commit = pendingCommit
        val target = pendingTargetPage
        dragDir = DragDir.NONE
        pendingCommit = false
        if (commit && dir != DragDir.NONE) {
            if (target >= totalPages && hasNextChapterPlaceholder) {
                onNextChapterRequested?.invoke()
            } else {
                currentPage = target.coerceIn(0, totalPages - 1)
                invalidatePageCache()
                onPageSettled?.invoke(currentPage)
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (viewW <= 0 || viewH <= 0) return
        canvas.drawColor(bgColorInt)

        if ((!isDragging && !isAnimating) || dragDir == DragDir.NONE) {
            getBitmapFor(currentPage)?.let { canvas.drawBitmap(it, 0f, 0f, null) }
            return
        }

        // PREV 时，上一页作为前景页从左向右回卷覆盖当前页
        val frontIdx = if (dragDir == DragDir.NEXT) currentPage else pendingTargetPage
        val backIdx = if (dragDir == DragDir.NEXT) pendingTargetPage else currentPage
        val frontBmp = getBitmapFor(frontIdx)
        val backBmp = getBitmapFor(backIdx)

        calcBezierPoints()
        buildPaths()

        // 1. 先画下层露出的页面 (B) + 折痕阴影
        drawNextPageAreaAndShadow(canvas, backBmp)

        // 2. 再画上层未翻起的页面 (A)
        drawCurrentPageArea(canvas, frontBmp)

        // 3. 最后画翻起页的背面折角 (C) + 背面高光
        drawCurrentBackArea(canvas, frontBmp)
    }

    private fun calcBezierPoints() {
        val w = viewW.toFloat()
        val h = viewH.toFloat()
        val cx = cornerPt.x
        val cy = cornerPt.y

        middleX = (touchPt.x + cx) * 0.5f
        middleY = (touchPt.y + cy) * 0.5f

        val dx = cx - middleX
        val dy = cy - middleY
        val safeDx = if (abs(dx) < 1f) 1f else dx
        val safeDy = if (abs(dy) < 1f) 1f else dy

        bezierControl1.set(middleX - dy * dy / safeDx, cy)
        bezierControl2.set(cx, middleY - dx * dx / safeDy)

        // 防止折角越过左书脊
        if (bezierControl1.x < 0f) {
            val w0 = w - bezierControl1.x
            val w1 = abs(cx - touchPt.x)
            val w2 = w * w1 / max(w0, 1f)
            val h1 = abs(cy - touchPt.y)
            val h2 = w2 * h1 / max(w1, 1f)
            touchPt.x = (cx - w2).coerceAtLeast(-w * 0.9f)
            touchPt.y = if (cy <= 1f) h2 else (cy - h2)

            middleX = (touchPt.x + cx) * 0.5f
            middleY = (touchPt.y + cy) * 0.5f
            val ndx = cx - middleX
            val ndy = cy - middleY
            val nSafeDx = if (abs(ndx) < 1f) 1f else ndx
            val nSafeDy = if (abs(ndy) < 1f) 1f else ndy
            bezierControl1.set(middleX - ndy * ndy / nSafeDx, cy)
            bezierControl2.set(cx, middleY - ndx * ndx / nSafeDy)
        }

        bezierStart1.set(bezierControl1.x - (cx - bezierControl1.x) * 0.5f, cy)
        bezierStart2.set(cx, bezierControl2.y - (cy - bezierControl2.y) * 0.5f)

        touchToCornerDis = hypot(touchPt.x - cx, touchPt.y - cy)
        degrees = Math.toDegrees(atan2((bezierControl1.x - cx).toDouble(), (cy - bezierControl2.y).toDouble())).toFloat()

        bezierEnd1.set(
            getCrossX(touchPt, bezierControl1, bezierStart1, bezierStart2),
            getCrossY(touchPt, bezierControl1, bezierStart1, bezierStart2),
        )
        bezierEnd2.set(
            getCrossX(touchPt, bezierControl2, bezierStart1, bezierStart2),
            getCrossY(touchPt, bezierControl2, bezierStart1, bezierStart2),
        )

        bezierVertex1.set(
            (bezierStart1.x + 2f * bezierControl1.x + bezierEnd1.x) * 0.25f,
            (2f * bezierControl1.y + bezierStart1.y + bezierEnd1.y) * 0.25f,
        )
        bezierVertex2.set(
            (bezierStart2.x + 2f * bezierControl2.x + bezierEnd2.x) * 0.25f,
            (2f * bezierControl2.y + bezierStart2.y + bezierEnd2.y) * 0.25f,
        )
    }

    private fun getCrossX(p1: PointF, p2: PointF, p3: PointF, p4: PointF): Float {
        val k1 = (p2.y - p1.y) / (if (abs(p2.x - p1.x) < 0.5f) 0.5f else (p2.x - p1.x))
        val b1 = p1.y - k1 * p1.x
        val k2 = (p4.y - p3.y) / (if (abs(p4.x - p3.x) < 0.5f) 0.5f else (p4.x - p3.x))
        val b2 = p3.y - k2 * p3.x
        val dk = k1 - k2
        return if (abs(dk) < 0.001f) p2.x else (b2 - b1) / dk
    }

    private fun getCrossY(p1: PointF, p2: PointF, p3: PointF, p4: PointF): Float {
        val k1 = (p2.y - p1.y) / (if (abs(p2.x - p1.x) < 0.5f) 0.5f else (p2.x - p1.x))
        val b1 = p1.y - k1 * p1.x
        val x = getCrossX(p1, p2, p3, p4)
        return k1 * x + b1
    }

    private fun buildPaths() {
        val w = viewW.toFloat()
        val h = viewH.toFloat()
        val cx = cornerPt.x
        val cy = cornerPt.y

        pathA.reset()
        pathA.moveTo(bezierStart1.x, bezierStart1.y)
        pathA.quadTo(bezierControl1.x, bezierControl1.y, bezierEnd1.x, bezierEnd1.y)
        pathA.lineTo(touchPt.x, touchPt.y)
        pathA.lineTo(bezierEnd2.x, bezierEnd2.y)
        pathA.quadTo(bezierControl2.x, bezierControl2.y, bezierStart2.x, bezierStart2.y)
        pathA.lineTo(cx, cy)
        pathA.close()

        pathB.reset()
        pathB.addRect(0f, 0f, w, h, Path.Direction.CW)
        pathB.op(pathA, Path.Op.DIFFERENCE)

        pathC.reset()
        pathC.moveTo(bezierVertex1.x, bezierVertex1.y)
        pathC.lineTo(bezierVertex2.x, bezierVertex2.y)
        pathC.lineTo(bezierEnd2.x, bezierEnd2.y)
        pathC.lineTo(touchPt.x, touchPt.y)
        pathC.lineTo(bezierEnd1.x, bezierEnd1.y)
        pathC.close()
    }

    private fun drawCurrentPageArea(canvas: Canvas, bmp: Bitmap?) {
        canvas.save()
        canvas.clipPath(pathB)
        canvas.drawColor(bgColorInt)
        if (bmp != null) {
            canvas.drawBitmap(bmp, 0f, 0f, null)
        }
        canvas.restore()
    }

    private fun drawNextPageAreaAndShadow(canvas: Canvas, bmp: Bitmap?) {
        canvas.save()
        canvas.clipPath(pathA)
        canvas.drawColor(bgColorInt)
        if (bmp != null) {
            canvas.drawBitmap(bmp, 0f, 0f, null)
        }
        // 在露出的下一页上画一道沿折线的柔和投影
        val shadowLen = min(touchToCornerDis * 0.25f, 80f).coerceAtLeast(16f)
        canvas.rotate(degrees, bezierStart1.x, bezierStart1.y)
        val top = (bezierStart1.y - max(viewW, viewH) * 2).toInt()
        val bottom = (bezierStart1.y + max(viewW, viewH) * 2).toInt()
        val left = bezierStart1.x.toInt()
        val right = (bezierStart1.x + shadowLen).toInt()
        shadowDrawableRight.setBounds(left, top, right, bottom)
        shadowDrawableRight.draw(canvas)
        canvas.restore()
    }

    private fun drawCurrentBackArea(canvas: Canvas, bmp: Bitmap?) {
        canvas.save()
        canvas.clipPath(pathA)
        canvas.clipPath(pathC)

        // 纸张背面底色（浅色纸微暗，纯黑/深色纸微亮以便看清折页轮廓）
        val r = android.graphics.Color.red(bgColorInt)
        val g = android.graphics.Color.green(bgColorInt)
        val b = android.graphics.Color.blue(bgColorInt)
        val backPaper = if (isDarkPaper) {
            android.graphics.Color.rgb(min(r + 28, 255), min(g + 28, 255), min(b + 28, 255))
        } else {
            android.graphics.Color.rgb((r * 0.93f).toInt(), (g * 0.92f).toInt(), (b * 0.90f).toInt())
        }
        paperBackPaint.color = backPaper
        canvas.drawRect(0f, 0f, viewW.toFloat(), viewH.toFloat(), paperBackPaint)

        // 将当前页镜像投影到折页背面（模拟薄纸透字效果）
        if (bmp != null) {
            val dis = hypot(cornerPt.x - bezierControl1.x, bezierControl2.y - cornerPt.y)
            if (dis > 1f) {
                val f8 = (cornerPt.x - bezierControl1.x) / dis
                val f9 = (bezierControl2.y - cornerPt.y) / dis
                val arr = floatArrayOf(
                    1f - 2f * f9 * f9, 2f * f8 * f9, 0f,
                    2f * f8 * f9, 1f - 2f * f8 * f8, 0f,
                    0f, 0f, 1f,
                )
                matrixMirror.reset()
                matrixMirror.setValues(arr)
                matrixMirror.preTranslate(-bezierControl1.x, -bezierControl1.y)
                matrixMirror.postTranslate(bezierControl1.x, bezierControl1.y)
                canvas.save()
                canvas.concat(matrixMirror)
                canvas.drawBitmap(bmp, 0f, 0f, backPaint)
                canvas.restore()
            }
        }

        // 折痕高光/边缘阴影
        canvas.rotate(degrees, bezierStart1.x, bezierStart1.y)
        val shadowW = min(touchToCornerDis * 0.14f, 44f).coerceAtLeast(10f)
        val top = (bezierStart1.y - max(viewW, viewH) * 2).toInt()
        val bottom = (bezierStart1.y + max(viewW, viewH) * 2).toInt()
        shadowDrawableLeft.setBounds((bezierStart1.x - shadowW).toInt(), top, bezierStart1.x.toInt(), bottom)
        shadowDrawableLeft.draw(canvas)

        // 折痕微弱亮边（在深色模式下也能清晰分辨翻起纸张的边缘）
        creasePaint.color = if (isDarkPaper) 0x26FFFFFF else 0x30FFFFFF
        creasePaint.strokeWidth = 2f
        canvas.drawLine(bezierStart1.x, top.toFloat(), bezierStart1.x, bottom.toFloat(), creasePaint)

        canvas.restore()
    }
}
