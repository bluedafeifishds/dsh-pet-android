package com.bigfish.dshpet

import kotlin.math.abs

/**
 * 224 摸头识别（纯逻辑，不碰 Android）：
 * **起手必须在宠物不透明像素上**（由 PetView 的 hitsSprite 保证）；600ms 内反向 ≥3 次、
 * 单程 ≥8dp、净位移 ≤24dp。手指离开起手点超过 24px 直接作废，排除“拖着宠物来回甩”。
 *
 * 反例必须全部拒绝：直线拖动、拖远再绕回、超时、净位移太大、反向不够。点击根本不进这里
 * （手指没 MOVE 就不会创建），所以**正常单击零延迟、零吞掉**。
 */
class HeadPatDetector(
    private val legPx: Float = 8f,
    private val maxNetPx: Float = 24f,
    private val windowMs: Long = 600L,
) {
    private var startX = 0f
    private var lastX = 0f
    private var startTime = 0L
    private var direction = 0
    private var leg = 0f
    private var reversals = 0
    private var maxOffset = 0f
    private var expired = false
    private var done = false

    val isDone: Boolean get() = done

    /** 每次 DOWN 在不透明像素上调用；坐标用屏幕 px（rawX），时间用 eventTime。 */
    fun reset(x: Float, timeMs: Long) {
        startX = x
        lastX = x
        startTime = timeMs
        direction = 0
        leg = 0f
        reversals = 0
        maxOffset = 0f
        expired = false
        done = false
    }

    /** 返回 true = 本次摸头成立（只成立一次）。 */
    fun onMove(x: Float, timeMs: Long): Boolean {
        if (done) return true
        if (expired) return false
        if (timeMs - startTime > windowMs) {
            expired = true
            return false
        }
        val delta = x - lastX
        if (abs(delta) < 0.5f) return false
        val next = if (delta > 0f) 1 else -1
        when {
            direction == 0 -> {
                direction = next
                leg = abs(delta)
            }
            next == direction -> leg += abs(delta)
            else -> {
                // 只把“够长的上一段”算一次反向；抖动不足 8dp 不计数。
                if (leg >= legPx) reversals++
                direction = next
                leg = abs(delta)
            }
        }
        lastX = x
        maxOffset = maxOf(maxOffset, abs(x - startX))
        // 拖拽判据：手指把宠物带离起手点太远（哪怕又绕回来）就不算摸头，
        // 避免“拖着宠物来回甩”被当成来回蹭。
        if (maxOffset > maxNetPx) {
            expired = true
            return false
        }
        if (reversals >= 3 && abs(x - startX) <= maxNetPx) done = true
        return done
    }
}
