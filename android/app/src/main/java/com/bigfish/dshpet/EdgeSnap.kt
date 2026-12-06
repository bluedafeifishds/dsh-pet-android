package com.bigfish.dshpet

import kotlin.math.min

/**
 * 边缘吸附（P4 模块 1，2026-10-25）。
 *
 * 拖动松手时如果宠物身体离左右墙/顶边足够近，就贴上去：左右墙整体倾斜
 * [TILT_DEGREES] 度，顶边不倾斜（顶部的语义是「收进灵动岛」，不是"靠着墙站"）。
 *
 * **纯几何、零 Android 依赖**，所以边界行为可以在 JVM 单测里钉死，不需要真机。
 *
 * **坐标口径**：全部是**引擎坐标**。右边界由调用方传 [PetEngine.rightEdge]
 * （= 屏幕宽 / 渲染缩放 - 身体宽），下边界传 [PetEngine.worldBottom]。
 * **不要传屏幕像素宽度** —— 窗口固定成 unionCrop 外壳后两者差很多（1080px 屏上
 * 右边界只有 651.857），传错会让右墙永远吸不上（dsh50 实测踩过）。
 *
 * 红线（用户 2026-10-18）：绝不硬编码分辨率。阈值走 dp，倾斜角是纯角度。
 */
object EdgeSnap {

    /**
     * 吸附后的倾斜角度。
     *
     * 2026-10-25 用户真机反馈「8 度看起来不明显」，改为 **15 度**；
     * 用户说「如果太夸张我再让你调回 10 度左右」——所以这里是一个可一行回滚的常量。
     *
     * 方向定义：贴**左**墙取 `+TILT`、贴**右**墙取 `-TILT`，也就是「头朝屏幕内侧倒」。
     */
    const val TILT_DEGREES = 25.0

    /**
     * 触发吸附的距离阈值（dp）。
     *
     * 用 dp 而不是 px 是项目红线：`(666, 2208)` 这类像素坐标只能出现在测试脚本里。
     * 16dp ≈ 半个指宽 —— 松手时离墙这么近，意图已经很明确了。
     *
     * ⚠️ 调用方必须把它换算成**引擎坐标**（`dp × density ÷ renderScale`），
     * 直接拿屏幕像素当引擎单位会让阈值虚高、肉眼看就是「怎么拖都吸附不上」。
     */
    const val THRESHOLD_DP = 16.0

    /**
     * 半沉浸的**身体出界比例**（用户 2026-10-25 最终口径，覆盖上一版「向内回退」）。
     *
     * 原话：「让宠物身体轮廓缩出屏幕外一丢丢（比如出界 15%~20% 的宽度）增强沉浸感；
     * **绝对红线**：在向外缩的同时，必须保证整张脸完整地留在屏幕安全区内，绝对不能切脸」。
     *
     * 两条约束冲突时以「不切脸」为准 —— 实际出界量由 [safeOverhang] 取两者较小值。
     */
    const val BODY_OVERHANG_RATIO = 0.25

    /**
     * 脸部宽度占身体宽度的比例 —— **实测值，不是估的**（2026-10-25 用 ffmpeg 从
     * assets/pet/clips 下 idle 目录的 f_0001.webp 提 alpha 蒙版量出来的）。
     *
     * 素材 canvas 640×360、`body_box=[212,60,428,330]`（身宽 216）。逐带量头顶宽度：
     *
     * | 头顶往下 | 头宽 | 左余量 |
     * |---|---|---|
     * | 10% | 94 | 55 |
     * | 15% | 118 | 46 |
     * | 20% | 143 | 33 |
     * | 25% | 154 | 30 |
     * | 30% | 162 | 26 |
     * | 50% | 207 | 3 |
     *
     * 鱼从头顶往下迅速变宽，到半身高时几乎占满全身。所以「脸」的左右余量只有
     * 26~31px ≈ **身宽的 12~14%**，取 0.76（脸宽 162/216 = 0.75，略保守）。
     *
     * **推论（必须让用户知道）**：出界超过约 12% 就一定会切到头部轮廓。历史上
     * 试过的 18%/20%/22% 都在切，只是切的是腮边、眼睛没动所以不明显；用户要的
     * 25% 会切掉约 28px（约头宽的 17%）。0.25 与「脸 100% 完整」在素材上互斥。
     *
     * dsh111：这里原来有一个公开的 `FACE_WIDTH_RATIO = 0.76`，已被《总纲》判为废弃口径
     * （脸宽占比只是**这一段素材**的实测值，换形象就不成立；现行口径是
     * `EdgeAttachController` 的头部保护 + 用户滑块的出界比例）。常量已删除，
     * 数值只作为**旧路径**（`PhysicsFlags.edgeAttachV2 = false` 的回滚分支）的内部细节保留，
     * 名字也改成私有的 [LEGACY_FACE_GUARD_RATIO]，防止后来人把它当成可调参数。
     */
    private const val LEGACY_FACE_GUARD_RATIO = 0.76

    /**
     * 吸附后的**安全出界量**：既探出屏幕（沉浸感），又绝不切脸。
     *
     * 仅 [com.bigfish.dshpet.physics.PhysicsFlags.edgeAttachV2] = false 的旧路径使用；
     * 新路径的出界量由 `EdgeAttachController` 按「头部保护 + 滑块比例」算。
     *
     * @param bodyWidth 宠物真实身体宽度（引擎单位，分身自动按 0.75 倍生效）
     * @return 允许探出屏幕的宽度；脸始终完整留在屏内
     */
    fun safeOverhang(bodyWidth: Double): Double {
        if (!bodyWidth.isFinite() || bodyWidth <= 0.0) return 0.0
        val wanted = bodyWidth * BODY_OVERHANG_RATIO
        val faceGuard = bodyWidth * (1.0 - LEGACY_FACE_GUARD_RATIO) / 2.0
        return min(wanted, faceGuard)
    }

    enum class Edge {
        NONE,
        LEFT,
        RIGHT,

        /** 顶边：宠物被收进灵动岛（P4 模块 2/3 的接线点）。 */
        TOP,
    }

    /**
     * @param x    吸附后的身体左边缘（贴左右墙时就是 0 或 [maxBodyX]；贴顶边时原样）
     * @param tilt 吸附后的倾斜角（度）；没吸附、或贴顶边时恒为 0
     */
    data class Result(val x: Double, val tilt: Double, val edge: Edge) {
        val snapped: Boolean get() = edge != Edge.NONE
    }

    /**
     * 只判左右墙（旧签名，保留给只关心横向的调用方与旧测试）。
     *
     * 等价于「永不贴顶」：把 y 传成一个永远够不到 [maxBodyY] 的值。
     */
    fun resolve(
        x: Double,
        maxBodyX: Double,
        thresholdPx: Double,
        enabled: Boolean,
    ): Result = resolve(
        x = x,
        // 纵向两侧都给无穷大：y 被夹到 MAX 后永远不可能 ≤ 阈值，于是「只判左右」。
        y = Double.MAX_VALUE,
        maxBodyX = maxBodyX,
        maxBodyY = Double.MAX_VALUE,
        thresholdPx = thresholdPx,
        enabled = enabled,
    )

    /**
     * 松手后应该停在哪（四边判定）。
     *
     * 优先级 **TOP > LEFT > RIGHT**：拖到左上角时用户的意图是「收进岛」，
     * 而不是「歪着贴在左墙上」。
     *
     * @param x          身体左边缘的引擎坐标
     * @param y          身体顶边的引擎坐标（下界由 [PetEngine.topLimit] 管，这里不管）
     * @param maxBodyX   左边缘的合法上界（引擎坐标），传 [PetEngine.rightEdge]
     * @param maxBodyY   顶边的合法上界（引擎坐标），传 [PetEngine.worldBottom]
     * @param thresholdPx 阈值（**引擎坐标**），由调用方换算（本类不碰 density）
     * @param enabled    总开关；关掉时原样返回，**一行都不动**
     */
    fun resolve(
        x: Double,
        y: Double,
        maxBodyX: Double,
        maxBodyY: Double,
        thresholdPx: Double,
        enabled: Boolean,
        overhang: Double = 0.0,
        topBound: Double = 0.0,
    ): Result {
        // 关掉时不改位置也不改角度 —— 「关」必须是彻底的无操作，不能顺手夹一下坐标。
        if (!enabled) return Result(x, 0.0, Edge.NONE)
        // 坏值一律退回「不吸附」：物理引擎偶发 NaN 时不能让吸附把它放大成跳屏。
        if (!x.isFinite() || !y.isFinite()) return Result(x, 0.0, Edge.NONE)
        if (!maxBodyX.isFinite() || !maxBodyY.isFinite()) return Result(x, 0.0, Edge.NONE)

        val boundX = maxBodyX.coerceAtLeast(0.0)
        val boundY = maxBodyY.coerceAtLeast(0.0)
        val threshold = thresholdPx.coerceAtLeast(0.0)
        // 越界距离不合法时退回 0：宁可「完全贴边」，也不能把宠物推到看不见的地方。
        val out = if (overhang.isFinite() && overhang > 0.0) overhang.coerceAtMost(boundX) else 0.0
        val clampedX = x.coerceIn(-out, boundX + out)
        val clampedY = y.coerceIn(0.0, boundY)
        // 顶边判定必须以**顶部活动区下界**为基准，不能用 0：开了「限制顶部活动区域」后
        // 引擎的 y 最小就是状态栏下沿（真机 77.1），永远够不到 0+阈值，
        // 灵动岛就再也触发不了（dsh56 自查发现的死结）。
        val baseY = if (topBound.isFinite()) topBound.coerceIn(0.0, boundY) else 0.0
        // 左右阈值内的横向区间算「R 角」，这些位置吸附到左右墙而不是收进岛（UB-31）。
        val nearLeft = clampedX <= threshold
        val nearRight = clampedX >= boundX - threshold
        return when {
            // dsh164 / UB-31：「屏幕顶部 R 角处无法左右吸附」的真因就在这里。
            // 原来 TOP 无条件优先，拖到顶部 R 角时只要 y 够上就先命中 TOP，
            // 根本走不到左右分支；而 `settleEdge` 对非分身宠物遇到 TOP 是 `enterIsland`，
            // 岛没开就退化成「贴顶停放」——用户看到的就是「吸不上、还弹了一下」。
            // 修法：**TOP 只在横向中间带生效**，左右阈值内的 R 角让给左右墙。
            // 注意这是优先级问题，**不要去调阈值大小**（调大会让中间带收窄、调小会让吸附变难）。
            nearLeft -> Result(-out, TILT_DEGREES, Edge.LEFT)
            nearRight -> Result(boundX + out, -TILT_DEGREES, Edge.RIGHT)
            clampedY <= baseY + threshold -> Result(clampedX, 0.0, Edge.TOP)
            else -> Result(clampedX, 0.0, Edge.NONE)
        }
    }

    /**
     * 已经吸附的宠物现在是否还贴着那条墙。
     *
     * 单测与 tick 循环共用：宠物被游走逻辑或再次拖动带走后，倾斜必须自动回正，
     * 否则会出现「鱼已经走到屏幕中间了还在歪着」。
     */
    fun stillAtWall(edge: Edge, x: Double, maxBodyX: Double, thresholdPx: Double,
                    overhang: Double = 0.0): Boolean {
        if (edge == Edge.NONE) return false
        if (!x.isFinite() || !maxBodyX.isFinite()) return false
        val bound = maxBodyX.coerceAtLeast(0.0)
        val over = (overhang.takeIf { it.isFinite() && it > 0.0 } ?: 0.0).coerceAtMost(bound)
        val clampedX = x.coerceIn(-over, bound + over)
        val threshold = thresholdPx.coerceAtLeast(0.0)
        return when (edge) {
            Edge.LEFT -> clampedX <= threshold
            Edge.RIGHT -> clampedX >= bound - threshold
            // 顶边的"还在不在"由服务层判断（它要看岛有没有缩回），几何层不重复判。
            Edge.TOP -> true
            Edge.NONE -> false
        }
    }

    /** 某条墙对应的倾斜角；顶边不倾斜。[degrees] 默认现状 25°，229 起可由设置覆盖。 */
    fun tiltOf(edge: Edge, degrees: Double = TILT_DEGREES): Double = when (edge) {
        Edge.LEFT -> degrees
        Edge.RIGHT -> -degrees
        Edge.TOP -> 0.0
        Edge.NONE -> 0.0
    }
}