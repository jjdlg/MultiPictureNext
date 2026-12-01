package com.multipicture.next.wallpaper

import android.graphics.Matrix
import android.graphics.RectF
import android.media.ExifInterface
import com.multipicture.next.data.ScaleMode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * 壁纸几何计算（纯函数，无状态）。
 *
 * 全部计算只使用等比缩放（x、y 同一个倍数），因此在任何长宽比的屏幕上都不会拉伸或压扁图片。
 */
object WallpaperGeometry {

    /**
     * 根据缩放模式求等比缩放倍数。
     *
     * @param contentW 图片（已按 EXIF 方向校正后）的宽
     * @param viewW 可见视口宽（来自 SurfaceHolder 回调的真实尺寸）
     */
    fun scaleFor(mode: ScaleMode, contentW: Float, contentH: Float, viewW: Float, viewH: Float): Float {
        if (contentW <= 0f || contentH <= 0f || viewW <= 0f || viewH <= 0f) return 1f
        val sx = viewW / contentW
        val sy = viewH / contentH
        val fit = min(sx, sy) // 完整放入视口
        val crop = max(sx, sy) // 覆盖整个视口
        return when (mode) {
            ScaleMode.CENTER_CROP -> crop
            ScaleMode.FIT_CENTER -> fit
            // 几何平均：两条边中，一条“被裁掉的比例”与另一条“留白的比例”在对数尺度上各占一半
            ScaleMode.MEDIUM_CROP -> sqrt(fit * crop)
        }
    }

    /**
     * 计算 Surface 中真正显示在屏幕上的那块视口。
     *
     * - 常规情况（现代 Android）：Surface 与屏幕同比例，视口 = 整个 Surface。
     * - Surface 比屏幕更宽（开启方形 Surface 修正或旧式宽壁纸窗口）：系统按 xOffset 平移壁纸窗口，
     *   屏幕看到的是 Surface 中 `left = xOffset × (surfaceW − viewW)` 处、与屏幕同比例的一条竖带。
     *   这里用同样的公式定位视口，保证画面恰好落在可见区域内。
     *
     * @return true 表示壁纸窗口由系统随桌面滑动平移（此时视口位置跟随原始 offset，不做平滑动画）
     */
    fun visibleViewport(
        surfaceW: Int,
        surfaceH: Int,
        displayW: Int,
        displayH: Int,
        xOffset: Float,
        yOffset: Float,
        out: RectF,
    ): Boolean {
        out.set(0f, 0f, surfaceW.toFloat(), surfaceH.toFloat())
        if (surfaceW <= 0 || surfaceH <= 0 || displayW <= 0 || displayH <= 0) return false

        // 让屏幕尺寸与 Surface 的横竖方向一致（旋转过程中两者可能短暂不同步）；方形 Surface 保持屏幕原方向
        var dw = displayW.toFloat()
        var dh = displayH.toFloat()
        if (surfaceW != surfaceH && (surfaceW > surfaceH) != (dw > dh)) {
            val t = dw
            dw = dh
            dh = t
        }
        val surfaceAspect = surfaceW.toFloat() / surfaceH
        val displayAspect = dw / dh
        if (abs(surfaceAspect - displayAspect) / displayAspect < ASPECT_TOLERANCE) return false

        return if (surfaceAspect > displayAspect) {
            val vw = (surfaceH * displayAspect).roundToInt().toFloat()
            val left = xOffset.coerceIn(0f, 1f) * (surfaceW - vw)
            out.set(left, 0f, left + vw, surfaceH.toFloat())
            true
        } else {
            val vh = (surfaceW / displayAspect).roundToInt().toFloat()
            val top = yOffset.coerceIn(0f, 1f) * (surfaceH - vh)
            out.set(0f, top, surfaceW.toFloat(), top + vh)
            true
        }
    }

    /** 由 launcher 的 xOffsetStep 推算桌面页数（与旧版渲染器一致：round(1/step)+1）。 */
    fun pageCount(xOffsetStep: Float): Int =
        if (xOffsetStep <= 0f || xOffsetStep > 1f) 1 else (1f / xOffsetStep).roundToInt() + 1

    /** EXIF 方向值是否会交换宽高（含 90°/270° 旋转的情况）。 */
    fun swapsDimensions(orientation: Int): Boolean = orientation in
        intArrayOf(
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE,
            ExifInterface.ORIENTATION_ROTATE_270,
        )

    /**
     * 写入把原始位图像素坐标 (x, y) 映射到“方向校正后”坐标 (x', y') 的仿射矩阵。
     * 直接在绘制矩阵里完成旋转 / 镜像，无需再复制一份旋转后的位图。
     */
    fun setOrientation(matrix: Matrix, orientation: Int, bitmapW: Int, bitmapH: Int) {
        val w = bitmapW.toFloat()
        val h = bitmapH.toFloat()
        // 每行：x' = a·x + b·y + c ；y' = d·x + e·y + f
        val v = when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> floatArrayOf(-1f, 0f, w, 0f, 1f, 0f)
            ExifInterface.ORIENTATION_ROTATE_180 -> floatArrayOf(-1f, 0f, w, 0f, -1f, h)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> floatArrayOf(1f, 0f, 0f, 0f, -1f, h)
            ExifInterface.ORIENTATION_TRANSPOSE -> floatArrayOf(0f, 1f, 0f, 1f, 0f, 0f)
            ExifInterface.ORIENTATION_ROTATE_90 -> floatArrayOf(0f, -1f, h, 1f, 0f, 0f)
            ExifInterface.ORIENTATION_TRANSVERSE -> floatArrayOf(0f, -1f, h, -1f, 0f, w)
            ExifInterface.ORIENTATION_ROTATE_270 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, w)
            else -> floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f)
        }
        matrix.setValues(floatArrayOf(v[0], v[1], v[2], v[3], v[4], v[5], 0f, 0f, 1f))
    }

    /** Surface 与屏幕比例相差 2% 以内视为同比例（吸收取整误差）。 */
    private const val ASPECT_TOLERANCE = 0.02f
}
