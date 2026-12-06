package com.bigfish.dshpet.physics

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 吸附域控制器（P4 阶段 E）。
 *
 * ## 出界量怎么算
 *
 * 几何真源是形象包的 `head_box` / `body_box`。对 shenshen：
 * ```
 * body_box = [212, 60, 428, 330]   宽 216
 * head_box = [185, 60, 436, 195]   宽 251
 * ```
 * **头比身体更宽**：左多 27px、右多 8px。所以几何上"绝不切头"的最大出界只有
 * `min(27, 8) = 8px`——再往外就切到较窄那一侧的头。
 *
 * 但 8px 在 3x 屏上只有 2.7dp，肉眼几乎看不出吸附。用户裁决「允许极轻微擦边，
 * 但要明显看得出吸附进去」→ 把几何值乘 [HEAD_GUARD_SCALE] 得到**视觉天花板**
 * （shenshen: 8 → 20px）。
 *
 * 两套口径并存，由调用方选：
 * - [Guard.SLIDER_ONLY]：保护关闭，完全按滑块比例出界（10%–40% × 身宽）。
 * - [Guard.HEAD_GUARD]：保护开启，滑块线性映射到 `0..视觉天花板`。
 *
 * 详见图解与历史，见 `D:\DSH-Test\Phase4-Architecture-Design.md`。
 */
object EdgeAttachController {

    /** 贴哪条边。 */
    enum class Edge { NONE, LEFT, RIGHT, TOP }

    /**
     * 轴锁：吸附态下哪个轴被钉死。
     *
     * 左右墙锁 X（只能沿墙上下），顶边锁 Y（只能沿顶边左右）。
     * 用枚举而不是布尔堆叠，是因为 `bool x, bool y` 会产生"两个都锁"和"两个都不锁"
     * 这两种没意义的组合，而枚举天然只有三态。
     */
    enum class AxisLock { NONE, X, Y }

    /**
     * 出界口径（由【头部完整度保护】开关选择）。
     */
    enum class Guard {
        /**
         * 保护**关闭**：无视 `head_box`，直接按用户滑块的比例出界。
         * 用户意图优先——他想让脚探出去，就探出去。
         */
        SLIDER_ONLY,

        /**
         * 保护**开启**：出界 = `视觉天花板 × 滑块/40%`。
         *
         * 关键：**不能**写成 `min(滑块像素, 天花板)`。滑块 10% 就已算出 21.6px > 8，
         * 那样会恒等于天花板、滑块完全失效（真机当场报的 bug，2026-10-31）。
         * 也不能写成 `天花板 × (滑块-10%)/30%`，那会让 10% 档算出 0px
         * （用户原话「这简直离大谱」）。
         */
        HEAD_GUARD,
    }

    /** 用户滑块的默认出界比例（项目三期第 1 条：10%–40%，默认 20%）。 */
    const val DEFAULT_OVERHANG_RATIO = 0.20f

    /** 滑块区间。 */
    val RATIO_RANGE = 0.0f..0.40f

    // dsh111：《总纲》判废弃的 `DEFAULT_FACE_RATIO = 0.76f` 已删除。
    // 脸宽占比是单套素材的实测值，换形象就不成立；现行口径是下面的头部保护
    // （HEAD_GUARD_SCALE × 几何安全值）+ 用户滑块的出界比例，别再把它加回来。

    /**
     * 头部保护的**视觉**天花板相对几何安全值的放大倍数。
     *
     * 演进：8px（几何安全，3x 屏上只有 2.7dp，肉眼完全看不出）
     * → 20px（2.5x，用户仍反馈「7dp 根本出不去」）
     * → **50px（6.25x）**，用户 2026-10-31 定的最终值：
     * 「让 40% 对应的极限出界值达到 50px 左右，允许轻微切掉肩膀/耳朵，
     *   只要不切脸就行。不要让 滑块/40% 这个比例把它压没」。
     */
    const val HEAD_GUARD_SCALE = 6.25f

    /**
     * 头部保护的**几何**安全值（源像素）：头左右两侧多出身体的较小者。
     *
     * shenshen 是 `min(27, 8) = 8`。头比身体窄（负值）时返回 0——那种情况下
     * 任何出界都会切头，只能内缩。
     *
     * 注意这**不是**写死的 8px 常量：换一个头不宽的素材，这个值会更大。
     * 8 只是 shenshen 的实测值。
     */
    fun headGuardPx(geometry: Geometry): Int {
        val left = geometry.bodyBox[0] - geometry.headBox[0]
        val right = geometry.headBox[2] - geometry.bodyBox[2]
        return min(left, right).coerceAtLeast(0)
    }

    /**
     * 头部保护**天花板**（源像素）= 几何安全值 × [HEAD_GUARD_SCALE]。
     *
     * 与 [headGuardPx] 的区别：`headGuardPx` 是"绝不切头"的几何量，
     * 本函数是"视觉上明显、允许极轻微擦边"的可用量。滑块映射的是后者。
     */
    fun headGuardCeilingPx(geometry: Geometry): Int =
        (headGuardPx(geometry) * HEAD_GUARD_SCALE).roundToInt().coerceAtLeast(1)

    /**
     * 比例归一到「相对天花板」的系数：10% → 0.25、40% → 1.0。
     *
     * 与 [ratioProgress] 的区别：progress 把 10% 当 0（会算出 0px，用户明确否掉），
     * scaled 保留 10% 的 1/4 量，所以最低档也有可见出界。
     */
    fun ratioScaled(ratio: Float): Float {
        val r = ratio.coerceIn(RATIO_RANGE)
        return (r / RATIO_RANGE.endInclusive).coerceIn(0f, 1f)
    }

    /** 滑块位置在区间内的进度（0 = 10%，1 = 40%）。保留给需要"从零开始"的场景。 */
    fun ratioProgress(ratio: Float): Float {
        val r = ratio.coerceIn(RATIO_RANGE)
        val span = RATIO_RANGE.endInclusive - RATIO_RANGE.start
        if (span <= 0f) return 0f
        return ((r - RATIO_RANGE.start) / span).coerceIn(0f, 1f)
    }

    /**
     * 源像素版的出界量（**给 UI 显示用**）。
     *
     * 与服务侧同一套公式，只是不做源像素→引擎单位的缩放，
     * 这样设置页上写的数字和宠物实际探出的量能对上。
     */
    fun overhangSourcePx(
        geometry: Geometry,
        ratio: Float,
        guard: Guard,
        edge: Edge = Edge.NONE,
    ): Float {
        val bodyW = geometry.bodyWidth.toFloat()
        if (bodyW <= 0f) return 0f
        return when (guard) {
            Guard.SLIDER_ONLY -> bodyW * ratio.coerceIn(RATIO_RANGE)
            Guard.HEAD_GUARD -> headGuardCeilingPx(geometry) * ratioScaled(ratio)
        }
    }

    /**
     * **按边**的头部安全值（源像素）。已废弃：用户 2026-10-31 明确要求左右绝对对称，
     * 现在的口径统一走 [headGuardPx] / [headGuardCeilingPx]。保留是为了让按边实验
     * （"贴住优先于对称"）还能一行切回来。
     */
    fun headGuardPxFor(geometry: Geometry, edge: Edge): Int = when (edge) {
        Edge.LEFT -> (geometry.bodyBox[0] - geometry.headBox[0]).coerceAtLeast(0)
        Edge.RIGHT -> (geometry.headBox[2] - geometry.bodyBox[2]).coerceAtLeast(0)
        else -> headGuardPx(geometry)
    }

    /** 形象包几何（源像素）。 */
    data class Geometry(
        val bodyBox: List<Int>,
        val headBox: List<Int>,
    ) {
        init {
            require(bodyBox.size == 4) { "body_box must have 4 values" }
            require(headBox.size == 4) { "head_box must have 4 values" }
        }

        val bodyWidth: Int get() = bodyBox[2] - bodyBox[0]
        val headWidth: Int get() = headBox[2] - headBox[0]

        /** 头部相对身体某侧外扩的像素数（正 = 头比身高出）。 */
        fun headBulge(edge: Edge): Int = when (edge) {
            Edge.LEFT -> bodyBox[0] - headBox[0]      // 212-185 = 27
            Edge.RIGHT -> headBox[2] - bodyBox[2]     // 436-428 = 8
            else -> 0
        }
    }

    /**
     * 允许的出界量（**引擎单位**）。
     *
     * @param bodyWidthEngine 宠物身体在引擎坐标下的宽度（分身按 0.75 生效）
     * @param ratio 用户滑块比例（10%–40%）
     * @param guard 头部保护开关对应的口径
     */
    fun overhang(
        geometry: Geometry,
        bodyWidthEngine: Float,
        ratio: Float = DEFAULT_OVERHANG_RATIO,
        guard: Guard = Guard.HEAD_GUARD,
        edge: Edge = Edge.NONE,
    ): Float {
        if (!bodyWidthEngine.isFinite() || bodyWidthEngine <= 0f) return 0f
        val bodyW = geometry.bodyWidth
        if (bodyW <= 0) return 0f

        // 源像素 → 引擎单位的换算比
        val scale = bodyWidthEngine / bodyW.toFloat()

        return when (guard) {
            // 保护关：滑块说了算，完全无视 head_box
            Guard.SLIDER_ONLY -> bodyWidthEngine * ratio.coerceIn(RATIO_RANGE)

            // 保护开：视觉天花板 × 滑块进度
            Guard.HEAD_GUARD -> headGuardCeilingPx(geometry) * scale * ratioScaled(ratio)
        }
    }

    /**
     * 229：1–100% 的贴边出界量（引擎单位）。
     *
     * 20% 与旧的 `ratio=0.20` 逐值相同：保护开 = 视觉天花板的一半；
     * 40% 到达旧上限；40% 以上继续放大，100% = **身体最多探出一半**
     * （仍至少一半可见，不会“完全出屏”）。`EdgeSnap` 最后再按
     * `boundX` 夹一次，所以 100% 仍是可点、可抓回的量。
     */
    fun overhangPercent(
        geometry: Geometry,
        bodyWidthEngine: Float,
        percent: Int,
        guard: Guard = Guard.HEAD_GUARD,
    ): Float {
        if (!bodyWidthEngine.isFinite() || bodyWidthEngine <= 0f) return 0f
        val p = percent.coerceIn(1, 100)
        val bodyW = geometry.bodyWidth
        if (bodyW <= 0) return 0f
        val scale = bodyWidthEngine / bodyW.toFloat()
        val half = bodyWidthEngine / 2f
        return when (guard) {
            Guard.SLIDER_ONLY ->
                (bodyWidthEngine * (p / 100f)).coerceAtMost(half)

            Guard.HEAD_GUARD -> {
                val ceiling = headGuardCeilingPx(geometry) * scale
                if (p <= 40) ceiling * (p / 40f)
                else ceiling + (half - ceiling).coerceAtLeast(0f) * ((p - 40) / 60f)
            }
        }
    }

    /**
     * 吸附后身体左边缘的引擎坐标。
     *
     * @param maxBodyX 左边缘合法上界（引擎坐标，`PetEngine.rightEdge`）
     * @param overhang 允许的出界量
     */
    fun anchorX(edge: Edge, maxBodyX: Float, overhang: Float): Float {
        if (!maxBodyX.isFinite() || maxBodyX <= 0f) return 0f
        val out = if (overhang.isFinite()) overhang else 0f
        return when (edge) {
            Edge.LEFT -> -out
            Edge.RIGHT -> maxBodyX + out
            else -> 0f
        }
    }

    /** 吸附态下锁哪个轴。 */
    fun axisLockOf(edge: Edge): AxisLock = when (edge) {
        Edge.LEFT, Edge.RIGHT -> AxisLock.X
        Edge.TOP -> AxisLock.Y
        Edge.NONE -> AxisLock.NONE
    }

    /**
     * 硬锁校验：吸附态下被锁的轴必须**精确**等于锚点。
     *
     * 单独抽出来是因为这是"吸附态禁位移"的最后一道保险：
     * 即便别的模块（游走、惯性、重挂载恢复）动了坐标，调用方也能在渲染前
     * 用这个函数发现并纠正，而不是靠"记得别动它"。
     */
    fun isLockedAxisIntact(
        lock: AxisLock,
        x: Float,
        y: Float,
        anchorX: Float,
        anchorY: Float,
        tolerance: Float = 0.01f,
    ): Boolean = when (lock) {
        AxisLock.X -> abs(x - anchorX) <= tolerance
        AxisLock.Y -> abs(y - anchorY) <= tolerance
        AxisLock.NONE -> true
    }

    /**
     * 屏幕尺寸变化（横竖屏旋转 / 分屏）后重算锚点。
     *
     * 关键：比例**不随尺寸变**。吸附时记的是"沿这条边的比例位置"，
     * 旋转后用新尺寸重算像素，而不是拿旧像素硬套——旧像素在新屏幕里可能
     * 直接越界（这就是"旋转后凸起"的根因）。
     */
    fun reanchor(
        edge: Edge,
        ratioAlongEdge: Float,
        screenWidth: Float,
        screenHeight: Float,
        bodyWidth: Float,
        bodyHeight: Float,
        overhang: Float,
    ): Pair<Float, Float> {
        val maxBodyX = (screenWidth - bodyWidth).coerceAtLeast(0f)
        return when (edge) {
            Edge.LEFT, Edge.RIGHT -> {
                val x = anchorX(edge, maxBodyX, overhang)
                // 沿边比例映射到"可用纵向行程"上，保证旋转后仍在可见区
                val travel = (screenHeight - bodyHeight).coerceAtLeast(0f)
                x to (travel * ratioAlongEdge.coerceIn(0f, 1f))
            }

            Edge.TOP -> {
                val travel = (screenWidth - bodyWidth).coerceAtLeast(0f)
                (travel * ratioAlongEdge.coerceIn(0f, 1f)) to 0f
            }

            Edge.NONE -> 0f to 0f
        }
    }
}