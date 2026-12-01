package com.multipicture.next.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.Shader
import android.media.ExifInterface
import android.media.ImageReader
import android.os.Build
import androidx.annotation.RequiresApi
import com.multipicture.next.data.ImageRef
import com.multipicture.next.data.ScaleMode
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 一张已解码、可直接绘制的图片。[bitmap] 保持原始像素方向，方向校正在绘制矩阵中完成。 */
class DecodedPicture(
    val bitmap: Bitmap,
    val orientation: Int,
    /** 留白背景为“图片模糊”时使用的高斯模糊底图（长边约 320px，已真正模糊过）。 */
    val blurBackground: Bitmap?,
) {
    private val swapped = WallpaperGeometry.swapsDimensions(orientation)

    /** 方向校正后的宽高（以解码后位图像素计）。 */
    val orientedWidth: Int get() = if (swapped) bitmap.height else bitmap.width
    val orientedHeight: Int get() = if (swapped) bitmap.width else bitmap.height

    val byteCount: Int get() = bitmap.allocationByteCount + (blurBackground?.allocationByteCount ?: 0)
}

/**
 * 按需采样解码：只解出“在当前视口、当前缩放模式下实际显示所需”的分辨率，防止大图 OOM。
 * 原图只读、绝不复制到应用私有目录。
 */
object BitmapLoader {

    /** 单张解码过程中允许的最大临时像素数（约 128 MB ARGB），超过即继续加大采样。 */
    private const val MAX_DECODE_PIXELS = 32L * 1024 * 1024

    /** 最终缓存位图的像素上限（约 64 MB），也低于硬件画布 100 MB 的单图上限。 */
    private const val MAX_FINAL_PIXELS = 16L * 1024 * 1024

    private const val BLUR_BACKGROUND_SIZE = 320

    fun decode(
        context: Context,
        ref: ImageRef,
        viewW: Int,
        viewH: Int,
        mode: ScaleMode,
        respectExif: Boolean,
        wantBlur: Boolean,
    ): DecodedPicture? {
        // 1. 只读文件头拿到原始宽高
        // 注意：BitmapFactory.decodeStream 在 inJustDecodeBounds=true 时始终返回 null（官方行为），
        // 不能用 ?: return null 检测流是否成功打开——必须分两步：先确认流非空，再单独检查 outWidth。
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = ref.open(context) ?: return null
        boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        // 2. EXIF 方向（90°/270° 会交换宽高，直接影响比例计算）
        val orientation = if (respectExif) readOrientation(context, ref) else ExifInterface.ORIENTATION_NORMAL
        val swapped = WallpaperGeometry.swapsDimensions(orientation)
        val ow = if (swapped) rawH else rawW
        val oh = if (swapped) rawW else rawH

        // 3. 目标显示尺寸 = 原图 × 等比缩放倍数（与绘制时用的是同一套公式）
        val scale = WallpaperGeometry.scaleFor(mode, ow.toFloat(), oh.toFloat(), viewW.toFloat(), viewH.toFloat())
        var targetW = ceil(ow * scale).toInt().coerceAtLeast(1)
        var targetH = ceil(oh * scale).toInt().coerceAtLeast(1)
        if (targetW.toLong() * targetH > MAX_FINAL_PIXELS) {
            val k = kotlin.math.sqrt(MAX_FINAL_PIXELS.toDouble() / (targetW.toLong() * targetH))
            targetW = (targetW * k).toInt().coerceAtLeast(1)
            targetH = (targetH * k).toInt().coerceAtLeast(1)
        }

        // 4. inSampleSize：取 2 的幂，且解出的尺寸不小于目标尺寸（保证清晰度）
        var sample = 1
        while (ow / (sample * 2) >= targetW && oh / (sample * 2) >= targetH) sample *= 2
        while ((rawW.toLong() / sample) * (rawH.toLong() / sample) > MAX_DECODE_PIXELS) sample *= 2

        var decoded: Bitmap? = null
        var attempt = 0
        while (decoded == null && attempt < 3) {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            decoded = try {
                ref.open(context)?.use { BitmapFactory.decodeStream(it, null, opts) }
            } catch (_: OutOfMemoryError) {
                null
            }
            if (decoded == null) sample *= 2
            attempt++
        }
        val sampled = decoded ?: return null

        // 5. 2 的幂采样可能仍比所需大近一倍，再精确缩到目标尺寸以节省内存（等比，不改变比例）
        val sampledOw = if (swapped) sampled.height else sampled.width
        val finalBitmap = if (sampledOw > targetW * 1.25f) {
            val k = targetW.toFloat() / sampledOw
            val w = max(1, (sampled.width * k).roundToInt())
            val h = max(1, (sampled.height * k).roundToInt())
            try {
                Bitmap.createScaledBitmap(sampled, w, h, true).also { if (it !== sampled) sampled.recycle() }
            } catch (_: OutOfMemoryError) {
                sampled
            }
        } else {
            sampled
        }

        val blurred = if (wantBlur) ImageBlur.create(finalBitmap, BLUR_BACKGROUND_SIZE) else null
        return DecodedPicture(finalBitmap, orientation, blurred)
    }

    private fun readOrientation(context: Context, ref: ImageRef): Int = try {
        ref.open(context)?.use { stream ->
            ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }
}

/**
 * 留白背景用的**真正高斯模糊**（不再是把 48px 缩略图放大得到的马赛克）。
 *
 * 做法：先把原图等比缩到长边 [size] 的小图（默认 320px，约 0.3MB），再对这张小图做模糊：
 * - API 31+：[RenderEffect.createBlurEffect] + [HardwareRenderer]/[RenderNode]，由 GPU 做一次
 *   高质量高斯模糊，结果回读到 Bitmap；
 * - API 26～30，或 GPU 路径不可用：[BOX_PASSES] 次可分离盒式模糊。三次均值滤波在数学上
 *   逼近高斯核（中心极限定理），在 320px 图上单次耗时 1～2ms，且完全看不出颗粒。
 *
 * 只在解码线程（HandlerThread）里调用一次，结果随 [DecodedPicture] 缓存，`onDraw` 不再重复计算。
 */
object ImageBlur {

    /** 单次盒式模糊半径 = 短边 / 该系数。 */
    private const val RADIUS_DIVISOR = 14

    /** 盒式模糊重复次数，3 次即非常接近高斯。 */
    private const val BOX_PASSES = 3

    fun create(src: Bitmap, size: Int): Bitmap? {
        val small = downscale(src, size) ?: return null
        val blurred = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            renderEffectBlur(small) ?: boxBlur(small)
        } else {
            boxBlur(small)
        }
        val result = blurred ?: small
        if (small !== src && small !== result) small.recycle()
        return result
    }

    private fun downscale(src: Bitmap, size: Int): Bitmap? = try {
        val longEdge = max(src.width, src.height)
        if (longEdge <= size) {
            src
        } else {
            val k = size.toFloat() / longEdge
            Bitmap.createScaledBitmap(
                src,
                max(1, (src.width * k).roundToInt()),
                max(1, (src.height * k).roundToInt()),
                true,
            )
        }
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun radiusFor(width: Int, height: Int): Int =
        (min(width, height) / RADIUS_DIVISOR).coerceIn(3, 60)

    /**
     * API 31+：RenderNode + RenderEffect 走 GPU，再把结果读回 Bitmap。失败返回 null 由 CPU 兜底。
     *
     * 用到 [HardwareRenderer]（API 29 起公开）与 [RenderNode.setRenderEffect]（API 31 起），
     * 所以整段标注 [RequiresApi]；调用方 [create] 已用 `Build.VERSION.SDK_INT >= S` 做过门禁。
     */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun renderEffectBlur(src: Bitmap): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return null
        val radius = radiusFor(w, h).toFloat()
        var reader: ImageReader? = null
        var renderer: HardwareRenderer? = null
        try {
            val node = RenderNode("mp-blur")
            node.setPosition(0, 0, w, h)
            val recording = node.beginRecording()
            recording.drawBitmap(src, 0f, 0f, null)
            node.endRecording()
            node.setRenderEffect(
                RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP),
            )

            val imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            reader = imageReader
            val hardwareRenderer = HardwareRenderer()
            renderer = hardwareRenderer
            hardwareRenderer.setContentRoot(node)
            hardwareRenderer.setSurface(imageReader.surface)
            hardwareRenderer.start()
            hardwareRenderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()

            var image = imageReader.acquireLatestImage()
            var spins = 0
            while (image == null && spins < 40) {
                try {
                    Thread.sleep(5L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                image = imageReader.acquireLatestImage()
                spins++
            }
            val produced = image ?: return null
            try {
                val plane = produced.planes[0]
                val pixelStride = plane.pixelStride.coerceAtLeast(1)
                val rowStride = plane.rowStride
                val paddedWidth = w + (rowStride - pixelStride * w) / pixelStride
                val padded = Bitmap.createBitmap(paddedWidth, h, Bitmap.Config.ARGB_8888)
                padded.copyPixelsFromBuffer(plane.buffer)
                return if (paddedWidth == w) {
                    padded
                } else {
                    Bitmap.createBitmap(padded, 0, 0, w, h).also { padded.recycle() }
                }
            } finally {
                produced.close()
            }
        } catch (_: Throwable) {
            // GPU 路径在部分 ROM / 无 Looper 线程上不可用，交给 CPU 版兜底。
            return null
        } finally {
            try {
                renderer?.stop()
            } catch (_: Throwable) {
            }
            try {
                renderer?.destroy()
            } catch (_: Throwable) {
            }
            try {
                reader?.close()
            } catch (_: Throwable) {
            }
        }
    }

    /** API 26～30 的快速高斯近似：三次可分离盒式模糊。 */
    private fun boxBlur(src: Bitmap): Bitmap? = try {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) {
            null
        } else {
            val radius = radiusFor(w, h)
            val pixels = IntArray(w * h)
            src.getPixels(pixels, 0, w, 0, 0, w, h)
            val temp = IntArray(pixels.size)
            repeat(BOX_PASSES) {
                blurHorizontal(pixels, temp, w, h, radius)
                blurVertical(temp, pixels, w, h, radius)
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        }
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun blurHorizontal(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
        val divisor = radius * 2 + 1
        val last = width - 1
        for (y in 0 until height) {
            val row = y * width
            var a = 0
            var r = 0
            var g = 0
            var b = 0
            for (i in -radius..radius) {
                val p = src[row + i.coerceIn(0, last)]
                a += (p ushr 24) and 0xFF
                r += (p ushr 16) and 0xFF
                g += (p ushr 8) and 0xFF
                b += p and 0xFF
            }
            for (x in 0 until width) {
                dst[row + x] = ((a / divisor) shl 24) or
                    ((r / divisor) shl 16) or
                    ((g / divisor) shl 8) or
                    (b / divisor)
                val out = src[row + (x - radius).coerceIn(0, last)]
                val into = src[row + (x + radius + 1).coerceIn(0, last)]
                a += ((into ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
                r += ((into ushr 16) and 0xFF) - ((out ushr 16) and 0xFF)
                g += ((into ushr 8) and 0xFF) - ((out ushr 8) and 0xFF)
                b += (into and 0xFF) - (out and 0xFF)
            }
        }
    }

    private fun blurVertical(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
        val divisor = radius * 2 + 1
        val last = height - 1
        for (x in 0 until width) {
            var a = 0
            var r = 0
            var g = 0
            var b = 0
            for (i in -radius..radius) {
                val p = src[i.coerceIn(0, last) * width + x]
                a += (p ushr 24) and 0xFF
                r += (p ushr 16) and 0xFF
                g += (p ushr 8) and 0xFF
                b += p and 0xFF
            }
            for (y in 0 until height) {
                dst[y * width + x] = ((a / divisor) shl 24) or
                    ((r / divisor) shl 16) or
                    ((g / divisor) shl 8) or
                    (b / divisor)
                val out = src[(y - radius).coerceIn(0, last) * width + x]
                val into = src[(y + radius + 1).coerceIn(0, last) * width + x]
                a += ((into ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
                r += ((into ushr 16) and 0xFF) - ((out ushr 16) and 0xFF)
                g += ((into ushr 8) and 0xFF) - ((out ushr 8) and 0xFF)
                b += (into and 0xFF) - (out and 0xFF)
            }
        }
    }
}
