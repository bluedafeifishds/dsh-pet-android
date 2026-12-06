package com.bigfish.dshpet

import kotlin.math.abs
import kotlin.math.max

/**
 * 姿态数学（需求 2/3）：竖直重力保底、空中护头姿势、以及**渲染永远直立**的口径。
 *
 * 全是纯函数，没有 Android 依赖，单测直接钉住。
 *
 * 2026-10-18 晚用户红牌后这里只剩两件事：重力 y 分量的下限（[down]/[MIN_DOWN]）
 * 和护头姿势（[curlScale]/[approachCurl]/[approach]）。**旋转已经作废**：
 * 精灵永远直立，左右只做水平镜像，见 [UPRIGHT] 与 [PetEngine] 的朝向规则。
 */
object PetOrientation {

    /**
     * 渲染角度：**永远直立**（0°），不再跟随重力旋转。
     *
     * 用户 2026-10-18 晚红牌原话：「放弃复杂旋转，改用 canvas.scale(-1, 1) 水平镜像！
     * 不管横屏竖屏、手机怎么倒置，宠物永远保持【直立】（头在上，脚在下）。只靠重力方向
     * 决定它是向左走（镜像翻转）还是向右走（正常渲染）。绝对不能再出现头朝下或者歪脖子！」
     *
     * 所以：重力只负责**坐标**（滑动/下落）和**左右朝向**（[PetEngine] 里按重力横向
     * 分量决定 facing），渲染层一次 rotate 都不做。这里保留成一个具名常量，是为了让
     * 「直立」只有一个口径，不会再散落成多个字面量 0（真机 dump 的 `face=` 就是它）。
     */
    const val UPRIGHT = 0.0

    /**
     * 需求 3：Y 轴重力下限。手机平放在桌上时加速度计只读到约 0.09，
     * 「下方」几乎没有重力，桌宠会贴着地面乱飘、白饭贴着地慢慢滑。
     * 只抬 y、不改 x——x 决定往哪边滑、往哪边歪，不该被这个下限抹掉。
     */
    const val MIN_DOWN = 0.45

    /** 姿态收敛的最大角速度（度/秒）：旋转已作废，这条现在只用于把残留角度平滑收回 [UPRIGHT]。 */
    const val TURN_RATE = 300.0

    /** 空中护头时缩到多小（1.0 = 原尺寸）。 */
    const val CURL_SCALE = 0.60

    /** 判定「在往下坠」的竖直速度阈值（源像素/秒）：需求 2 的触发线。 */
    const val FALL_SPEED = 260.0

    /** 护头姿势收放速度（每秒完成的比例）：缩起来快、落地展开自然。 */
    const val CURL_RATE = 4.0

    /**
     * 需求 3：竖直重力的保底值（只抬 y，不动 x）。
     *
     * 只对**小的正值**设下限：手机正面平放在桌上时加速度计读到的是约 +0.09，
     * 「下方」几乎没重力，桌宠会贴着地面乱飘、白饭贴着地慢慢滑。
     * y 为负是**真的朝上**（倒扣/倒立），必须原样保留——否则倒立会被抬成「下方」，
     * 宠物在倒扣的手机上会贴着天花板滑。
     */
    fun down(y: Double): Double =
        if (!y.isFinite()) MIN_DOWN else if (y < 0.0) y else max(y, MIN_DOWN)

    /**
     * 走**最短路径**逼近 [target] 角度（±180° 处不绕远路）。
     * 旋转作废后它只被用来把渲染角平滑地收敛到 [UPRIGHT]（0°）。
     */
    fun approach(current: Double, target: Double, seconds: Double,
                 rate: Double = TURN_RATE): Double {
        if (!current.isFinite()) return target
        if (!target.isFinite() || !seconds.isFinite() || seconds <= 0.0) return current
        if (!rate.isFinite() || rate <= 0.0) return current
        var delta = (target - current) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta < -180.0) delta += 360.0
        val limit = rate * seconds
        if (!limit.isFinite()) return target
        return current + delta.coerceIn(-limit, limit)
    }

    /** 护头姿势的缩放系数：curl 0 → 1.0（原尺寸），1 → [CURL_SCALE]（缩成一团）。 */
    fun curlScale(curl: Double): Double {
        val t = if (curl.isFinite()) curl.coerceIn(0.0, 1.0) else 0.0
        return 1.0 - (1.0 - CURL_SCALE) * t
    }

    /** 护头姿势的收放：按 [rate] 每秒线性逼近，落地后自然展开回原尺寸。 */
    fun approachCurl(current: Double, target: Double, seconds: Double,
                     rate: Double = CURL_RATE): Double {
        if (!current.isFinite()) return target.coerceIn(0.0, 1.0)
        if (!target.isFinite() || !seconds.isFinite() || seconds <= 0.0) return current
        val limit = abs(rate) * seconds
        return (current + (target - current).coerceIn(-limit, limit)).coerceIn(0.0, 1.0)
    }
}