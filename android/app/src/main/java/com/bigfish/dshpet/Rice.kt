package com.bigfish.dshpet

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** 白饭走了一步之后的结果。 */
data class RiceStep(
    val x: Double,
    val y: Double,
    val vx: Double,
    val vy: Double,
    val bounced: Boolean,
)

/**
 * 白饭的物理（需求 5）。
 *
 * 数值与宠物**完全同源**（重力 1400、反弹 .68、地面摩擦 2.5/s、贴地阈值——
 * 见 [ThrowMath]），只多一个「手机朝向」：倾斜手机时重力方向跟着倾斜，饭就往
 * 倾斜的那一侧滑落、坠落（需求里的「根据手机动作方向坠落」）。
 *
 * 纯函数，没有 Android、没有时钟：服务和单元测试都能直接跑。
 */
object RicePhysics {
    const val GRAVITY = 1400.0
    const val BOUNCE = .68
    const val GROUND_FRICTION = 2.5
    const val STOP_SPEED = 120.0

    /** 贴地判定阈值，与宠物 THROWN→IDLE 的收尾条件同一套。 */
    const val REST_VY = 1.0
    const val REST_VX = 15.0

    /** 设置页滑动条的取值范围（重力系数，1.0 = 默认）。 */
    const val GRAVITY_MIN = .25
    const val GRAVITY_MAX = 4.0

    /**
     * [tiltX]/[tiltY] 是**屏幕坐标系**下的重力方向（默认 `0, 1` = 正下方）。
     * 长度超过 1 会被归一化，晃手机不会把碗甩飞。
     * [gravity] 是设置页那条滑动条的重力系数（1.0 = 桌面原值），只缩放重力，
     * 不改反弹与摩擦——调快了也不该让碗变「橡皮」。
     *
     * [minWallBounce] 是**贴着左右墙时的最小逃离速度**（源像素/秒，默认 0 = 关闭）。
     * 真机反馈的「宠物在角落卡死不动」就是这个：手机一直往墙那侧倾斜时，重力把宠物
     * 按在墙上，每次接触的速度又被 BOUNCE 磨掉一点，几帧后就收敛到 0，宠物再也不动。
     * 宠物（[PetEngine.settle]）传一个非零值，保证它总能弹开；白饭保持 0，数值不变。
     * 只作用于左右墙和天花板，地板不参与——否则宠物永远静不下来、护头姿势也退不掉。
     */
    fun step(x: Double, y: Double, vx: Double, vy: Double, dt: Double,
             right: Double, bottom: Double, tiltX: Double, tiltY: Double,
             gravity: Double = 1.0, minWallBounce: Double = 0.0,
             gravityMul: Double = 1.0): RiceStep {
        var tx = tiltX.takeIf { it.isFinite() } ?: 0.0
        var ty = tiltY.takeIf { it.isFinite() } ?: 1.0
        val length = hypot(tx, ty)
        if (length > 1.0) { tx /= length; ty /= length }
        // [gravityMul] = 基准尺/当前尺（内置形象 = 1.0）。世界单位是源像素，
        // 同一套常量在 scale 小的形象上视觉加速度会等比变小，所以在这里反算回来。
        val mul = gravityMul.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val pull = GRAVITY * (gravity.takeIf { it.isFinite() }
            ?.coerceIn(GRAVITY_MIN, GRAVITY_MAX) ?: 1.0) * mul
        val kick = minWallBounce.takeIf { it.isFinite() && it > 0.0 } ?: 0.0

        var nx = x + vx * dt
        var nvx = vx + pull * tx * dt
        var nvy = vy + pull * ty * dt
        var ny = y + nvy * dt
        var bounced = false

        if (nx < 0) { nx = 0.0; nvx = max(abs(nvx) * BOUNCE, kick); bounced = true }
        else if (nx > right) { nx = right; nvx = -max(abs(nvx) * BOUNCE, kick); bounced = true }
        if (ny < 0) { ny = 0.0; nvy = max(abs(nvy) * BOUNCE, kick); bounced = true }
        else if (ny >= bottom) {
            ny = bottom
            nvx *= (1 - GROUND_FRICTION * dt).coerceAtLeast(0.0)
            nvy = if (abs(nvy) < STOP_SPEED * mul) 0.0 else -abs(nvy) * BOUNCE
            bounced = true
        }
        return RiceStep(nx, ny, nvx, nvy, bounced)
    }

    /**
     * 贴地且慢到可以认为停住了：这时宠物才会走过去。
     *
     * [mul] 是重力反算系数（基准尺/当前尺）。速度阈值同样是**源像素**量，
     * 不乘它的话，画布大的形象在视觉上还很快的时候就被判"停住"了
     * （用户 2026-11-01：「飞得很慢，而且很快就减速了」）。
     */
    fun atRest(y: Double, vy: Double, vx: Double, bottom: Double, mul: Double = 1.0): Boolean {
        val k = mul.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        return y >= bottom - 1 && abs(vy) < REST_VY * k && abs(vx) < REST_VX * k
    }
}

/**
 * 一碗白饭。纯状态：窗口归服务、行为归模块。
 *
 * **坐标 = 世界坐标**（见 [WorldBox] 与 PetOverlayService.worldBody）：源像素、
 * 以本体尺度为单位。分身换算到这个世界里会按自己的比例缩小，所以一碗饭对
 * 「本体和所有分身」是同一个位置；渲染进某个窗口时才乘那个窗口自己的尺度。
 */
class Rice(val id: Int) {
    var x = 0.0
        private set
    var y = 0.0
        private set
    var vx = 0.0
        private set
    var vy = 0.0
        private set

    /** 手指按住期间物理让位给手指。 */
    var dragging = false

    /** 1 = 满满一碗，0 = 吃得干干净净（视图按这个值画米堆高度）。 */
    var remaining = 1.0
        private set

    /** 贴地静止：宠物只走向停稳的碗。 */
    var settled = false
        private set

    private var right = 0.0
    private var bottom = 0.0

    /**
     * 碗在当前形象世界里的**放大系数**（默认 1.0 = 内置形象口径）。
     *
     * 碗的源尺寸是照内置形象定的；换到画布大得多的第三方形象上，同一个源尺寸会被
     * 压成几十像素（真机 Bug「饭碗极小」）。服务用 `基准尺/当前尺` 反算后塞进来。
     */
    var k = 1.0

    val width get() = WIDTH * k
    val height get() = HEIGHT * k

    val eaten get() = remaining <= 0.0
    val centerX get() = x + width / 2
    val centerY get() = y + height / 2

    /** 场地尺寸（与宠物引擎同一套换算，见 PetOverlayService.resizeEngine）。 */
    fun resize(width: Double, height: Double) {
        val cx = centerX
        val cy = centerY
        right = width.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        bottom = height.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        x = (cx - this.width / 2).coerceIn(0.0, right)
        y = (cy - this.height / 2).coerceIn(0.0, bottom)
    }

    fun placeAt(x: Double, y: Double) {
        if (x.isFinite()) this.x = x.coerceIn(0.0, right)
        if (y.isFinite()) this.y = y.coerceIn(0.0, bottom)
        settled = false
    }

    fun step(dt: Double, tiltX: Double, tiltY: Double, gravity: Double = 1.0,
             gravityMul: Double = 1.0): Boolean {
        if (dragging || dt <= 0.0) return false
        val next = RicePhysics.step(x, y, vx, vy, dt, right, bottom, tiltX, tiltY, gravity,
            gravityMul = gravityMul)
        x = next.x; y = next.y; vx = next.vx; vy = next.vy
        settled = RicePhysics.atRest(y, vy, vx, bottom, gravityMul)
        return next.bounced
    }

    fun dragTo(x: Double, y: Double) {
        if (x.isFinite()) this.x = x.coerceIn(0.0, right)
        if (y.isFinite()) this.y = y.coerceIn(0.0, bottom)
        settled = false
    }

    /** 松手：速度交给物理；[velocity] 为 null 就是「原地放下」（零初速由重力接手）。 */
    fun drop(velocity: DoubleArray?) {
        dragging = false
        settled = false
        if (velocity != null) {
            vx = velocity[0]
            vy = velocity[1]
        } else {
            vx = 0.0
            vy = 0.0
        }
    }

    fun bite(remaining: Double) {
        this.remaining = remaining.coerceIn(0.0, 1.0)
    }

    fun snapshot() = RiceSnapshot(id, x, y, settled, dragging, remaining)

    companion object {
        /** 碗在源像素里的大小：本体身体是 216×270，一碗饭约它一半宽。 */
        const val WIDTH = 120.0
        const val HEIGHT = 104.0

        /** 同屏最多几碗：够喂，也不至于把屏幕摆满。 */
        const val MAX_ACTIVE = 4
    }
}

/** 模块能看到的白饭快照——只读，模块据此决定走向哪一碗、吃到什么时候。 */
data class RiceSnapshot(
    val id: Int,
    val x: Double,
    val y: Double,
    val settled: Boolean,
    val dragging: Boolean,
    val remaining: Double,
) {
    val centerX get() = x + Rice.WIDTH / 2
    val centerY get() = y + Rice.HEIGHT / 2
    val eaten get() = remaining <= 0.0

    /**
     * 与世界坐标里的一个矩形相交（碰撞即食用的就是它，需求 5）。
     * 参数是那个实体的世界矩形：左上角 + 宽高。
     */
    fun overlaps(left: Double, top: Double, width: Double, height: Double): Boolean =
        x < left + width && x + Rice.WIDTH > left &&
            y < top + height && y + Rice.HEIGHT > top
}