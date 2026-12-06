package com.bigfish.dshpet

import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** 精灵在某个坐标系里的矩形范围。 */
data class HitRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val centreX: Double get() = (left + right) / 2.0
    val centreY: Double get() = (top + bottom) / 2.0
    val width: Double get() = right - left
    val height: Double get() = bottom - top
}

/**
 * 触摸命中判定（用户 2026-10-18 拍板：「触控优先级最高，绝对不能让透明的边缘吃掉我桌面上的点击」）。
 *
 * 悬浮窗尺寸是**全 clip 的 alpha 并集**，所以窗口里永远有一圈透明区：真机实测待机时可见的
 * 精灵只占窗口宽度的 61%（每侧约 100px，`dumpsys window` 里窗口 566×403、精灵只有 314 宽）。
 * 这些透明区必须**不消费**触摸，事件才会落到下面的图标上。
 *
 * 精灵不是简单贴图：`PetView.onDraw` 依次对画布做了
 * `rotate(绕身体中心)` → `scale(绕身体中心，护头)` → `scale(镜像，绕帧中心)`，
 * 所以判定要把落点按**相反顺序**逆变换回 destinationRect 所在的「帧坐标系」，再比矩形。
 * 镜像那一步对**矩形**是恒等变换（矩形关于自身中心左右对称），只影响内容，所以
 * [toFrameSpace] 与 [footprint] 都不需要镜像参数。
 */
object SpriteHit {
    /**
     * 给手指与抗锯齿留的余量，单位是 **dp**，不是 px：只有 1.5dp，不至于又变成吞点击的大片透明区。
     * 视图坐标是 px，所以调用方必须用 [slackPx] 按本机密度换算——写死成固定 px 会让同一份代码
     * 在高密度屏上只剩 1.3dp、在低密度屏上却有 4dp，手感随设备漂移（跨设备兼容的硬要求）。
     */
    const val SLACK_DP = 1.5

    /** dp → 本机视图坐标下的余量（px）。 */
    fun slackPx(density: Float): Double = SLACK_DP * density

    /** 判定「这一点有精灵」的最低 alpha，与素材裁框用的口径一致（crop_box 就是 alpha≥16 的外接框）。 */
    const val ALPHA_FLOOR = 16

    data class Point(val x: Double, val y: Double)

    /** 视图坐标 → 帧坐标（撤销旋转与护头缩放）。 */
    fun toFrameSpace(touchX: Double, touchY: Double, pivotX: Double, pivotY: Double,
                     degrees: Double, curlScale: Double): Point {
        var x = touchX
        var y = touchY
        if (degrees != 0.0) {
            val radians = Math.toRadians(-degrees)
            val c = cos(radians)
            val s = sin(radians)
            val dx = x - pivotX
            val dy = y - pivotY
            x = pivotX + dx * c - dy * s
            y = pivotY + dx * s + dy * c
        }
        if (curlScale > 0.0 && curlScale != 1.0) {
            x = pivotX + (x - pivotX) / curlScale
            y = pivotY + (y - pivotY) / curlScale
        }
        return Point(x, y)
    }

    /** 帧坐标下的点是否落在精灵矩形里（含 [slackPx] 余量，由调用方按密度换算）。 */
    fun containsFramePoint(point: Point, rect: HitRect, slackPx: Double): Boolean =
        point.x >= rect.left - slackPx && point.x <= rect.right + slackPx &&
            point.y >= rect.top - slackPx && point.y <= rect.bottom + slackPx

    /**
     * [toFrameSpace] 的正变换：精灵在视图坐标里实际覆盖的轴对齐矩形。
     * 调试 dump 与真机验收用它算「点在精灵身上」「点在透明区」的屏幕坐标。
     */
    fun footprint(rect: HitRect, pivotX: Double, pivotY: Double, degrees: Double,
                  curlScale: Double): HitRect {
        val radians = Math.toRadians(degrees)
        val c = cos(radians)
        val s = sin(radians)
        val xs = doubleArrayOf(rect.left, rect.right, rect.right, rect.left)
        val ys = doubleArrayOf(rect.top, rect.top, rect.bottom, rect.bottom)
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        for (index in xs.indices) {
            var x = xs[index]
            var y = ys[index]
            if (curlScale > 0.0 && curlScale != 1.0) {
                x = pivotX + (x - pivotX) * curlScale
                y = pivotY + (y - pivotY) * curlScale
            }
            val dx = x - pivotX
            val dy = y - pivotY
            val rx = pivotX + dx * c - dy * s
            val ry = pivotY + dx * s + dy * c
            minX = minOf(minX, rx); maxX = maxOf(maxX, rx)
            minY = minOf(minY, ry); maxY = maxOf(maxY, ry)
        }
        return HitRect(minX, minY, maxX, maxY)
    }

    /**
     * 帧坐标 → **源像素坐标**（`crop_box` 那套坐标）。镜像只翻内容，所以要把 x 反过来：
     * 帧里占矩形宽度比例 f 的点，镜像后对应源图里 1-f 的位置。
     */
    fun sourcePoint(frame: Point, rect: HitRect, crop: SourceBox, mirrored: Boolean): Point {
        val fx = if (rect.width == 0.0) 0.0 else (frame.x - rect.left) / rect.width
        val fy = if (rect.height == 0.0) 0.0 else (frame.y - rect.top) / rect.height
        val x = if (mirrored) 1.0 - fx else fx
        return Point(crop.left + x * crop.width, crop.top + fy * crop.height)
    }

    /** 源像素坐标取整（读数要在位图范围内）。 */
    fun pixel(point: Point): Pair<Int, Int> = point.x.roundToInt() to point.y.roundToInt()
}