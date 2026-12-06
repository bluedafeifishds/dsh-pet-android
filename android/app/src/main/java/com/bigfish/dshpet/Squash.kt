package com.bigfish.dshpet

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

/**
 * The tap feedback the desktop calls Q 弹 (`pet/pet_sprite.py::_squashed_rect`):
 * a 220 ms pulse that widens the frame by up to 10% and shortens it by up to
 * 15%, anchored on the bottom centre so the pet squashes in place instead of
 * jumping. `pulse = sin(π·progress)` means it returns to normal on its own.
 *
 * 220：时长/次数/强度可配；`bounces=1, strength=1` 与旧行为完全一致。
 * 强度上限 1.0（宽度最多 +10%），避免超出 `WindowGeometry` 给 Q 弹预留的外壳。
 */
object Squash {
    const val DURATION_SECONDS = 0.220
    const val WIDEN = 0.10
    private const val SHORTEN = 0.15

    /** Returns {left, top, width, height} for the frame at [progress] 0..1. */
    fun geometry(left: Float, top: Float, width: Float, height: Float,
                 progress: Double): FloatArray {
        val out = FloatArray(4)
        writeGeometry(left, top, width, height, progress, out)
        return out
    }

    /**
     * 220：配置化几何。多次回弹用 `abs(sin(π·bounces·progress))`；
     * 每个脉冲同幅，`strength` 是 10%/15% 的倍率（1.0 = 旧行为）。
     */
    fun writeGeometry(left: Float, top: Float, width: Float, height: Float,
                      progress: Double, bounces: Int, strength: Float,
                      out: FloatArray) {
        val p = progress.coerceIn(0.0, 1.0)
        val b = bounces.coerceIn(1, 5)
        val s = strength.coerceIn(0.5f, 1f)
        val pulse = abs(sin(PI * p * b))
        val scaledWidth = max(1f, (width * (1.0 + WIDEN * s * pulse)).toFloat())
        val scaledHeight = max(1f, (height * (1.0 - SHORTEN * s * pulse)).toFloat())
        val centre = left + width / 2f
        val bottom = top + height
        out[0] = centre - scaledWidth / 2f
        out[1] = bottom - scaledHeight
        out[2] = scaledWidth
        out[3] = scaledHeight
    }

    /**
     * 同 [geometry]，但写进调用方的 [out]（{left, top, width, height}）：
     * `PetView.onDraw` 每帧都要这一组数，**onDraw 里一个对象都不许分配**（Bug-02 的红线，
     * 由 `OnDrawAllocationTest` 静态扫描把关）。
     */
    fun writeGeometry(left: Float, top: Float, width: Float, height: Float,
                      progress: Double, out: FloatArray) {
        writeGeometry(left, top, width, height, progress, bounces = 1, strength = 1f, out)
    }
}
