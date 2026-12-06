package com.bigfish.dshpet.modules

import com.bigfish.dshpet.ModuleIds
import com.bigfish.dshpet.PetHandle
import com.bigfish.dshpet.R
import com.bigfish.dshpet.RiceSnapshot
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 喂食（需求 5）。决定都在这里，窗口与物理在服务里：
 *
 * 一碗白饭掉到桌上、被拖到哪儿都行；**每只宠物**都会找最近的、停稳的那碗走过去
 * （走不过去就一直迈步），够得着就**播角色包里真正的「吃白饭」动画**（米堆同时
 * 一点点变空），吃完把碗收走。如果还有别的饭，它就再走过去吃下一碗。
 *
 * 进食不再配台词气泡：那声「好吃！」是**没有吃饭素材时的占位演法**，现在有真动画了
 * （见 [EAT_GROUP] / [EAT_CLIP_ID]），占位就该退场。
 *
 * 坐标一律走 `host.worldBody(pet)` 给出的**世界坐标**：本体和分身的世界比例不同，
 * 但碗只有一个位置——分身按自己的比例换算进去，才不会「吃到空气」。
 *
 * 被手指按住（拖走宠物或拖走那碗饭）会立刻打断进食——需求里明确要求
 * 「进食动画可被拖动打断」。白饭砸到身上则是**碰撞即食**：当场吞掉再演进食。
 *
 * 模块关掉时把桌上所有碗一起收走：off 就该什么都不剩。
 */
class FeedingModule : HostBoundModule() {
    private enum class Phase { IDLE, EATING, ANGRY }

    /** 每只宠物各自一条进食线——多宠物不能共用一份状态。 */
    private class Meal {
        var phase = Phase.IDLE
        var targetId = -1
        var timer = 0.0

        /** 这次进食的总时长（秒）：`max(EAT_SECONDS, 当前 eat 片的真实片长)`。
         *  进度条（饭量）与 hold 都按它算，不再用固定常量。 */
        var total = EAT_SECONDS

        /** 吸附态看门狗的**绝对截止时刻**（`host.now()` 口径，不是累加 dt）：reset() 归零。
         *  用墙钟而不是累加帧时间，是因为卡死时往往伴随 dt 丢帧甚至一整段帧不回调。 */
        var deadlineMs = 0L

        /** 本轮的看门狗窗口（毫秒）。dsh111：`max(20 秒, 片长 × 1.5)`，
         *  而且**每帧只要还在正常推进就重新续命** —— 它管「卡住」，不管「总时长」。 */
        var watchdogMs = WATCHDOG_MIN_MS

        /**
         * 吃食动画被手指强行拖断时记一笔，等**松手之后**再生气。
         * 用户 2026-10-24 回炉（问题 3）：只有「用户强行拖拽打断吃食」才允许生气；
         * 而且不能在手指还按着的时候就切姿势（切了会打断正在进行的拖动）。
         */
        var sulkWhenFree = false
    }

    private val meals = HashMap<Int, Meal>()

    override val id = ModuleIds.FEEDING

    override fun menuItems(pet: PetHandle): List<ModuleMenu> {
        val items = ArrayList<ModuleMenu>(2)
        if (host.riceCount() < RICE_MAX_ON_SCREEN) {
            // 长按哪只就在哪只旁边喂。
            items += ModuleMenu(R.string.feed_rice) { host.spawnRice(pet) }
        }
        if (host.riceCount() > 0) {
            items += ModuleMenu(R.string.clear_rice) { host.clearRices() }
        }
        return items
    }

    override fun onDisable() {
        // 关掉模块要把所有宠物的物理还回去（Bug-01），否则它们会一直「按住在原地」。
        host.pets.forEach { it.engine.resumePhysics() }
        meals.clear()
        host.clearRices()
    }

    override fun onEvent(event: PetEvent) {
        if (event is PetEvent.Exited) {
            meals.remove(event.pet.id)
            event.pet.engine.resumePhysics()
        }
    }

    override fun diagnostics(): String {
        val phase = meals[MOTHER]?.phase ?: Phase.IDLE
        return "rice=${host.riceCount()} feeding=${phase.name.lowercase()}"
    }

    /**
     * 这只宠物是否正在进食（P4 阶段 D 的只读探针）。
     *
     * 进食相位是模块内部实现细节，但 `PetState` 的投影需要知道它——
     * 与其让投影器反射，不如在这里开一个**只读**查询口。
     * 注意：这里不返回 Phase 枚举（那会把内部类型泄漏给外部），只返回布尔。
     */
    fun isEating(petId: Int): Boolean = meals[petId]?.phase == Phase.EATING

    override fun onFrame(pet: PetHandle, dt: Double) {
        if (!dt.isFinite() || dt <= 0.0) return
        val meal = meals.getOrPut(pet.id) { Meal() }
        val engine = pet.engine
        // 世界坐标（本体尺度）：本体 ratio=1，分身按自己的比例缩进来。
        val body = host.worldBody(pet)
        when (meal.phase) {
            Phase.EATING -> {
                // 死命令（用户 2026-11-07，dsh111 改口径）：「只要 Eating 状态在正常推进，看门狗的时间必须被重置」。
                // 所以这里的截止时刻含义是**卡住超时**，不是"总共吃了多久"：
                // 每一帧正常推进都会把 deadline 往后推（见下面 `meal.timer -= dt` 之后那一行），
                // 只有「帧断流/饭碗丢了/姿势僵住」这种完全不推进的情况才会撞线。
                // 窗口 = max(20 秒, 片长 × 1.5)，足以覆盖 241 帧/10 秒的吃腊八粥。
                if (engine.edgePinned && meal.deadlineMs > 0L && host.now() >= meal.deadlineMs) {
                    // dsh110（真机 Bug 1「吃完卡死在最后一帧」）：看门狗是**最高优先级**，
                    // 它必须能穿透一切冻结（菜单 menuHold、进食 suspendPhysics、按住姿势 hold）。
                    // 只 reset() 是不够的：姿势钟被冻住时，引擎仍按着吃食最后一帧，
                    // 所以这里直接 forceIdle() —— 清 menuHold/hold/动量/生气，强制回 IDLE；
                    // 贴墙态复位后仍然是挂起（不会掉下来），由 forceIdle 内部保证。
                    engine.forceIdle()
                    reset(pet, meal)
                    return
                }
                val bowl = host.rices().firstOrNull { it.id == meal.targetId }
                // 拖动打断：宠物被按走，或那碗饭被拖走/被别人端走。
                if (engine.isDragged || (bowl != null && (bowl.dragging || !bowl.settled))) {
                    // 用户 2026-10-24 回炉（问题 3）：「拖走宠物」才算强行打断吃食动画，
                    // 端走饭碗不算；而且先不动姿势（手指还按着），松手后再气（见 IDLE 分支）。
                    if (engine.isDragged) meal.sulkWhenFree = true
                    reset(pet, meal)
                    return
                }
                meal.timer -= dt
                // dsh111（用户死命令第 2 条）：「只要 Eating 状态在正常推进，看门狗的时间必须被重置」。
                // 看门狗只负责「卡住」（帧断流、饭碗丢了、姿势僵了），不负责「总共吃了多久」——
                // 否则 241 帧/10 秒的吃腊八粥序列帧会被无情腰斩（真机 dsh110 报的正是这个）。
                if (meal.deadlineMs > 0L) meal.deadlineMs = host.now() + meal.watchdogMs
                // 这里**不**调 `host.squash()`（用户 2026-10-24 二轮回炉）：吃食动画本身已有咀嚼起伏，
                // 再叠一次 Q 弹就是双重弹跳，肉眼看到的就是"喂食还在弹跳"。
                if (bowl != null) {
                    val progress = 1.0 - (meal.timer / meal.total).coerceIn(0.0, 1.0)
                    host.biteRice(bowl.id, 1.0 - progress)
                }
                if (meal.timer <= 0.0) {
                    // 碰撞即食的那碗已经在入口处收走了，这里只管正常吃完的。
                    if (bowl != null) host.removeRice(bowl.id)
                    reset(pet, meal)
                    // 用户 2026-10-24 回炉（问题 3）：**正常吃完不生气**，回待机就好。
                    // 生气只留给「吃食动画被手指强行拖断」这一种情况（见上方的 sulkWhenFree）。
                }
            }
            Phase.ANGRY -> {
                if (engine.isDragged) { reset(pet, meal); return }
                // 引擎侧超时（或被打断）就收尾；模块只跟一段，不替引擎决定姿势。
                if (!engine.isAngry) { reset(pet, meal); return }
                meal.timer -= dt
                if (meal.timer <= 0.0) { engine.interruptAnger(); reset(pet, meal) }
            }
            Phase.IDLE -> {
                // 吃食动画刚被手指拖断：现在手松了（或它已被甩出去落地），才开始生气。
                if (meal.sulkWhenFree && !engine.isDragged) {
                    meal.sulkWhenFree = false
                    if (engine.anger(ANGER_SECONDS, ANGER_CLIP_ID)) {
                        meal.phase = Phase.ANGRY
                        meal.timer = ANGER_SECONDS
                        return
                    }
                }
                if (engine.isDragged || engine.isHolding || engine.isMoving) return
                // 碰撞即食（需求 5）：白饭砸到身上/被拖到身上，直接消失并开吃。
                // 全程用世界坐标做 AABB，所以分身一样砸得中。
                val hit = host.rices().firstOrNull {
                    !it.eaten && it.overlaps(body.left, body.top, body.width, body.height)
                }
                if (hit != null) {
                    startEating(pet, meal, hit, swallowed = true)
                    return
                }
                val bowl = host.rices()
                    .filter { it.settled && !it.dragging && !it.eaten }
                    .minByOrNull { hypot(it.centerX - body.centerX, it.centerY - body.centerY) }
                    ?: return
                val dx = abs(bowl.centerX - body.centerX)
                val dy = abs(bowl.centerY - body.centerY)
                // 横向是「走过去」的那一维，纵向只是容差：碗停在地板线上时 dy 很小。
                if (dx <= EAT_DX && dy <= EAT_DY) {
                    startEating(pet, meal, bowl, swallowed = false)
                } else {
                    // 引擎坐标是「自己的源像素」，世界坐标要除回自己的比例。
                    val ratio = host.scaleRatio(pet)
                    if (ratio > 0.0) engine.approachStep((bowl.centerX - body.width / 2) / ratio)
                }
            }
        }
    }

    private fun startEating(pet: PetHandle, meal: Meal, bowl: RiceSnapshot, swallowed: Boolean) {
        // 用户 2026-10-24（空中喂食）：**第一行**就挂起物理，并当场把 vx/vy 清零。
        // 后面的换姿势、收走白饭都不许再让重力跑哪怕一帧——否则半空开吃会边按姿势边下坠。
        pet.engine.suspendPhysics()
        meal.phase = Phase.EATING
        // P2.4：进食不是 PetEngine 的 mode，所以主动广播一次，让 SpeechModule 能说「吃食」台词。
        host.emitEvent(PetEvent.AteStarted(pet))
        meal.targetId = bowl.id
        // dsh111（用户死命令第 1 条）：「看门狗的时间必须能覆盖最长的一个动作播放周期」。
        // 两条一起做：
        //  ① 进食时长按**当前 eat 片的剩余长度**算（片长 - 跳过的起手 0.7 秒，下限 EAT_SECONDS），
        //     不再写死 2.4 秒 —— 241 帧/10 秒的「吃腊八粥」要完整播完，靠常量就只能播到四分之一。
        //     减掉 skip 是刻意的：从 0.7 秒处播到片尾正好是"完整的一段"，不会播完又跳回起手。
        //  ② 看门狗取 `max(20 秒, 片长 × 1.5)`，且每帧正常推进都会续命（见 onFrame）。
        val clipSeconds = pet.engine.groupClipSeconds(EAT_GROUP, EAT_CLIP_ID) ?: 0.0
        val eatSeconds = maxOf(EAT_SECONDS, clipSeconds - EAT_SKIP_SECONDS)
        meal.total = eatSeconds
        meal.timer = eatSeconds
        meal.watchdogMs = maxOf(WATCHDOG_MIN_MS, (eatSeconds * 1000.0 * 1.5).toLong())
        // 只给吸附态计时：非吸附态进食没有"被冻住"的风险，看门狗不参与。
        meal.deadlineMs = if (pet.engine.edgePinned) host.now() + meal.watchdogMs else 0L
        // 进食演的是角色包里**真正的「吃白饭」**（random/吃白饭.webm 转出的 241 帧
        // 透明序列帧，group=eat），不再是原来「按住待机姿势 + 弹一句气泡」的占位。
        // 这片子的头 0.7 秒是静止起手（实测帧间运动量 0.69 vs 全片 1.83），跳过去，
        // 剩下的窗口全落在真动作上。换了角色包、或素材里根本没有 eat 组时退回待机姿势。
        if (!pet.engine.holdPose(EAT_GROUP, eatSeconds + POSE_SLACK, EAT_CLIP_ID, EAT_SKIP_SECONDS)) {
            pet.engine.holdPose(FALLBACK_POSE_GROUP, eatSeconds + POSE_SLACK)
        }
        // Bug-01：进食期间挂起重力与反弹（不改物理常量），让咀嚼姿势稳稳按在原地；
        // 退出进食（吃完/被打断/模块关闭/分身退出）一律 resumePhysics。挂起已在函数第一行做过。
        if (swallowed) host.removeRice(bowl.id)
    }

    /**
     * 测试缝（用户 2026-10-24 指定用例 `test_EatingInAir_SuspendsImmediately`）：
     * 直接让这只宠物开吃，绕开 [onFrame] 的「只有 IDLE 才检测」前置判断，
     * 以便单独验证「进入吃食的那一瞬间必须冻结物理」。
     *
     * 生产路径永远走 [onFrame]；这个方法只给单元测试用（`internal` 不对外导出）。
     */
    internal fun eatNowForTest(pet: PetHandle, riceId: Int, swallowed: Boolean) {
        val meal = meals.getOrPut(pet.id) { Meal() }
        startEating(pet, meal, RiceSnapshot(riceId, pet.engine.x, pet.engine.y, true, false, 1.0), swallowed)
    }

    /**
     * 测试缝：这次进食计划播多少秒（= `max(EAT_SECONDS, 片长)`）。
     * 只给单测断言「时长跟着片子走」，生产代码请读 [Meal.total] 的消费方（进度条）。
     */
    internal fun mealSecondsForTest(petId: Int): Double? =
        meals[petId]?.takeIf { it.phase == Phase.EATING }?.total

    private fun reset(pet: PetHandle, meal: Meal) {
        // R11/R16/R18（用户 2026-11-07 真机 Bug 1）：吸附态吃完**仍要吸在原地**，
        // 只解挂非贴墙的。引擎侧 `resumePhysics()` 对贴墙态已经是 no-op，这里再显式判一次，
        // 免得下一个人读到这里以为"进食结束一律恢复重力"。
        if (!pet.engine.edgePinned) pet.engine.resumePhysics()
        meal.phase = Phase.IDLE
        meal.targetId = -1
        meal.timer = 0.0
        meal.deadlineMs = 0L
        meal.total = EAT_SECONDS
        meal.watchdogMs = WATCHDOG_MIN_MS
    }

    private companion object {
        const val MOTHER = 0

        /** 一碗饭吃多久、吃完生气多久（生气 = 叠加态，4 秒后引擎自己收尾）。
         *  这是**下限**：真正时长取 `max(它, 当前 eat 片的片长)`，见 startEating。 */
        const val EAT_SECONDS = 2.4

        /**
         * 吸附态进食看门狗的**下限**（dsh111，用户死命令第 1 条）。
         *
         * 历史：dsh108 定 3 秒，dsh110 把看门狗提到最高优先级 —— 结果 3 秒窗口把真素材里
         * 长于 3 秒的吃食动画**腰斩在 50%**（用户 2026-11-07 真机：「动画播放到差不多一半就被强行打断」）。
         * 现在窗口 = `max(20 秒, 片长 × 1.5)`，并且每帧正常推进都会续命，只兜「卡住」。
         * 未来接 241 帧/10 秒的吃腊八粥也不用再调。
         */
        const val WATCHDOG_MIN_MS = 20_000L
        const val ANGER_SECONDS = 4.0

        /**
         * 引擎侧按住姿势比模块计时多留 [POSE_SLACK] 秒：模块在 `onFrame` 里换姿势时
         * 已经晚于同帧的 `render`，留一点余量才不会闪出 1 帧待机。
         */
        const val POSE_SLACK = .25

        /** 够得着的判定：横向窗口 + 宽松的纵向容差（世界坐标）。 */
        const val EAT_DX = 150.0
        const val EAT_DY = 240.0

        /** 进食播的是角色包里真·「吃白饭」那一段（`random/吃白饭.webm`）。 */
        const val EAT_GROUP = "eat"

        /** 导出 id = "eat_" + sha256(相对路径)[:12]（与导出脚本同一套规则）。 */
        const val EAT_CLIP_ID = "eat_c6b046550a9c"

        /** 这段片子的头 0.7 秒几乎不动（实测帧间运动量 0.69，全片 1.83），跳过它直接进动作。 */
        const val EAT_SKIP_SECONDS = .7

        /** 素材里没有 eat 组时的退路：按住待机，至少还在原地站着。 */
        const val FALLBACK_POSE_GROUP = "idle"

        /** `click/点击回应-傲娇生气.webm` 的导出 id（manifest 里已经单独归到 group=anger）。 */
        const val ANGER_CLIP_ID = "click_8b04e2a6d739"

        const val RICE_MAX_ON_SCREEN = 4
    }
}
