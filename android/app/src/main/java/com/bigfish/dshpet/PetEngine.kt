package com.bigfish.dshpet

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh
import kotlin.random.Random

enum class PetMode { IDLE, TURN, MOVE, CLICK, DRAG, THROWN }

/**
 * `playClip()` 的结果（dsh236）。**故意不是 Boolean**：
 * "点了没反应"必须能区分原因，否则 UI 只能沉默、dump 也查不出来。
 *
 * 只用于 UI 选择文案与日志，别把它当状态机用。
 */
enum class PlayResult {
    /** 播了。 */
    OK,

    /** 桌宠处于暂停态（用户按了暂停 / 锁屏刚恢复）。 */
    PAUSED,

    /** 手指正按着/拖着它 —— 此时菜单本来就点不到，留作防御。 */
    DRAGGING,

    /** 正在抛掷飞行中。 */
    THROWN,

    /** id 不在当前形象的动画表里（例如形象刚被换掉/删掉）。 */
    UNKNOWN_CLIP,
}

/**
 * 上一次动作是**怎么结束**的（Bug-04 的「区分 finish 与 interrupt」）。
 *
 * 生气只在 [EndReason.FINISHED] 之后才允许演：被拖动、被菜单、被喂食打断、
 * 模块关闭一律记 [EndReason.INTERRUPTED]，直接回待机、不生气。
 */
enum class EndReason { NONE, FINISHED, INTERRUPTED }

/** 生气叠加态用的动画组名（角色包里的「点击回应-傲娇生气」，见 manifest 的 group=anger）。 */
const val ANGER_GROUP = "anger"

/**
 * 贴着左右墙时的**历史**最小逃离速度（源像素/秒）：用户 2026-10-18 的红牌 ——
 * 「碰到边缘时必须给一个反弹速度，绝对不能让它在角落里把速度耗成 0」。
 *
 * ⚠️ **`dsh295`（2026-12-02）起不再喂给 [PetEngine.settle]**：那条红牌只在"重力固定向下"的
 * 旧世界里成立；陀螺仪模式把重力一直横推，再叠加这个最小弹速就成了用户报的
 * 「到边缘后会自动把反弹」。现在 `minWallBounce = 0.0`，轻推靠墙停住、正常撞墙仍按
 * `RicePhysics.BOUNCE` 反弹。常量保留是因为 `RicePhysicsTest` 还引用它当"强踢"参数，
 * **不要再拿它去当 `minWallBounce`**。
 */
const val WALL_BOUNCE = 240.0

    /**
     * 撞顶的反弹系数（用户 2026-10-25：顶部是**边界线**，撞上要弹回来而不是焊住）。
     * 取 0.35 是为了「看得出弹了一下、但不会弹回半屏高」。
     */
    const val TOP_BOUNCE = 0.35

    /** 撞顶后的**最小**向下速度（引擎单位/秒）：保证肉眼立刻看到弹开，绝不粘住。 */
    const val TOP_MIN_BOUNCE = 60.0

/**
 * 重力横向分量超过这个值才允许改朝向（用户 2026-10-18 晚红牌要求「只靠重力方向决定
 * 向左走还是向右走」）：手机平放时加速度计噪声约 0.02~0.05，没有死区宠物会左右抽风。
 * 0.12 ≈ 7° 倾角。
 */
const val FACING_DEAD_ZONE = 0.12

/**
 * 状态栏下沿那条落脚面比可用区左右各宽出多少（源像素）：站在边缘时身体压不到面上会掉下去，
 * 留一点余量让它能贴边站住。纯数值、与屏幕尺寸无关（落脚面本身是按安全区动态算的）。
 */
const val TOP_LEDGE_MARGIN = 64.0

data class ThrowStep(val x: Double, val y: Double, val vx: Double, val vy: Double, val bounced: Boolean)

/** Source-pixel units, matching pet.physics.throw_step's public behavior. */
object ThrowMath {
    /**
     * 直线下落的一步（`tilt = 0, 1`）。实现只有一份——[RicePhysics.step]，
     * 宠物和白饭共用，倾斜只是把方向参数换个值。
     */
    fun step(x: Double, y: Double, vx: Double, vy: Double, dt: Double,
             right: Double, bottom: Double): ThrowStep {
        val step = RicePhysics.step(x, y, vx, vy, dt, right, bottom, 0.0, 1.0)
        return ThrowStep(step.x, step.y, step.vx, step.vy, step.bounced)
    }

    /**
     * 甩出去的速度：太慢就只是「原地放下」（返回 null）；否则软上限到 4800。
     * 宠物和白饭共用这一份规则（PC 侧对应 `pet/physics.py` 的
     * `DEAD_ZONE_SPEED` 与软膝限速）。
     *
     * [scaleK] = 基准尺/当前尺：**速度阈值和软上限都是源像素量**，必须反算。
     * 不反算的话，画布大的形象（scale 小）会在同一个屏幕速度下先被 4800 卡住
     * （软上限在源像素里咬得更狠），真机表现就是「甩不远、很快就减速」
     * —— 用户 2026-11-01 第 3 轮的核心反馈。
     */
    fun released(vx: Double, vy: Double, minimum: Double = 500.0, cap: Double = 4800.0,
                 scaleK: Double = 1.0): DoubleArray? {
        val k = scaleK.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
        val speed = hypot(vx, vy)
        if (!speed.isFinite() || speed < minimum * k) return null
        val top = cap * k
        val capped = top * tanh(speed / top)
        return doubleArrayOf(vx * capped / speed, vy * capped / speed)
    }
}

/** The service owns the clock; this model has no threads, Android calls, or I/O. */
class PetEngine(clips: List<ClipSpec>, private val random: Random = Random.Default) {
    private var groups = clips.groupBy { it.group }

    /**
     * 供按 id 精确取片（`playClip`）用：constructor 参数本身不是属性。
     *
     * ⚠️ **必须是 `var`，并在 [reloadClips] 里一起换掉**（dsh233 实测踩过）：
     * 热替换形象（把动作包并进内置形象）走的就是 `applySkin → engine.reloadClips(newClips)`，
     * 那时只更新了 [groups]。如果这里是 `val`，`allClips` 还停在旧的一份 ⇒ 引擎渲染正常、
     * 但 `playClip("<素材包独有 id>")` 一律返回 false，真机表现是**菜单里点动作没反应**
     * （日志 `menu action.play: clip refused: …`）。
     */
    private var allClips: List<ClipSpec> = clips

    private companion object {
        /**
         * 待机动画能被指挥打断的最短播放时间（秒）。每段动画都是 10 秒的片子，
         * 没有这个闸门，「饭来了就过去」会被拖到十秒以后。
         */
        const val INTERRUPT_IDLE = .6
    }
    var clip: ClipSpec = groups.getValue("idle").first()
        private set
    var mode = PetMode.IDLE
        private set
    var x = 0.0
        private set
    var y = 0.0
        private set
    var vx = 0.0
        private set
    var vy = 0.0
        private set

    /**
     * 上一个物理步的位置快照，配合 [PhysicsClock] 做渲染插值
     * （宪法第一部分第 2 条：物理 60Hz、渲染独立 + lerp）。
     *
     * 只有「同一步内 x 会变」的路径才需要它；凡是外部直接改写坐标的操作
     * （[placeAt]/[resize]/[restorePosition]）都必须调用 [snapInterpolation]，
     * 否则画面会在下一帧「回放」到旧位置。
     */
    private var prevX = 0.0
    private var prevY = 0.0
    var facingRight = false
        private set
    var paused = false
    var wander = true
    /** 220：甩出力度软上限（源像素/秒），服务按 `PetOptions.throwStrength` 下发。 */
    var throwSpeedCap = 4800.0
    /** 220：动画播放速率（1.0 = 原速）；只缩放姿态时钟，不缩放重力/物理步。 */
    var playbackSpeed = 1.0
    /**
     * 216：把 IDLE 片结束处的“自己掷 60/40”交给服务侧的四类调度器。
     *
     * 默认 false，保持旧行为（单测/没有服务时不会卡在等外部决策）。
     * 服务在每帧 [PetOverlayService.maybePlayIdleAction] 前把它置 true。
     */
    var ambientScheduler = false
    /** 一次 IDLE 片刚播完；由服务消费，**不是计时器**。 */
    private var idleCycleEnded = false
    private var right = 0.0
    private var bottom = 0.0
    private var elapsed = 0.0
    /**
     * 220：只服务画面帧选择的时钟。`elapsed` 继续做 sim/状态时长；
     * `animElapsed` 按 `playbackSpeed` 走，因此 2x 时只让 `fidx` 更快，
     * 不改变物理、重力、移动进度。
     */
    private var animElapsed = 0.0
    private var moveStart = 0.0
    private var moveTarget = 0.0
    private var pendingMove: ClipSpec? = null

    /** 这一次移动是被指挥的（喂食的趋近），不受「自由游走」开关拦截。 */
    private var commanded = false

    /** 还需要按住当前姿势多少秒（[holdPose]）。 */
    private var hold = 0.0

    /** 当前是否还"按着"某个姿势（闲置动作判定用：还按着就不算真闲着）。 */
    val poseHeld: Boolean get() = hold > 0.0

    /** 每组的洗牌轮换队列 + 上一段（dsh112，见 [pickRotating]）。 */
    private val rotation = HashMap<String, ArrayDeque<ClipSpec>>()
    private val lastPicked = HashMap<String, ClipSpec>()

    /**
     * 用户配置的「点击要播哪些段」（dsh124）。空 = 走内置 click 组轮换。
     *
     * 由服务在动作配置重新加载时写入（`PetEngine.clickClips`），引擎自己不认识配置文件。
     */
    var clickClips: List<String> = emptyList()

    /** 「点击」槽位的上一次选择了哪一段（自己记，不复用 group 的 `lastPicked`）。 */
    private var lastClickOverride: String? = null

    /** 当前形象的**全部**动作（只读，供 clickClips 校验 id 是否还存在）。 */
    private fun clips(): List<ClipSpec> = allClips
    val normalizedX get() = if (right > 0) (x / right).coerceIn(0.0, 1.0) else 0.0

    /**
     * 固定步长推进：先记快照再积分。帧循环按 [PhysicsClock] 给出的步数重复调用它，
     * 每步恒为 1/60 秒，所以 60/120/144Hz 的积分序列完全一致。
     */
    fun advanceFixed(stepSeconds: Double) {
        prevX = x
        prevY = y
        advance(stepSeconds)
    }

    /** 服务消费“一次待机片播完”的信号；返回一次后清掉。 */
    fun consumeIdleCycleEnd(): Boolean {
        if (!idleCycleEnded) return false
        idleCycleEnded = false
        return true
    }

    /** 该组除了 synthetic 兜底副本之外，是否还有真实素材。 */
    fun hasPlayableGroup(group: String): Boolean =
        groups[group]?.any { !it.synthetic } == true

    /**
     * 自主链的“漫游”落点（216）：从真实 move 素材里挑一段，按当前朝向/方向迈一步。
     * 与旧 `IDLE` 分支的 60/40 逻辑同源，但**只由服务侧四类调度器调用**。
     */
    fun wanderStep(): Boolean {
        if (mode != PetMode.IDLE || paused || !wander || right <= 0.0 || edgePinned || airborne) {
            return false
        }
        val animation = groups["move"]?.filter { !it.synthetic }?.random(random) ?: return false
        val direction = if (x < right * .2) 1 else if (x > right * .8) -1
        else if (random.nextBoolean()) 1 else -1
        moveStart = x
        moveTarget = (x + direction * animation.stride).coerceIn(0.0, right)
        pendingMove = animation
        commanded = false
        if ((moveTarget > x) != facingRight) {
            val turnClip = groups["turn"]?.filter { !it.synthetic }?.random(random)
            if (turnClip != null) enter(PetMode.TURN, turnClip)
            else {
                // 没有真实 turn 素材：不要拿 move 片冒充转向；直接定朝向再走。
                facingRight = moveTarget > x
                enter(PetMode.MOVE, animation)
            }
        } else enter(PetMode.MOVE, animation)
        return true
    }

    /**
     * 自主链的“转向”落点（216）：播 turn 组，**不翻 facing**。
     * 桌面版 `_enter_turn` 也不改 `sprite.facing`（朝向只跟移动目标/屏幕位置）；
     * 安卓没有 `inward_facing` 贴边闸门，这里是简化版，KDoc 记录差异。
     */
    fun turnInPlace(): Boolean {
        if (mode != PetMode.IDLE || paused || edgePinned || airborne) return false
        val animation = groups["turn"]?.filter { !it.synthetic }?.random(random) ?: return false
        pendingMove = null
        commanded = false
        enter(PetMode.TURN, animation)
        return true
    }

    /** 外部改写坐标后同步快照（防止插值回放旧位置）。 */
    private fun snapInterpolation() {
        prevX = x
        prevY = y
    }

    /**
     * 宪法第二部分第 1 条「旋转竞态」+ 第 2 条「重力参数化」：
     * 换坐标系（旋转/分屏）或改重力系数的**瞬间**必须清空旧惯性，
     * 否则宠物会带着上一套坐标里的 `vy` 冲过头，肉眼就是「转屏后飞出屏幕」。
     */
    fun clearInertia() {
        vx = 0.0
        vy = 0.0
        snapInterpolation()
    }

    /** 渲染用的 x（在 [alpha] 时刻）。拖动中不插值：手指就在这里，插值只会让它落后。 */
    fun visualX(alpha: Double): Double =
        if (mode == PetMode.DRAG) x else mix(prevX, x, alpha)

    /** 渲染用的 y（在 [alpha] 时刻）。 */
    fun visualY(alpha: Double): Double =
        if (mode == PetMode.DRAG) y else mix(prevY, y, alpha)

    private fun mix(from: Double, to: Double, alpha: Double): Double {
        val t = if (alpha.isFinite()) alpha.coerceIn(0.0, 1.0) else 1.0
        return from + (to - from) * t
    }
    val normalizedY get() = if (bottom > 0) (y / bottom).coerceIn(0.0, 1.0) else 0.0
    val frameIndex get() = ((if (clip.duration > 0.0) animElapsed % clip.duration else 0.0) *
        clip.fps).toInt().coerceIn(0, clip.frames - 1)

    /**
     * 220/221：**片结束与 hold 倍率共用同一个谓词，不许写两份。**
     * 视觉时钟管帧与非 MOVE 片结束；真实时钟管物理、位移曲线与 MOVE 结束。
     */
    private fun usesVisualClock(mode: PetMode): Boolean = mode != PetMode.MOVE

    /** 222：MOVE 恒 1x，避免帧循环/重解码；其余状态才吃播放速率。 */
    private fun effectivePlaybackSpeed(mode: PetMode): Double =
        if (usesVisualClock(mode)) playbackSpeed.coerceIn(0.1, 8.0) else 1.0

    private fun clipClockElapsed(mode: PetMode): Double =
        if (usesVisualClock(mode)) animElapsed else elapsed

    /**
     * 热切换形象：整组 clip 换掉，**位置 / 朝向 / 速度 / 模式一律保留**。
     *
     * 用户 2026-11-01 第 4 条原话：「切换位置：同意，原地变身，交给重力自然落地。不要飞回中间。」
     * 所以这里只动动画，不动 `x/y/vx/vy/facingRight/mode` —— 新形象接着旧姿态继续走。
     *
     * 当前播放的 group 若在新形象里不存在（比如包里没有 daze），退回 idle 重新起播；
     * [elapsed] 归零是必须的：新片的帧数/时长与旧的完全不同，沿用旧的播放位置会越界取帧。
     */
    fun reloadClips(clips: List<ClipSpec>) {
        val next = clips.groupBy { it.group }
        val idle = next["idle"]?.firstOrNull()
            ?: error("形象必须至少有一段 idle 动画")
        groups = next
        // 必须同步：[playClip] / 点击动作解析都是按 id 在 allClips 里找，
        // 只换 groups 会让"渲染正常、但新形象独有动作播不了"（见 allClips 的注释）。
        allClips = clips
        elapsed = 0.0
        animElapsed = 0.0
        hold = 0.0
        pendingMove = null
        clip = next[clip.group]?.firstOrNull() ?: idle
    }

    /** Parks the pet: used when the wander module is switched off mid-stride. */
    fun stopWandering() {        wander = false
        if (mode == PetMode.MOVE || mode == PetMode.TURN) idle()
    }

    /** Source-pixel placement, for a freshly spawned companion. */
    fun placeAt(bodyX: Double, bodyY: Double) {
        if (bodyX.isFinite()) x = clampX(bodyX)
        if (bodyY.isFinite()) y = clampY(bodyY)
        snapInterpolation()
    }

    /** Position-only separation from a collision that carried no usable impulse. */
    fun shift(dx: Double, dy: Double) {
        if (paused) return
        if (dx.isFinite()) x = clampX(x + dx)
        if (dy.isFinite()) y = clampY(y + dy)
    }

    /** A real collision hit: move, take the impulse, and let gravity take over. */
    fun nudge(dx: Double, dy: Double, dvx: Double, dvy: Double) {
        // 贴墙休息：碰撞挤开/别的宠物推它也不许动，否则半遮挡姿势一秒就散。
        if (edgePinned) return
        if (paused || mode == PetMode.DRAG) return
        shift(dx, dy)
        if (!vx.isFinite() || !vy.isFinite() || !dvx.isFinite() || !dvy.isFinite()) return
        vx += dvx
        vy += dvy
        facingRight = vx > 0
        if (mode != PetMode.THROWN) enter(PetMode.THROWN, pick("drag"))
    }

    /**
     * 引擎坐标系的右边界，也就是**身体左边缘的合法最大值**。
     *
     * 它不是屏幕像素宽度：窗口固定成 unionCrop 外壳后，世界坐标要除以渲染缩放
     * （1080 / 1.2444 ≈ 868），再减掉身体宽（216），才是 651.857。
     * 任何「拿 safe.width 当右边界」的判定都会永远够不到真正的右墙。
     */
    val rightEdge: Double get() = right

    /**
     * 允许的**最小** y（引擎坐标）。`0` = 允许飞进状态栏/挖孔区。
     *
     * 用户 2026-10-25 三号问题：默认要把顶部活动区压在状态栏下方，否则宠物
     * 飞进挖孔区就再也拖不出来。数值由服务按**动态测得的**状态栏高度 ÷ 渲染缩放
     * 喂进来，源码里不出现任何像素常量（项目红线）。
     */
    var topLimit: Double = 0.0
        private set

    /** 服务在安全区/开关变化时调用；越界时立刻把宠物夹回可用区。 */
    fun setTopLimit(value: Double) {
        topLimit = if (value.isFinite()) value.coerceAtLeast(0.0) else 0.0
        if (y.isFinite()) y = clampY(y)
    }

    /** y 的唯一夹取入口：下界是顶部活动区、上界是地板线。 */
    private fun clampY(value: Double): Double {
        val hi = bottom.coerceAtLeast(0.0)
        val lo = topLimit.coerceIn(0.0, hi)
        return if (value.isFinite()) value.coerceIn(lo, hi) else lo
    }

    /**
     * 吸附时允许身体探出屏幕的最大距离（引擎坐标）。`0` = 不许越界（旧行为）。
     *
     * 用户 2026-10-25 追加需求「半沉浸出界」：吸在墙上时本体要有一半在屏外，
     * 而不是被大外壳的留白顶得离边缘老远。窗口本身带 `FLAG_LAYOUT_NO_LIMITS`，
     * 透明区飞出屏幕不影响任何东西；触摸区由 `contentInsets` 收缩到可见精灵，
     * 屏内那半边仍然点得到，所以不会「找不回来」。
     */
    var edgeOverhang: Double = 0.0

    /**
     * 正贴着墙休息（吸附中）。服务在吸附成功后置真、宠物被拖动/点击时置假。
     *
     * 与 [physicsSuspended] 的分工：后者只停重力，游走模块照样能把它领走；
     * 这个标志连 MOVE 位移一起冻住，才算真正「吸在墙上」。
     */
    var edgePinned: Boolean = false
        set(value) {
            field = value
            // ★ 死规②的锚点必须在这里记，不能只记在 settleAtWall 里：
            //   任何把 edgePinned 置真的路径（吸附、重挂载恢复、测试直接设）都要有锚点，
            //   否则硬锁会把 x 拉回 0（曾把宠物从 -108 拽到屏幕中间）。
            if (value) pinnedX = x
        }

    /**
     * 吸附态下被锁死的 X 锚点（项目三期第 2 条死规②）。
     *
     * 「吸附态下，桌宠根节点 X 轴坐标必须锁定为吸附边缘常量……绝不能因为动画
     * 形变导致桌宠脱离贴边位置。」
     *
     * 每帧强制回写，而不是"指望别人别动它"。
     */
    private var pinnedX = 0.0

    /** settle 被调用的次数（诊断用，dump 里看 `sim=`）。 */
    var simTicks: Long = 0L
        private set

    /** x 的唯一夹取入口：正常是 `[0, right]`，开了越界吸附后放宽 [edgeOverhang]。 */
    private fun clampX(value: Double): Double {
        val hi = right.coerceAtLeast(0.0)
        val over = (edgeOverhang.takeIf { it.isFinite() && it > 0.0 } ?: 0.0).coerceAtMost(hi)
        return if (value.isFinite()) value.coerceIn(-over, hi + over) else 0.0
    }

    fun resize(width: Double, height: Double, body: SourceBox? = null) {        val rx = normalizedX; val ry = normalizedY
        right = width.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        bottom = height.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        if (body != null) {
            bodyWidth = body.width.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
            bodyHeight = body.height.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        }
        restorePosition(rx, ry)
        snapInterpolation()
        if (mode == PetMode.MOVE || mode == PetMode.TURN || mode == PetMode.DRAG) idle()
    }

    /**
     * 身体尺寸（世界坐标源像素）：脚底 = `y + bodyHeight`，落脚面的水平重叠用 [bodyWidth]。
     * 由 [resize] 从素材的 body_box 带进来；没带进来（分身早期、单测）时落脚面自动失效，
     * 行为退回「只有世界底边」的旧路径。
     */
    var bodyWidth = 0.0
        private set
    var bodyHeight = 0.0
        private set

    /**
     * 场景里的落脚面（世界坐标）。服务按**每台设备的安全区**动态算出来再塞进来，
     * 业务代码不写死任何屏幕尺寸；空列表 = 只有世界底边（与改造前完全一致）。
     */
    var supports: List<Support> = emptyList()

    /**
     * 重力反算系数 = 基准尺/当前尺（内置 = 1.0）。世界单位是源像素，不反算的话
     * 换个画布大的形象，同一套重力常量视觉上就变成「慢吞吞」（用户 2026-11-01 第 2 条）。
     */
    var gravityMul = 1.0

    /**
     * 这一帧脚下的「地板线」（引擎口径 = 允许的最大 y）。
     *
     * 引擎的 y 是**身体顶**，所以脚底 = y + bodyHeight、世界地面线 = bottom
     * （对应脚底 bottom + bodyHeight）。有落脚面时把它换成 effectiveFloor 的等高线，
     * 于是 [RicePhysics.step] 原封不动就把宠物放在面上——踩面、滑下边缘、砸在面上
     * 全都靠这一处换算，不需要第二套碰撞。
     */
    private fun floorLine(): Double {
        if (supports.isEmpty() || bodyHeight <= 0.0) return bottom
        val surface = Supports.effectiveFloor(
            feetY, x, x + bodyWidth, supports, bottom + bodyHeight)
        return surface - bodyHeight
    }

    /** 脚底的世界 y（`worldBody(pet).feetY` 同一口径）。 */
    val feetY get() = y + bodyHeight

    /** 这一帧脚下的地板线（引擎口径），给 dump 用：< [bottom] 就说明正踩在落脚面上。 */
    val floorY get() = floorLine()

    /** 世界底边（引擎口径的地板线），给 dump 做对照。 */
    val worldBottom get() = bottom

    fun restorePosition(normalizedX: Double, normalizedY: Double) {
        x = (normalizedX.takeIf { it.isFinite() } ?: .7).coerceIn(0.0, 1.0) * right
        y = clampY((normalizedY.takeIf { it.isFinite() } ?: 1.0).coerceIn(0.0, 1.0) * bottom)
        snapInterpolation()
    }

    private fun pick(group: String) = groups.getValue(group).random(random)

    /**
     * **洗牌轮换队列**（dsh112）：每组动画一份，洗好一轮按序取，取完再洗。
     *
     * 为什么不是纯随机：`click` 组有 4 段「点击回应」（挥手/害羞/跃动/挠痒），
     * 纯 `random()` 会出现连点三次同一段——用户感知就是「只有一个动作」。
     * 洗牌保证**一轮之内每段都播到**，并且新一轮的第一段不与上一段重复
     * （同组段数 ≥2 时）。只有 1 段的组（idle/move 之外的多数组）直接返回，
     * 不建队列、不洗牌。
     */
    private fun pickRotating(group: String): ClipSpec? {
        val pool = groups[group] ?: return null
        if (pool.isEmpty()) return null
        if (pool.size == 1) return pool.first()
        val queue = rotation.getOrPut(group) { ArrayDeque() }
        if (queue.isEmpty()) {
            val order = pool.shuffled(random).toMutableList()
            val previous = lastPicked[group]
            if (previous != null && order.first() === previous) {
                // 新一轮开头撞上一轮结尾 → 和第二个换位，避免「同一段连着播」。
                order[0] = order[1].also { order[1] = order[0] }
            }
            queue.addAll(order)
        }
        return queue.removeFirst().also { lastPicked[group] = it }
    }
    private fun enter(next: PetMode, animation: ClipSpec) {
        mode = next; clip = animation; elapsed = 0.0; animElapsed = 0.0
    }
    private fun idle() {
        val wasIdle = mode == PetMode.IDLE
        vx = 0.0; vy = 0.0; pendingMove = null; commanded = false; hold = 0.0
        // dsh237：菜单姿态覆盖期间，"待机"就是那段悬空反馈（循环播，不是定格）。
        enter(PetMode.IDLE, menuPose ?: pick("idle"))
        // 216/217：非待机动作刚结束也发一次信号，服务可在同一帧直接掷下一类，
        // 不再先白播一整段 idle。真正的 idle 循环结束由下面的 IDLE 分支负责。
        if (ambientScheduler && !wasIdle) idleCycleEnded = true
    }

    /**
     * **测试缝**：只切模式、不换贴图，用来驱动「进入某个状态」。
     *
     * 生产路径永远走 `enter()`（它必须同时换 clip）；这里存在只是因为
     * `mode` 是 `private set`，而互动池的触发点测试需要精确地造出 IDLE↔MOVE 这种跳变，
     * 否则只能靠 `advance()` 的随机游走，用例会变成偶发红。
     */
    internal fun enterModeForTest(next: PetMode) {
        if (mode == next) return
        mode = next
        elapsed = 0.0
    }
    fun click() {
        // 点击是**减压互动**（用户 2026-10-24 拍板「点击必须是减压互动，不允许生气」）：
        // 生气中被打一下就收尾，改演日常回应，不算 finish。
        interruptAnger()
        // dsh109：贴墙态下点击**不解吸**。用户原话「ATTACHED 标记不可侵犯 —— 在 MENU 打开、
        // 以及通过菜单触发 EAT 等动作的整个周期内，绝对不允许清除 ATTACHED 标记」。
        // 点击只是原地回应一下，宠物应该继续挂在墙上（倾斜角/锁 X 都不变）。
        if (!edgePinned) resumePhysics()
        vx = 0.0; vy = 0.0; pendingMove = null; commanded = false; hold = 0.0
        // 227：点击时清掉待处理的“待机片结束”信号。226 真机根因是四类掷骰在点击后
        // 立刻用 idleCycleEnded 把 click 覆盖成 random；这里不要再用 group 过滤拒绝
        // 用户合法的自定义 click 槽位。
        idleCycleEnded = false
        val configured = clickClips.filter { id -> allClips.any { it.id == id } }
        if (configured.isNotEmpty()) {
            val pool = configured.shuffled(random)
            val next = pool.firstOrNull { it != lastClickOverride } ?: pool.first()
            lastClickOverride = next
            val spec = allClips.first { it.id == next }
            enter(PetMode.CLICK, spec)
            return
        }
        // dsh112：点击改用**洗牌轮换**取片（用户原话「内置素材的 5 段 click，改成随机轮换抽取，
        // 绝不能只播第一段」）。实测真内置包 click 组是 4 段（挥手/害羞/跃动/挠痒），
        // 原来走 `random()`——不是"只播第一段"，而是**会连着抽中同一段**，观感同样单调。
        enter(PetMode.CLICK, pickRotating("click") ?: pick("click"))
    }

    /**
     * 手指按下了：停物理、摁住宠物，但**姿势和窗口尺寸一个字都不许动**（用户 2026-10-24 方案 A）。
     *
     * 为什么不能在这里换 drag 贴图：窗口矩形=当前 clip 的外接框，idle 252×274 → drag 264×308，
     * 一换就是一次跨进程 `updateViewLayout`（尺寸变了要重分配绘制缓冲）。手指刚按下就付这笔钱，
     * 表现就是「按下卡一下」。而且按下多半只是想点它或长按出菜单，本来就不该摆「被拎起」的姿势。
     *
     * 注意**不走 [enter]**：enter 会把 `elapsed` 归零，按住时待机呼吸动画会跳一下。
     * 这里只改模式，贴图与动画进度原样保留，真正的换贴图留给 [startDragPose]。
     */
    fun beginDrag() {
        interruptAnger()
        // dsh109（用户真机 Bug 1/2 的根因）：手指按下**不解吸、也不解挂**。
        //
        // 按下这一下既可能是「点一下宠物」，也可能是「长按唤菜单」——两条路都不许破坏
        // ATTACHED。旧实现在这里就 `edgePinned = false`，于是：长按出菜单后标记已经没了，
        // 菜单一关（unfreezeMenuPets 见到 !edgePinned）就真解挂 → 宠物从墙上掉下来；
        // 菜单开着点一下宠物 → 同样被解吸。
        // 真正的解吸推迟到 [startDragPose]（越过 slop、确认是在拖拽）。
        if (!edgePinned) resumePhysics()
        vx = 0.0; vy = 0.0; pendingMove = null; commanded = false; hold = 0.0
        mode = PetMode.DRAG
    }

    /**
     * 手指移动越过 `scaledTouchSlop`、确认真的在拖了：这时才换成 drag 姿势。
     *
     * 这是整个拖拽里**唯一**一次换贴图/改窗口尺寸，发生在手指已经动起来之后，
     * 视觉上被运动掩盖，不会再表现为「顿一下」。
     */
    fun startDragPose() {
        if (mode != PetMode.DRAG) return
        // dsh109：只有「越过 slop、确认是在拖」才允许解吸。手指按下那一下可能只是点击
        // 或长按唤菜单，那两条都不许动 ATTACHED（见 [beginDrag]）。
        if (edgePinned) {
            edgePinned = false
            resumePhysics()
        }
        enter(PetMode.DRAG, pick("drag"))
    }
    fun cancelDrag() { if (mode == PetMode.DRAG) idle() }
    fun dragTo(bodyX: Double, bodyY: Double) {
        if (mode != PetMode.DRAG) return
        if (bodyX.isFinite()) x = clampX(bodyX)
        if (bodyY.isFinite()) y = clampY(bodyY)
    }
    fun release(velocityX: Double, velocityY: Double) {
        if (mode != PetMode.DRAG) return
        val thrown = if (paused) null else
            ThrowMath.released(velocityX, velocityY, cap = throwSpeedCap, scaleK = gravityMul)
        if (thrown == null) { idle(); return }
        vx = thrown[0]
        vy = thrown[1]
        facingRight = vx > 0
        enter(PetMode.THROWN, pick("drag"))
    }

    /**
     * 抛掷眩晕的剩余秒数（用户定 1.5s，见 [Dizzy]）。被扔出去**落地**那一刻开始，
     * 期间横向迅速减速、窗口做衰减摇摆；落地本身仍然是 [PetMode.IDLE]。
     */
    var dizzy = 0.0
        private set

    /** 眩晕已经过了多久（服务按它算摇摆位移）。 */
    val dizzyElapsed get() = (Dizzy.SECONDS - dizzy).coerceAtLeast(0.0)

    /** 抛掷结束的收尾：回到待机 + 触发眩晕。*/
    private fun land() {
        idle()
        dizzy = Dizzy.SECONDS
    }

    /** 正被手指按住：喂食等行为要能被拖动打断（需求 5）。 */
    val isDragged get() = mode == PetMode.DRAG

    /** 正在自己动（走 / 转身 / 飞）：模块不要在同一帧再插一脚。 */
    val isMoving get() = mode == PetMode.MOVE || mode == PetMode.TURN || mode == PetMode.THROWN

    /** 正被 [holdPose] 按住一个姿势。 */
    val isHolding get() = hold > 0.0

    /**
     * 悬在**脚下的地板线**之上（源像素）。
     *
     * 判据是 [floorY] 而不是世界底边：站在落脚面（状态栏下沿、以后的灵动岛）上的宠物
     * 脚底正贴着面，它**不是**悬空——否则它会一直被当成半空的宠物（护头姿势退不掉）。
     *
     * `bottom > 0` 这一半**不是**"离地"，是**世界尺寸有效性闸门**：[bottom] 由
     * [resize] 从窗口高度写入，还没 resize 时它是 0，此时 [floorY] 也等于 0，
     * 若只看 `y < floorY - .5` 就会把"世界还没建好"误判成"悬空"（真机首帧会撞到）。
     * ⇒ 删这个条件前先确认 resize 一定先于第一帧 advance 跑过。
     */
    val airborne get() = bottom > 0.0 && y < floorY - .5

    /**
     * 需求 2：**在空中且在下坠**（被甩出去、或从半空滑落）——渲染层据此触发
     * 「保护头部」姿势：缩成一团、怕头着地，落地静止后再展开。
     *
     * 桌宠只横向走动，所以「被扔出去」和「从半空滑落」是它仅有的两种会头着地的
     * moment；按住拖动时不算（手指托着它，它不怕）。
     */
    val guarding: Boolean
        get() = when {
            paused || mode == PetMode.DRAG -> false
            mode == PetMode.THROWN -> true
            else -> airborne && vy > PetOrientation.FALL_SPEED
        }

    /**
     * 朝 [targetX]（身体左沿的目标，源像素）迈一步——喂食模块用它把宠物叫到碗边。
     *
     * 只在待机或正在转身时接受指挥，而且待机已经播了 [INTERRUPT_IDLE] 秒才肯被打断：
     * 每段动画都是 10 秒的片子，不设这个闸门，「饭来了就过去」会被拖到十秒以后。
     * 迈步固定用迈幅最大的那段 move（左转奔跑），长距离也走得像个样子。
     */
    fun approachStep(targetX: Double): Boolean {
        // 贴墙休息期间不许被模块领走（分身同样适用：用户 2026-10-25 说它「还在用旧逻辑」，
        // 根因就是松手后伴随模块立刻让别的小鲸鱼走开/挤开，吸附一帧就散了）。
        if (edgePinned) return false
        if (paused || hold > 0.0 || right <= 0.0 || !targetX.isFinite()) return false
        when (mode) {
            PetMode.TURN -> Unit
            // 闸门跟着片子长度走：10 秒的待机等 .6 秒，短的测试片不必干等。
            PetMode.IDLE -> if (elapsed < min(INTERRUPT_IDLE, clip.duration * .5)) return false
            else -> return false
        }
        val distance = abs(targetX - x)
        if (distance <= 1.0) return false
        val animation = groups["move"]?.maxByOrNull { it.stride } ?: return false
        moveStart = x
        moveTarget = (x + if (targetX > x) distance else -distance).coerceIn(0.0, right)
        pendingMove = animation
        commanded = true
        if ((moveTarget > x) != facingRight) enter(PetMode.TURN, pick("turn"))
        else enter(PetMode.MOVE, animation)
        return true
    }

    /**
     * 播一个**按 clipId 指定**的动作姿势（dsh115 状态自定义动作）。
     *
     * 与 [holdPose] 的区别：`holdPose` 按"组"取片（喂食/生气用），这里按**具体 id** 取——
     * 用户在设置里绑的就是某一个动作（例如「长时间待机吃白饭」），不能随机换成同组别的段。
     * 时长按该片自身长度（- 跳过的起手段 + 0.25 秒余量），播完自然回待机。
     *
     * 任何找不到该 id / 正在拖拽 / 已暂停的情况都返回 false，由调用方继续待机。
     */
    /**
     * 播一段指定动画（长按菜单/试播按钮走这里）。
     *
     * ★ dsh236：**返回拒绝原因，不再返回 Boolean**。用户 2026-11-21 的问题 2 里
     * "有一部分动作首次播放无响应"排查到最后发现：`false` 这个返回值**把三种完全不同的原因
     * 混成一个"没反应"** —— 暂停中 / 正在拖动 / id 不存在。调用方无法说人话，用户只能看见
     * "点了没动"。现在把原因带出去，UI 层就能各说各的（且 dump/日志里能区分）。
     */
    fun playClip(clipId: String, skipSeconds: Double = 0.0): PlayResult {
        if (paused) return PlayResult.PAUSED
        if (clipId.isBlank()) return PlayResult.UNKNOWN_CLIP
        if (mode == PetMode.DRAG) return PlayResult.DRAGGING
        if (mode == PetMode.THROWN) return PlayResult.THROWN
        val animation = allClips.firstOrNull { it.id == clipId } ?: return PlayResult.UNKNOWN_CLIP
        val start = if (skipSeconds.isFinite() && skipSeconds > 0.0) {
            skipSeconds.coerceIn(0.0, (animation.duration - 1.0 / animation.fps).coerceAtLeast(0.0))
        } else 0.0
        // 0.25 秒余量与进食同一口径（`FeedingModule.POSE_SLACK`）：引擎比调用方多按一会儿，
        // 避免"掐着最后一帧"收尾导致偶发停在末帧。hold 的倍率与片结束共用
        // usesVisualClock 谓词：非 MOVE 用视觉片长，MOVE 用真实片长。
        val visualHold = usesVisualClock(PetMode.CLICK)
        val clipSeconds = if (visualHold) {
            (animation.duration - start) / effectivePlaybackSpeed(PetMode.CLICK)
        } else {
            animation.duration - start
        }
        hold = clipSeconds.coerceAtLeast(1.0 / animation.fps) + .25
        commanded = false
        vx = 0.0; vy = 0.0; pendingMove = null
        enter(PetMode.CLICK, animation)
        elapsed = start
        animElapsed = start
        return PlayResult.OK
    }

    /**
     * 按住一个姿势 [seconds] 秒（喂食吃完之后的「生气」、以及进食本身就是它）。
     * [clipId] 为空时随机取该组一段动画。这些片子本身长达 10 秒，所以姿势必须
     * 能「按住」，否则一帧就过去了。
     *
     * [skipSeconds] 跳过片头的静止段：实测角色包里几段片子的头 0.7 秒几乎不动
     * （起手/淡入），而「吃一口」只按住 2.8 秒——不跳过去，三分之一的时间在看静止。
     */
    fun holdPose(group: String, seconds: Double, clipId: String? = null,
                 skipSeconds: Double = 0.0): Boolean {
        if (paused || !seconds.isFinite() || seconds <= 0.0) return false
        val pool = groups[group] ?: return false
        val animation = clipId?.let { wanted -> pool.firstOrNull { it.id == wanted } }
            ?: pickRotating(group) ?: pool.random(random)
        hold = seconds
        commanded = false
        enter(PetMode.CLICK, animation)
        if (skipSeconds.isFinite() && skipSeconds > 0.0) {
            // 至少留一帧，跳过整段就成了「定格在最后一帧」。
            val latest = (animation.duration - 1.0 / animation.fps).coerceAtLeast(0.0)
            elapsed = skipSeconds.coerceIn(0.0, latest)
            animElapsed = elapsed
        }
        return true
    }

    /**
     * 某组动画一段的**片长（秒）**，供模块按真实动画长度安排时长（dsh111）。
     *
     * 为什么需要：进食的 `holdPose(…, 2.65)` 是按「吃白饭 2.4 秒」写死的常量，
     * 而真素材里 241 帧的序列帧长达 10 秒——按住 2.65 秒就等于把动画腰斩在四分之一处。
     * 有了这个查询口，喂食模块可以「播完整的这一段」而不是赌一个固定秒数。
     *
     * [clipId] 为空时取该组第一段（与 [holdPose] 的随机口径不同：时长要可预期，不能随机）。
     * 返回 null = 没有这一组/这一段。
     */
    fun groupClipSeconds(group: String, clipId: String? = null): Double? {
        val pool = groups[group] ?: return null
        val animation = clipId?.let { wanted -> pool.firstOrNull { it.id == wanted } }
            ?: pool.firstOrNull()
        return animation?.takeIf { it.duration.isFinite() && it.duration > 0.0 }?.duration
    }

    /**
     * 屏幕坐标系下的重力方向（默认 `0, 1` = 正下方）。手机倾斜联动（需求 5）
     * 的接线点；没接传感器时就是正中向下，行为与以前完全一致。
     */
    var tiltX = 0.0
    var tiltY = 1.0

    /**
     * 非拖拽状态下都受重力：**悬浮状态会自己结束**（需求 5 的修正）。
     *
     * 桌宠只横向走动，y 只有拖拽/抛掷会改——一旦被扔到半空、或被分身挤到半空，
     * 就会永远停在那里（真机反馈的「卡半空、下不来也吃不到地上的饭」）。
     * 这里让它在任何非拖拽状态都被重力拉回地板线；倾斜手机时还会往低的一侧滑。
     *
     * THROWN 自带积分、DRAG 归手指，两者不在这里动。
     */
    /**
     * 物理挂起（Bug-01）：进食（Eating）期间临时让位给姿势动画。
     *
     * 只影响 [settle] 的输入，**绝不动** [RicePhysics] 的 GRAVITY / BOUNCE 常量
     * （红线：不许改写物理引擎核心）；退出进食就原样恢复。
     */
    var physicsSuspended = false
        private set

    fun suspendPhysics() {
        physicsSuspended = true
        // 用户 2026-10-24（空中喂食）：挂起必须**当场**生效，不能等下一帧 settle ——
        // 否则「切进吃食姿势的那一帧」重力还在加速，画面会闪一下。
        vx = 0.0
        vy = 0.0
    }

    /**
     * 恢复物理。
     *
     * **贴墙态一律拒绝**（dsh108 Bug 1 的唯一闸门）。贴墙的"冻住"就是靠
     * `physicsSuspended` 实现的（[settle] 首句 `if (physicsSuspended) { holdStill(); return }`），
     * 所以任何一次无脑 `resumePhysics()` 都等于当场把它从墙上放下来。
     * 历史上踩过：菜单关闭时对 `menuFrozen` 全体 `resumePhysics()` —— 吸附态点"喂食"，
     * 菜单一关宠物就从墙上掉下来（用户 2026-11-07 报的 Bug 1）。
     *
     * 要真正解挂贴墙态，必须先 [edgePinned] = false 再调用（见 [releaseFromTop]、
     * 服务里的解吸路径）；这条顺序由本函数强制，调用方顺序写反也不会掉下来。
     */
    fun resumePhysics() {
        if (edgePinned) return
        physicsSuspended = false
    }

    /**
     * **菜单姿态覆盖**（dsh237，用户 2026-11-21 的新口径：菜单开着**不冻结**）。
     *
     * 用户原话：「长按桌宠呼出菜单时，桌宠**不冻结**，而是**播放"被鼠标拖拽悬空反馈"**」。
     * 他为了「**保住移动的原汁原味**」专门否掉了"菜单期间把宠物钉在原地"那条路。
     *
     * 语义（**别和 [hold] 混**）：
     * - 这是「这段时间把这段动画**当 idle 循环播**」，**不是**"冻在某一帧"；
     * - 只替换 **IDLE 态**的底片：MOVE/TURN 保持自己的走路/张望动画（这正是"移动的原汁原味"）；
     *   CLICK/DRAG/THROWN/EAT 也照旧覆盖它，随时能被互动打断；
     * - 物理、重力、漫游判定**全部照常跑**（旧实现 `menuHold` 整帧闸门已退休）。
     *
     * ⚠️ 用户否掉的正是"定格"：「单次定格会像卡住」—— **所以这里必须循环**
     * （IDLE 片播完回到 [idle] 时又会取到这段，见 [idle]）。
     */
    var menuPose: ClipSpec? = null
        private set

    /**
     * 设置/清除菜单姿态覆盖。传 `null` = 恢复普通待机片。
     *
     * 入口只在服务侧的菜单会话（`enterMenuSession` / `exitMenuSession`），幂等：
     * 同一段重复设置**不重置播放进度**（否则菜单每帧重设一次就会把它钉在第 0 帧）。
     */
    fun setMenuPose(clip: ClipSpec?) {
        val previous = menuPose
        menuPose = clip
        if (mode != PetMode.IDLE) return
        // 只在"确实换了片"时重开，避免重复调用把循环播放重置到第 0 帧。
        if (previous?.id == clip?.id) return
        enter(PetMode.IDLE, clip ?: pick("idle"))
    }

    /**
     * **最高优先级复位**（dsh110，用户死命令：「看门狗必须是最高优先级，只要超时，
     * 强制解除所有冻结，并 transitionTo(IDLE)」）。
     *
     * 不管当前叠了哪些冻结（进食 `suspendPhysics`、姿势 `hold`、
     * 生气 `angerLeft`、命令式走动 `commanded`），一律清掉并回待机；
     * 菜单姿态覆盖 `menuPose` 也一起清（dsh237：菜单不再冻结，但姿态仍要复位）。
     * 贴墙态复位后**仍然是挂起**（继续吸在墙上），非贴墙态恢复正常物理。
     *
     * 用途：进食看门狗超时、以及任何"明明该结束却僵住"的兜底。它必须是幂等的，
     * 多调几次不会把贴墙宠物从墙上放下来。
     */
    fun forceIdle() {
        menuPose = null
        interruptAnger()
        hold = 0.0
        vx = 0.0
        vy = 0.0
        pendingMove = null
        commanded = false
        idle()
        if (edgePinned) suspendPhysics() else resumePhysics()
        snapInterpolation()
    }

    /**
     * 屏幕旋转/可用区突变时把动量收掉（Bug-06）：不回弹、不施力，只把速度清零并把坐标
     * 夹回当前边界——否则宠物和白饭会顺着**旧方向**继续滑，看起来像被甩出屏幕。
     */
    fun freezePhysics() {
        vx = 0.0
        vy = 0.0
        x = clampX(x)
        val floor = floorLine().takeIf { it.isFinite() } ?: bottom
        y = y.coerceIn(topLimit.coerceAtMost(max(0.0, floor)), max(0.0, floor))
    }

    /**
     * 贴墙落定（P4 模块 1 的收尾）。
     *
     * 吸附判定发生在 `release()` **之后**——那时模式已经是 THROWN、带着抛掷速度。
     * 只把坐标挪到墙上是不够的：下一帧积分立刻把它带走，倾斜连一帧都活不到。
     * 所以这里同时清动量、回待机，让「贴墙」是一个稳定态而不是瞬间姿态。
     */
    fun settleAtWall(bodyX: Double) {
        placeAt(bodyX, y)
        // 死规②的锚点：记录**落定后**的实际 x（placeAt 内部会 clampX，
        // 所以要读回来，不能用传进来的 bodyX）。
        pinnedX = x
        vx = 0.0
        vy = 0.0
        // ⚠️ 这一行是整个"菜单冻结"体系的历史支点：它把 DRAG 转成 IDLE，让重力接管。
        // 2026-10-25 用 suspendPhysics() 冻住了它的后果；2026-11-21 删冻结时没删它，
        // 导致"空中长按呼出菜单 → 宠物掉下去"的回归。现在改由 menuPose 冻 y 兜住。
        // 动这一行之前先看 PetEngine.settle() 的 menuPose 分支，两处必须同时成立。
        if (mode == PetMode.THROWN || mode == PetMode.DRAG) idle()
    }

    /**
     * 从灵动岛放出来（用户 2026-10-25 顶部死锁的另一半）。
     *
     * 光 `resumePhysics()` 不够：宠物停在顶部边界、`vy` 为 0，靠重力从 0 加速会
     * 有一小段「不动」的观感。这里给一个**向下的微小初速度**（用户建议的 vy≈10），
     * 让它立刻「掉」出来；同时清掉贴墙 pin，否则边缘吸附的冻结会把它继续按在原地。
     */
    fun releaseFromTop(downSpeed: Double = 10.0) {
        // 先解 pin 再解挂（dsh108）：`resumePhysics()` 现在对贴墙态是 no-op，
        // 顺序写反会让它永久挂在顶边——正是 2026-10-25 那个"死锁"的复发形态。
        edgePinned = false
        resumePhysics()
        vx = 0.0
        vy = if (downSpeed.isFinite()) downSpeed.coerceAtLeast(0.0) else 10.0
        if (mode == PetMode.THROWN || mode == PetMode.DRAG) idle()
    }

    /** 上一次动作的收尾原因（finish / interrupt），见 [EndReason]。 */
    var lastEnd = EndReason.NONE
        private set

    /** 生气叠加态还剩多少秒（0 = 没在生气）。 */
    var angerLeft = 0.0
        private set

    val isAngry get() = angerLeft > 0.0

    /**
     * 进入**生气叠加态**（Bug-04）：临时表情/短动作，不是新的常驻主状态——
     * 底层仍然是 `CLICK` + 按住姿势，超时就回待机，任何打断都立刻收尾。
     *
     * @param fromCollision 是否由**碰撞**触发。项目三期第 2 条死规：
     *   「边缘吸附期间，碰撞检测绝对不允许触发生气叠加态（碰撞事件对情绪引擎静默）」。
     *   吸附时该参数为 true 会被直接拒绝；喂食/闲置这些**用户主动或定时**来源
     *   不传这个参数，吸附时照常生效。
     *
     *   为什么不在 settle 里直接跳过碰撞检测就够了：吸附态确实冻结物理、走不到碰撞，
     *   但那是**间接**保证。将来若有人给吸附态加"沿墙滑动"或恢复碰撞，这条守卫才是兜底。
     */
    fun anger(seconds: Double, clipId: String? = null, fromCollision: Boolean = false): Boolean {
        if (paused || !seconds.isFinite() || seconds <= 0.0) return false
        if (fromCollision && edgePinned) return false
        if (!holdPose(ANGER_GROUP, seconds, clipId)) return false
        angerLeft = seconds
        return true
    }

    /** 打断生气（拖动/菜单/喂食打断/模块关闭）：立刻收尾，记 interrupt，不算 finish。 */
    fun interruptAnger() {
        if (angerLeft <= 0.0) return
        angerLeft = 0.0
        lastEnd = EndReason.INTERRUPTED
        if (mode == PetMode.CLICK) idle()
    }

    /** 生气到点自然结束：计时清零、回待机，记 finish。 */
    private fun tickAnger(dt: Double) {
        if (angerLeft <= 0.0) return
        angerLeft = (angerLeft - dt).coerceAtLeast(0.0)
        if (angerLeft > 0.0) return
        hold = 0.0
        lastEnd = EndReason.FINISHED
        if (mode == PetMode.CLICK) idle()
    }

    /**
     * 进食期间的「按住在原地」：不施加重力、不做反弹（[RicePhysics.step] 整个不参与）。
     *
     * **用户 2026-10-24 回炉（问题 2）**：速度**硬置 0**，不再做指数平滑。平滑每帧只乘一个
     * 衰减系数，残余速度在真机上就是「已经贴地了还在慢慢蹭」。硬置 0 只改速度不改坐标，
     * 所以位置不会跳；若那一刻还悬在半空，就匀速轻缓落回脚下的地板线（不加速、不反弹）。
     */
    /**
     * 挂起期间的姿态守卫：速度恒为 0，坐标原地不动（用户 2026-10-24「彻底停止重力计算」）。
     *
     * 只有**已经陷进地板**（`y > floor`，例如换屏/旋转后地板线升高）才夹回去；
     * 悬在半空吃食时保持悬空 —— 旧实现会以 900px/s 主动下沉去「找地板」，
     * 那正是用户报的「空中喂食卡顿 / 闪现」：姿势被按住，人却在往下掉，窗口每帧重排。
     */
    private fun holdStill() {
        vx = 0.0
        vy = 0.0
        x = clampX(x)
        val floor = floorLine().takeIf { it.isFinite() } ?: bottom
        if (y > floor) y = floor
        if (y < topLimit) y = topLimit.coerceAtMost(floor)
    }

    /**
     * 落位 + 边界解算。
     *
     * 用户 2026-10-25 报的**顶部死锁**就出在这儿：旧代码只 `clampY(step.y)` 把坐标夹住，
     * **向上的 vy 却原样保留**。下一帧继续向上 → 再被夹 → 再保留，宠物就永久贴在
     * 顶部活动区下沿「死气沉沉」，既不反弹也不下落，整个屏幕也弹跳不起来。
     *
     * 撞到边界必须处理**法向速度**：顶边清零（交给重力接管、自然往下掉）；
     * 横向在「没开半沉浸越界」时同理，避免贴在墙外不动。
     */
    private fun applyStep(stepX: Double, stepY: Double, stepVx: Double, stepVy: Double) {
        x = stepX
        y = clampY(stepY)
        vx = stepVx
        vy = stepVy
        // stepY 想越过顶边（比下界还小）且还在向上 = 撞顶，不是穿墙。
        // 但**不能只靠 stepY 判断**：`RicePhysics` 内部已经知道屏幕 0 是墙，会把 stepY
        // 夹回去再交出来（真机实测 stepY 恒为 0，条件永远不成立），所以这里改看
        // 「落位后被压在下界、且没有向下的速度」——那才是真的撞上了。
        // 给的是 `max(按恢复系数, 最小弹速)`：用户双设备反馈「必须立刻弹开，绝不能粘住」，
        // 只乘系数的话贴边慢飘时弹速接近 0，观感就是粘死。
        if (y <= topLimit + 1e-6 && vy <= 0.0) {
            vy = maxOf(-vy * TOP_BOUNCE, TOP_MIN_BOUNCE * gravityMul)
        }
        // 同上，兼容「物理层没夹、直接给出越界 stepY」的实现。
        else if (stepY < topLimit - 1e-9 && vy < 0.0) {
            vy = maxOf(-vy * TOP_BOUNCE, TOP_MIN_BOUNCE * gravityMul)
        }
        // 横向只在「开了半沉浸越界」时才做同样处理：那才是新引入的卡墙风险，
// 默认（overhang=0）横向交给 RicePhysics 的 WALL_BOUNCE，别把弹跳吃掉。
        if (edgeOverhang > 0.0) {
            if (stepX < -edgeOverhang - 1e-9 && vx < 0.0) vx = 0.0
            if (stepX > right + edgeOverhang + 1e-9 && vx > 0.0) vx = 0.0
        }
    }

    private fun settle(dt: Double) {
        // 探针（2026-10-25 顶部死锁排查）：settle 到底有没有被调用。dump 里 `sim=` 单调涨
        // 才算进到这里；不涨说明问题在帧循环/模式/挂起，完全不在这段物理里。
        simTicks++
        if (mode == PetMode.DRAG || mode == PetMode.THROWN) return
        if (right <= 0.0 && bottom <= 0.0) return
        if (physicsSuspended) { holdStill(); return }
        // ★ dsh238（用户 2026-11-21）：「被鼠标拖拽悬空反馈」必须是**真的悬空**。
        //
        // 用户原话：「长按桌宠呼出菜单时，桌宠不冻结，而是播放"被鼠标拖拽悬空反馈"」。
        // 136 只换了**渲染姿态**、物理照常跑 ⇒ 空中长按呼出菜单时宠物一边播着"被拎着"，
        // 一边自由落体（用户报：「在空中长按桌宠呼出菜单的时候桌宠会掉下去」）。
        //
        // 这里**只冻竖直**：
        // - 不冻 `elapsed`（动画必须继续循环播，见 [setMenuPose]）；
        // - 不冻 `hold`/姿势（那是 [tickClickPose] 的事）；
        // - 不加整帧闸门（旧的 `menuHold` 已退休，别把它请回来）。
        //
        // 只在**离地**时生效：站在地板上长按菜单，它本来就该站着，冻 y 没有意义，
        // 反而会把"跳一下"之类的动作吃掉。判据复用现成的 [airborne]（脚下地板线之上）。
        if (menuPose != null && mode == PetMode.IDLE && airborne) {
            vy = 0.0
            return
        }
        // `dsh295`（用户 2026-12-02）：「开启全局重力（陀螺仪方向）后，桌宠到边缘后会自动把反弹」。
        // 根因：`minWallBounce = WALL_BOUNCE * gravityMul`（240×倍数）给了横向一个**最小弹速** ——
        // 陀螺仪模式下重力一直横推、每帧贴墙都按这个下限踹一脚，观感就是"到边缘自己弹"。
        // 现在归零：**轻推靠墙就停住**；正常速度撞墙仍由 `RicePhysics` 内部按 `BOUNCE = .68`
        // 反弹 —— `RicePhysics` 一行未动。
        // ⚠️ 顶部那行 `TOP_MIN_BOUNCE`（60）**不许动**：那是"顶部绝不能粘住"的独立修复，和横向是两个问题。
        val step = RicePhysics.step(x, y, vx, vy, dt, right, floorLine(), tiltX, tiltY,
            minWallBounce = 0.0, gravityMul = gravityMul)
        applyStep(step.x, step.y, step.vx, step.vy)
        // 朝向（用户 2026-10-18 晚红牌）：不再旋转精灵，只翻左右镜像。三条优先级：
        // ①行走中（TURN/MOVE）朝向由 walk/turn 在进场时定好，重力**不插手**——
        //   否则手机一歪，物理 vx 被重力推成正的，走路动画就倒着播了；
        // ②其余形态按运动方向（滑落、被扔、被挤），最直观；
        // ③完全静止时按重力横向分量（带死区），手机往哪边倒它就看向哪边。
        // DRAG 走不到这里（settle 提前返回，手指说了算）。
        when {
            mode == PetMode.TURN || mode == PetMode.MOVE -> Unit
            abs(vx) > 15.0 -> facingRight = vx > 0
            abs(tiltX) > FACING_DEAD_ZONE -> facingRight = tiltX > 0
        }
    }

    /**
     * 贴墙态的姿态时钟（dsh110）。
     *
     * 贴墙时位移与重力必须冻住，但**姿势/点击动画的收尾不许跟着冻** ——
     * 否则进食 `hold` 永不递减，宠儿就卡在「吃白饭」最后一帧（真机 Bug 1）。
     *
     * 口径：
     * - CLICK（点一下/进食/生气姿势）→ 和普通分支同一套收尾逻辑；
     * - MOVE / TURN → 墙上不许走，直接回待机；
     * - IDLE → 只循环待机片，**绝不**随机开新步（墙上不能漫游）；
     *   但 216 起待机片播完会发 `idleCycleEnded`，服务侧权重仍可选中一次动作（不会漫游/转向）。
     * - THROWN/DRAG 走不到这里（上面已排除）。
     */
    private fun tickPinnedPose(dt: Double) {
        when (mode) {
            PetMode.MOVE, PetMode.TURN -> idle()
            PetMode.CLICK -> tickClickPose(dt)
            PetMode.IDLE -> if (clipClockElapsed(PetMode.IDLE) >= clip.duration) {
                if (ambientScheduler) {
                    idle()
                    idleCycleEnded = true
                } else {
                    idle()
                }
            }
            else -> Unit
        }
    }

    /**
     * 220：**视觉时钟管帧 + 非移动片结束；真实时钟管物理、位移曲线与 MOVE 结束。**
     *
     * IDLE/CLICK/TURN 用 animElapsed 判片结束（2x 不冻末帧）；MOVE 必须用 elapsed 判结束，
     * 否则位移曲线（真实时钟）才走一半就被切回 idle。MOVE 期间画面帧会按速度循环。
     * `hold` 用视觉时长；`animation_gap_seconds` 仍 wall clock。
     */
    private fun tickClickPose(dt: Double) {
        if (hold > 0.0) {
            if (hold <= dt) {
                hold = 0.0
                if (angerLeft <= 0.0) {
                    lastEnd = EndReason.FINISHED
                    idle()
                }
            } else {
                hold -= dt
                if (usesVisualClock(PetMode.CLICK)) animElapsed %= clip.duration
                else elapsed %= clip.duration
            }
        } else if (clipClockElapsed(PetMode.CLICK) >= clip.duration) {
            lastEnd = EndReason.FINISHED
            idle()
        }
    }

    fun advance(seconds: Double) {
        if (paused || !seconds.isFinite() || seconds <= 0) return
        val dt = min(seconds, .05)
        elapsed += dt
        // 222：MOVE 恒 1x（帧不循环、不重解码）；其余状态才按 playbackSpeed。
        animElapsed += dt * effectivePlaybackSpeed(mode)
        // 生气叠加态的倒计时（Bug-04：超时自动回待机，不需要模块来收尾）。
        tickAnger(dt)
        // 抛掷眩晕（用户定 1.5s）：期间横向快速减速 + 窗口摇摆，见 [Dizzy]。
        if (dizzy > 0.0) {
            dizzy = (dizzy - dt).coerceAtLeast(0.0)
            vx *= Dizzy.dampFactor(dt)
        }
        // 贴墙休息（用户 2026-10-25 半沉浸吸附）：吸附期间**不接受任何自主位移**，
        // 否则游走模块几秒内就会把它从墙边领走，倾斜和半遮挡连看都看不到。
        // 只冻位移、不冻动画时间——呼吸/眨眼/点击表情照常，看起来是「靠在墙上歇着」。
        // 手指按下（beginDrag）或点击（click）会解除，不会真的卡死。
        //
        // ★ 死规②（项目三期第 2 条）：吸附态下 X 轴锁死为吸附边缘常量。
        //   每帧**强制回写**而不是"指望别人别动它"——即便点击动画、动效偏移、
        //   或将来某个模块私自改了 x，这里也会把它拉回锚点，绝不允许脱离贴边位置。
        //   放在 settle 之前 return，连一次积分机会都不给。
        if (edgePinned && mode != PetMode.DRAG && mode != PetMode.THROWN) {
            x = clampX(pinnedX)
            vx = 0.0
            vy = 0.0
            // dsh110（真机 Bug 1「吃完卡死在最后一帧」）：贴墙分支**不许**在这里 return 掉。
            //
            // 旧实现直接 return，于是 `when (mode)` 里的姿势收尾永远不会跑：
            // 进食用的 `hold = 2.65s` 永远不递减 → 吃完（模块 timer 到点）后引擎仍按着
            // 「吃白饭」最后一个姿势，看起来就是卡死。之前没暴露是因为吃食会把宠物解吸，
            // 一旦贴墙态被保住（dsh109），这条就 100% 必现。
            //
            // 现在只冻结**位移与重力**：姿态时钟照常走，该回待机就回待机。
            tickPinnedPose(dt)
            return
        }
        settle(dt)
        when (mode) {
            PetMode.DRAG -> elapsed %= clip.duration
            PetMode.THROWN -> {
                elapsed %= clip.duration
                // 落脚面同样要参与抛掷：砸在面上＝落地，否则 thrown 会一直挂着
                // （桌面版 _settle_supported 就是为这个「落在岛上却永远不是落地」的洞修的）。
                val floor = floorLine()
                val step = RicePhysics.step(x, y, vx, vy, dt, right, floor, tiltX, tiltY,
            gravityMul = gravityMul)
                applyStep(step.x, step.y, step.vx, step.vy)
                if (abs(vx) > 15) facingRight = vx > 0
                if ((y >= floor - 1 && abs(vy) < 1 && abs(vx) < 15) ||
                    (step.bounced && hypot(vx, vy) < 40 && abs(vy) < 1)) land()
            }
            PetMode.MOVE -> {
                if (!wander && !commanded) { idle(); return }
                val phase = (elapsed / clip.duration).coerceIn(0.0, 1.0)
                val progress = if (clip.curve.size < 2) phase else {
                    val offset = phase * (clip.curve.size - 1)
                    val i = offset.toInt()
                    val a = clip.curve[i]
                    val b = clip.curve[min(i + 1, clip.curve.lastIndex)]
                    a + (b - a) * (offset - i)
                }
                x = (moveStart + (moveTarget - moveStart) * progress).coerceIn(0.0, right)
                if (clipClockElapsed(PetMode.MOVE) >= clip.duration) idle()
            }
            PetMode.CLICK -> tickClickPose(dt)
            PetMode.TURN -> if (clipClockElapsed(PetMode.TURN) >= clip.duration) {
                val next = pendingMove
                // `commanded` 也要放行：关掉「走动」开关时，喂食/投喂等命令式走过去
                // （approachStep 会置 commanded=true）仍要能转身后继续走。MOVE 分支
                // 本来就是 `!wander && !commanded` 才 idle，这里原先只判 wander 是漏项
                // ——后果是宠物站在那儿不去吃饭（2026-10-18 发现，本轮修）。
                if (next != null && (wander || commanded)) {
                    facingRight = moveTarget > x
                    moveStart = x
                    enter(PetMode.MOVE, next)
                } else idle()
            }
            PetMode.IDLE -> if (clipClockElapsed(PetMode.IDLE) >= clip.duration) {
                // 216：四类权重由服务侧在“待机片刚播完”这一点掷；这里只发信号，
                // 不再自己按 60/40 开新步。没有服务/旧测试时 ambientScheduler=false。
                // 217：开启后 idle **不再永久平滑循环**，每轮结束重新掷；30% 待机
                // 权重才继续待机，其余概率去漫游/转向/动作 —— 这是桌面版行为，
                // 也是“动作频率”能生效的前提。
                if (ambientScheduler) {
                    idle()
                    idleCycleEnded = true
                }
                // dsh238：悬空姿态期间**不许开新步**。被拎着的宠物横着滑比掉下去更怪；
                // 而且它此刻的位置就是"菜单打开那一刻"的位置，这是"悬空"的语义。
                else if (menuPose != null && airborne) idle()
                // 晕着就先站一会儿再走（dizzy 期间不开新步）。
                else if (!wander || right == 0.0 || dizzy > 0.0 || random.nextDouble() < .6) idle()
                else {
                    val animation = pick("move")
                    val direction = if (x < right * .2) 1 else if (x > right * .8) -1 else if (random.nextBoolean()) 1 else -1
                    moveTarget = (x + direction * animation.stride).coerceIn(0.0, right)
                    moveStart = x
                    pendingMove = animation
                    if ((moveTarget > x) != facingRight) enter(PetMode.TURN, pick("turn"))
                    else enter(PetMode.MOVE, animation)
                }
            }
        }
    }
}
