package com.bigfish.dshpet

/**
 * 手机朝向 → **屏幕坐标系**里的重力方向（Bug-06）。
 *
 * 加速度计静止时读到的是 `-g`（设备坐标：+x 指向设备自然右侧、+y 指向自然上方）。
 * 把「重力在屏幕坐标里朝哪」写成屏幕轴在设备坐标里的投影即可：
 *
 * ```
 * g_screen = ( -(a · x̂_screen), -(a · ŷ_screen) )      // ŷ_screen 朝屏幕下方
 * ```
 *
 * 四种屏幕旋转下的结果（[fromDevice] 就是这张表，[rotation] 可以是度数，也可以是
 * `Display.getRotation()` 的 0..3 四分之一圈）：
 *
 * | rotation | g_screen |
 * |----------|----------|
 * | 0        | (-ax,  ay) |
 * | 90       | ( ay,  ax) |
 * | 180      | ( ax, -ay) |
 * | 270      | (-ay, -ax) |
 *
 * 旧实现只写了 rotation=0 那一支（`g = (-ax, ay)`），横屏/倒置时重力方向是错的
 * ——用户横着拿手机时桌宠和白饭会朝「屏幕右边」倒，而不是朝地面。
 */
object Tilt {

    /**
     * 把旋转值归一成 0/90/180/270 **度**。
     *
     * 注意 `Display.getRotation()` 返回的是 `Surface.ROTATION_0/90/180/270` = **0/1/2/3**
     * （四分之一圈），不是度数——真机验收到过这个坑：横屏时 `screen=` 一直是 0，
     * 就是因为把 1 当成了 1 度。这里两种口径都认（0..3 按四分之一圈换算）。
     */
    fun normalize(rotation: Int): Int {
        val degrees = if (rotation in 0..3) rotation * 90 else rotation
        return when (((degrees % 360) + 360) % 360) {
            in 45..134 -> 90
            in 135..224 -> 180
            in 225..314 -> 270
            else -> 0
        }
    }

    /**
     * [ax]/[ay] 是 `TYPE_ACCELEROMETER` 的原始读数（m/s²，含重力），[rotation] 是
     * `Display.getRotation()`。返回值是屏幕坐标里的重力方向（未归一化，量级≈9.81）。
     */
    fun fromDevice(ax: Double, ay: Double, rotation: Int): DoubleArray = when (normalize(rotation)) {
        90 -> doubleArrayOf(ay, ax)
        180 -> doubleArrayOf(ax, -ay)
        270 -> doubleArrayOf(-ay, -ax)
        else -> doubleArrayOf(-ax, ay)
    }
}

/**
 * 屏幕旋转的防抖闸门（Bug-06）：旋转过程中系统会短暂给出中间态，
 * 若立刻换重力方向，碗和桌宠会在手上「抽一下」。
 *
 * 规则：新角度要**稳定** [delayMs] 毫秒才生效；期间沿用旧角度。
 */
class RotationGate(private val delayMs: Long = DEFAULT_DELAY_MS) {
    private var current = 0
    private var pending = -1
    private var pendingSince = 0L

    /** [rotation] 是系统报的角度，[nowMs] 是单调时钟（`elapsedRealtime()`）。 */
    fun settle(rotation: Int, nowMs: Long): Int {
        val normalized = Tilt.normalize(rotation)
        if (normalized == current) {
            pending = -1
            return current
        }
        if (pending != normalized) {
            pending = normalized
            pendingSince = nowMs
            return current
        }
        if (nowMs - pendingSince >= delayMs) {
            current = normalized
            pending = -1
        }
        return current
    }

    /** 当前生效的角度（0/90/180/270）。 */
    fun current(): Int = current

    companion object {
        /** 用户拍板：换方向要稳定半秒才算数。 */
        const val DEFAULT_DELAY_MS = 500L
    }
}
