package com.storm.shijuan.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import coil.decode.DecodeResult
import coil.decode.DecodeUtils
import coil.decode.Decoder
import coil.request.ImageRequest
import coil.size.Scale
import coil.size.Size
import coil.size.pxOrElse
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** Split at encoded pixel boundaries. Resizing the scrambled page first mixes unrelated rows. */
object JmPageDecoder {
    fun configure(request: ImageRequest.Builder, url: String) {
        val strips = JmImageDescrambler.stripCount(url)
        if (strips == 0) return
        request.setParameter("jmNativeStrips", strips)
        request.decoderFactory { result, options, _ ->
            Decoder {
                val (bitmap, sampled) = decode(result.source.file().toFile(), strips, options.size, options.scale)
                DecodeResult(BitmapDrawable(options.context.resources, bitmap), sampled)
            }
        }
    }

    @Suppress("DEPRECATION") // The one-argument constructor requires API 31.
    private fun decode(file: File, strips: Int, size: Size, scale: Scale): Pair<Bitmap, Boolean> {
        val reader = BitmapRegionDecoder.newInstance(file.path, false) ?: throw IOException("无法解码 JM 图片")
        var decoded: Bitmap? = null
        try {
            val width = reader.width
            val height = reader.height
            val unbounded = if (scale == Scale.FIT) Int.MAX_VALUE else 1
            val ratio = if (size == Size.ORIGINAL) 1.0 else DecodeUtils.computeSizeMultiplier(
                width, height, size.width.pxOrElse { unbounded }, size.height.pxOrElse { unbounded }, scale,
            ).coerceAtMost(1.0)
            val outWidth = (width * ratio).roundToInt().coerceAtLeast(1)
            val outHeight = (height * ratio).roundToInt().coerceAtLeast(1)
            val output = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(output)
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            // A region decode can traverse the same compressed WebP once per strip. For
            // screen-sized pages decode it once; keep tiled decoding for larger originals.
            if (width.toLong() * height <= 2_000_000L) decoded = BitmapFactory.decodeFile(file.path, options)
            val regularHeight = height / strips
            var top = 0
            var destTop = 0
            for (i in 0 until strips) {
                val bottom = top + regularHeight + (if (i == 0) height % strips else 0)
                val destBottom = (bottom.toDouble() * outHeight / height).roundToInt()
                if (destBottom > destTop) {
                    val destination = Rect(0, destTop, outWidth, destBottom)
                    val sourceTop = height - bottom
                    val full = decoded
                    if (full != null) {
                        canvas.drawBitmap(full, Rect(0, sourceTop, width, height - top), destination, paint)
                    } else {
                        // WebP rounds crop origins down to even rows. Exclude that extra row.
                        val extraRow = sourceTop % 2
                        val region = Rect(0, sourceTop - extraRow, width, height - top)
                        val strip = reader.decodeRegion(region, options) ?: throw IOException("无法解码漫画图片条带")
                        try {
                            val source = Rect(0, extraRow, width, region.height())
                            canvas.drawBitmap(strip, source, destination, paint)
                        } finally {
                            strip.recycle()
                        }
                    }
                }
                top = bottom
                destTop = destBottom
            }
            return output to (outWidth < width || outHeight < height)
        } finally {
            decoded?.recycle()
            reader.recycle()
        }
    }

    fun restoreDownload(tempFile: File, strips: Int) {
        val (bitmap, _) = decode(tempFile, strips, Size.ORIGINAL, Scale.FIT)
        try {
            tempFile.outputStream().use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) throw IOException("无法保存 JM 图片")
            }
        } finally {
            bitmap.recycle()
        }
    }
}
