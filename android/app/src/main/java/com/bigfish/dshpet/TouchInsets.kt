package com.bigfish.dshpet

import kotlin.math.floor

/** 精灵在窗口**本地像素**坐标里的矩形（左上角 + 宽高）。 */
data class SpriteBox(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right get() = left + width
    val bottom get() = top + height
}

/**
 * 固定外壳 + 局部触摸区的纯几何（零 Android 依赖，语义可在 JVM 单测里钉死）。
 *
 * 【为什么要有这一层】
 * 窗口矩形在 Android 上就是触摸命中区。旧方案把窗口缩到「当前 clip 的外接框」，
 * 靠窗口本身贴合精灵来避免透明边吃掉桌面点击 —— 代价是每次换贴图都要
 * `updateViewLayout` 改宽高（拖动时换 drag 贴图就 resize 一次）。
 *
 * 新方案把两件事解耦：
 * 1. 窗口一次算成**所有 clip 的并集外壳**（[shell]），此后只改 x/y，任何 clip 都不再 resize；
 * 2. 触摸区每帧用 `InternalInsetsInfo.contentInsets` 收缩到**当前 clip 的外接框**
 *    （[insetsFor]），外侧透明区穿透给桌面。
 *
 * 真机实测（RMX3300 / Android 15，2026-10-25）：窗口边角点击 `moves` 增量 0（穿透成功）、
 * 中央正常拖动。所以「窗口大 + 触摸区小」是安全的 —— **前提是这两件事必须同时生效**，
 * 只做大窗口而不收缩触摸区会把死区从 45.1% 推高到 53.3%（用户已否决的方案 B）。
 */
object TouchInsets {
    /**
     * 固定外壳：全程不变的窗口矩形。
     *
     * 入参**刻意不含 clip** —— 固定尺寸是编译期就能保证的性质，不是靠调用方自觉。
     * `degrees = 0.0` 因为 `PetOrientation.UPRIGHT = 0.0`（360° 旋转已被用户红牌作废），
     * 旋转项退化为恒等变换。
     */
    fun shell(catalog: AssetCatalog, scale: Double): RotationFrame =
        WindowGeometry.rotation(catalog.anchor, catalog.unionCrop, scale, 0.0)

    /**
     * 当前 clip 在固定外壳里的矩形（窗口本地像素坐标）。
     *
     * `contentOffset` 的基准本来就是 `unionCrop`，所以换成并集外壳后这一步**不需要任何
     * 额外补偿**：精灵自动落在正确位置。字符串坐标一律是 View 本地坐标，绝不能用
     * `getLocationOnScreen()` / `event.rawX` 这类屏幕绝对坐标（窗口每帧都在移动）。
     */
    fun spriteBox(crop: SourceBox, union: SourceBox, scale: Double,
                  shell: RotationFrame): SpriteBox {
        val offset = WindowGeometry.contentOffset(crop, union, scale)
        return SpriteBox(
            offset.x + shell.shiftX,
            offset.y + shell.shiftY,
            (crop.width * scale).toFloat(),
            (crop.height * scale).toFloat(),
        )
    }

    /**
     * 229：把直立精灵矩形绕身体中心旋转，取最小 AABB。
     *
     * `contentInsets` 只能表达一个 Rect，所以 25° 探头只能用旋转后的轴对齐外接框；
     * 透明三角由 `PetView.hitsSprite` 的 alpha 判据继续拒绝。0° 时逐值不变。
     */
    fun rotatedBox(box: SpriteBox, pivotX: Float, pivotY: Float,
                   degrees: Double): SpriteBox {
        if (degrees == 0.0) return box
        val rad = Math.toRadians(degrees)
        val cos = kotlin.math.cos(rad).toFloat()
        val sin = kotlin.math.sin(rad).toFloat()
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (x in floatArrayOf(box.left, box.right)) {
            for (y in floatArrayOf(box.top, box.bottom)) {
                val dx = x - pivotX
                val dy = y - pivotY
                val rx = pivotX + dx * cos - dy * sin
                val ry = pivotY + dx * sin + dy * cos
                if (rx < minX) minX = rx
                if (rx > maxX) maxX = rx
                if (ry < minY) minY = ry
                if (ry > maxY) maxY = ry
            }
        }
        return SpriteBox(minX, minY, maxX - minX, maxY - minY)
    }

    /**
     * [SpriteBox] → `contentInsets` 四元组 `[left, top, right, bottom]`（各边向内缩多少）。
     *
     * **取整一律向下（floor），四边都是** —— 这一点容易搞反：insets 是「向内缩的量」，
     * 值越小触摸区越大。要保证触摸区**包含**精灵矩形（不漏掉边缘像素），就得让 insets
     * 偏小，所以 floor。用四舍五入会有一半概率缩进去 1px，而那一圈正是鱼鳍最外沿，
     * 用户会觉得「点到边上了没反应」。
     *
     * 代价是每侧最多多含 1px 透明，可忽略；换来的收益是触摸区永不小于精灵。
     */
    fun insetsFor(shellWidth: Int, shellHeight: Int, sprite: SpriteBox): IntArray {
        require(shellWidth > 0 && shellHeight > 0) { "shell must be positive" }
        var left = floor(sprite.left).toInt().coerceIn(0, shellWidth - 1)
        var top = floor(sprite.top).toInt().coerceIn(0, shellHeight - 1)
        var right = floor(shellWidth - sprite.right).toInt().coerceIn(0, shellWidth - 1)
        var bottom = floor(shellHeight - sprite.bottom).toInt().coerceIn(0, shellHeight - 1)
        // 触摸区至少留 1×1：极端缩放下两端 clamp 后可能互相吃掉（例如 curl 把精灵缩成一点）。
        if (left + right > shellWidth - 1) right = (shellWidth - 1 - left).coerceAtLeast(0)
        if (top + bottom > shellHeight - 1) bottom = (shellHeight - 1 - top).coerceAtLeast(0)
        return intArrayOf(left, top, right, bottom)
    }
}