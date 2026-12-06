package com.bigfish.dshpet

import kotlin.math.cos
import kotlin.math.max
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Where a pet window sits, and where the current frame is drawn inside it. */
data class WindowPlacement(val x: Int, val y: Int, val width: Int, val height: Int)

data class ContentOffset(val x: Float, val y: Float)

/**
 * 需求 1（全角度旋转）需要的外壳：窗口大小 = 当前角度下精灵的外接框，
 * 旋转中心 = 身体中心在窗口里的位置，[shiftX]/[shiftY] = 绘制原点相对基础摆放的位移。
 *
 * 窗口**贴着当前角度**、不做角度分档：分档意味着窗口得装得下整档的并集，手机立着（0°）时
 * 就会凭空多出一圈透明边、把桌面上的点击吃掉。用户 2026-10-18 拍板「触控优先级最高」，
 * 所以宁可在倾斜时随角度连续改布局（与桌宠走路时本来就每帧重排同量级），也不留死区。
 */
data class RotationFrame(
    val width: Int,
    val height: Int,
    val pivotX: Float,
    val pivotY: Float,
    val shiftX: Float,
    val shiftY: Float,
)

/**
 * Where the overlay window goes. The window is sized to the **current** clip's
 * alpha box at the current tilt (see `PetOverlayService.render`): the window
 * rectangle doubles as Android's touch hit area, so a wider box would let
 * transparent pixels swallow taps meant for the desktop. The drawing offset
 * inside the box keeps the body anchor and every clip's on-screen position
 * identical to a per-clip window.
 *
 * [union] is still used to create the initial surface before the first frame is
 * rendered; after that the service always passes the current clip's crop.
 */
object WindowGeometry {
    fun union(clips: Collection<ClipSpec>): SourceBox {
        require(clips.isNotEmpty()) { "no clips" }
        var left = Double.MAX_VALUE
        var top = Double.MAX_VALUE
        var right = -Double.MAX_VALUE
        var bottom = -Double.MAX_VALUE
        for (clip in clips) {
            left = min(left, clip.crop.left)
            top = min(top, clip.crop.top)
            right = max(right, clip.crop.right)
            bottom = max(bottom, clip.crop.bottom)
        }
        return SourceBox(left, top, right, bottom)
    }

    fun placement(bodyX: Double, bodyY: Double, body: SourceBox, union: SourceBox,
                  scale: Double, safeLeft: Int, safeTop: Int): WindowPlacement {
        val pad = pulsePadding(union, scale)
        val width = max(1, ceil(union.width * scale).toInt()) + 2 * pad
        val height = max(1, (union.height * scale).roundToInt())
        val x = (safeLeft + (bodyX + union.left - body.left) * scale).roundToInt() - pad
        val y = (safeTop + (bodyY + union.top - body.top) * scale).roundToInt()
        return WindowPlacement(x, y, width, height)
    }

    fun contentOffset(crop: SourceBox, union: SourceBox, scale: Double): ContentOffset =
        ContentOffset(((crop.left - union.left) * scale + pulsePadding(union, scale)).toFloat(),
            ((crop.top - union.top) * scale).toFloat())

    /**
     * 任意角度旋转（需求 1）下的外壳。
     *
     * 精灵的旋转中心是**身体中心**，所以窗口大小取「身体中心为原点、精灵外接框」在
     * **当前角度**下旋转后的包围盒——不分档、不取并集，窗口走到哪儿贴到哪儿。
     * 死区只剩取整与 [pad] 的几像素（真机 scale 1.2444 实测：立着 566×401，
     * 旧版 565×401，即只多 1px 宽、3px 高）。
     *
     * 绘制位移 [RotationFrame.shiftX]/[shiftY] 是从「窗口变化」反推出来的，保证精灵的
     * **屏幕绝对位置与改造前完全一致**（角度 0、窗口变紧或变松都不动它）。
     */
    fun rotation(body: SourceBox, union: SourceBox, scale: Double,
                 degrees: Double): RotationFrame {
        val width = union.width * scale
        val height = union.height * scale
        // 拍击 Q 弹会把帧横向撑大 WIDEN，外接框先按这个余量膨胀，旋转后才不会被裁。
        val pulse = width * Squash.WIDEN / 2.0
        val centreX = (body.left + body.right) / 2.0
        val centreY = (body.top + body.bottom) / 2.0
        // 精灵外接框相对「身体中心」的位置（基础摆放下的视图坐标）。
        val boxLeft = -(centreX - union.left) * scale - pulse
        val boxTop = -(centreY - union.top) * scale
        val boxRight = boxLeft + width + 2 * pulse
        val boxBottom = boxTop + height
        val corners = doubleArrayOf(boxLeft, boxTop, boxRight, boxTop,
            boxRight, boxBottom, boxLeft, boxBottom)
        val radians = Math.toRadians(if (degrees.isFinite()) degrees else 0.0)
        val cos = cos(radians)
        val sin = sin(radians)
        var minX = Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        var index = 0
        while (index < corners.size) {
            val rx = corners[index] * cos - corners[index + 1] * sin
            val ry = corners[index] * sin + corners[index + 1] * cos
            minX = min(minX, rx); maxX = max(maxX, rx)
            minY = min(minY, ry); maxY = max(maxY, ry)
            index += 2
        }
        // 只留取整余量：Q 弹膨胀已经算过，padding 再大就是白白吞触摸。
        // pad=1 就够：内容在框内占 [pad, pad+extent]，而框是 ceil(extent)+2*pad，
        // 右侧永远还剩 pad ≥ 1px（不等号：ceil(extent) ≥ extent ⇒ pad+extent ≤ ceil(extent)+2*pad）。
        val pad = 1
        val frameWidth = max(1, ceil(maxX - minX).toInt()) + 2 * pad
        val frameHeight = max(1, ceil(maxY - minY).toInt()) + 2 * pad
        val basePad = pulsePadding(union, scale)
        return RotationFrame(frameWidth, frameHeight,
            (-minX + pad).toFloat(), (-minY + pad).toFloat(),
            // 外接框为 Q 弹左右各膨胀了 pulse，绘制原点就得把左边那一份加回来，
            // 否则精灵会被恒定左移 pulse 像素（实测 scale 1.2444 时 25.5px）。
            // 想验它：tests 的 rotationNeverMovesThePetOnScreen。
            (boxLeft + pulse - minX + pad - basePad).toFloat(),
            (boxTop - minY + pad).toFloat())
    }

    /** 旋转外壳下的窗口摆放：身体中心对准原来那个屏幕点，窗口按旋转后的包围盒居中。 */
    fun rotated(bodyX: Double, bodyY: Double, body: SourceBox, union: SourceBox,
                scale: Double, safeLeft: Int, safeTop: Int, degrees: Double): WindowPlacement =
        anchored(bodyX, bodyY, body, scale, safeLeft, safeTop,
            rotation(body, union, scale, degrees))

    /** [rotated] 的另一半：外壳已经算好时直接用，省一次三角函数。 */
    fun anchored(bodyX: Double, bodyY: Double, body: SourceBox, scale: Double,
                 safeLeft: Int, safeTop: Int, frame: RotationFrame): WindowPlacement =
        WindowPlacement(
            (safeLeft + (bodyX + body.width / 2) * scale - frame.pivotX).roundToInt(),
            (safeTop + (bodyY + body.height / 2) * scale - frame.pivotY).roundToInt(),
            frame.width, frame.height)

    private fun pulsePadding(union: SourceBox, scale: Double) =
        ceil(union.width * scale * Squash.WIDEN / 2).toInt().coerceAtLeast(0)
}