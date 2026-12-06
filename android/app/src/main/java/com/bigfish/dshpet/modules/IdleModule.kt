package com.bigfish.dshpet.modules

import com.bigfish.dshpet.ModuleIds
import com.bigfish.dshpet.PetHandle

/**
 * 长时间闲置（改进-02）。用户 2026-10-24 的原话式口径：
 *
 * > 点击必须是减压互动，不允许生气。生气只由两种「正常结束」触发：
 * > 吃完一碗饭（喂食模块自己管）、**长时间闲置**。
 *
 * 所以这里只做一件事：连续 [IDLE_SECONDS] 秒没有任何互动（点击、拖动、抛掷、
 * 喂食/进食、已经在生气、说话走位都算互动）就让宠物生 [ANGER_SECONDS] 秒气，
 * 生完重新计时。生气用的是引擎的**叠加态** API（[PetEngine.anger]），
 * 姿势到点由引擎自己收尾——模块不在主线程上挂任何定时器，也不新增轮询线程。
 */
class IdleModule : HostBoundModule() {

    /** 每只宠物各一条闲置计时线（分身和本体各管各的）。 */
    private val quiet = HashMap<Int, Double>()

    override val id = ModuleIds.IDLE

    override fun onDisable() {
        quiet.clear()
    }

    override fun onEvent(event: PetEvent) {
        when (event) {
            is PetEvent.Pressed, is PetEvent.Clicked, is PetEvent.Spawned -> quiet[event.pet.id] = 0.0
            is PetEvent.Exited -> quiet.remove(event.pet.id)
            // 生气开始/结束都算「刚有动静」，计时从现在重新开始。
            is PetEvent.AngerStarted, is PetEvent.AngerEnded -> quiet[event.pet.id] = 0.0
            // P2.4 新增的两条（菜单打开 / 开始进食）与「闲置计时」无关，不计入动静。
            is PetEvent.MenuOpened, is PetEvent.AteStarted -> Unit
        }
    }

    override fun diagnostics(): String {
        val shortest = quiet.values.minOrNull()
        return "idleQuiet=${shortest?.let { "%.0f".format(it) } ?: "-"}"
    }

    override fun onFrame(pet: PetHandle, dt: Double) {
        if (!dt.isFinite() || dt <= 0.0) return
        val engine = pet.engine
        if (engine.paused) return
        // 只认**用户**制造的动静：被手指拖着 / 正在按住姿势（吃、生气）。
        //
        // 自主游走（`mode=MOVE/TURN`）**不算**互动——真机实测过这个坑：开着「自由游走」
        // 时宠物每几十秒自己走一趟，若把它算成互动，180 秒永远攒不满，改进-02 等于没实现。
        if (engine.isDragged || engine.isHolding) {
            quiet[pet.id] = 0.0
            return
        }
        val waited = (quiet[pet.id] ?: 0.0) + dt
        if (waited < IDLE_SECONDS) {
            quiet[pet.id] = waited
            return
        }
        quiet[pet.id] = 0.0
        engine.anger(ANGER_SECONDS)
    }

    private companion object {
        /** 多久没互动算「长时间闲置」（用户拍板 180 秒）。 */
        const val IDLE_SECONDS = 180.0

        /** 生气持续多久（用户拍板 4 秒）。 */
        const val ANGER_SECONDS = 4.0
    }
}
