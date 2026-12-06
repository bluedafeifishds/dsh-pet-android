package com.bigfish.dshpet.state

import com.bigfish.dshpet.PetMode

/**
 * 并行投影器（P4 阶段 D 的核心，**唯一被接线的部分**）。
 *
 * ## 为什么需要它
 * 现在的行为状态是隐式分散的：`engine.isAngry`、`FeedingModule` 的私有 `phase`、
 * `MenuHost.isOpen`、`IslandHost.occupied`、`engine.edgePinned`、`engine.mode`……
 * 没人能一眼回答"它现在到底在干什么"。
 *
 * 但**现在不能直接重构**：`PetMode` 有 40 处引用，一次重写会同时动物理、渲染、触摸
 * 三条链路，出问题无法二分定位（这是用户 2026-10-31 明确否决的做法）。
 *
 * 所以先做「并行投影」：从现有隐式状态**推导**出一个 `PetState`，
 * **只读、不改任何写入方、不影响任何行为**。等 dump 里能看到稳定的 `petState=`
 * 之后，再逐模块把投影换成真正的 `dispatch(fact)`，最后删掉这个类。
 *
 * 一句话：先让状态"可见"，再让状态"权威"。
 */
object PetStateProjector {

    /**
     * 从现有隐式状态推导行为状态。
     *
     * 主状态优先级（高 → 低）：DRAG > THROWN > ASLEEP > MOVE > IDLE
     * —— 拖动永远最优先，因为它是用户手指正在做的事；
     * 飞行次之（不可中断的物理过程）；睡着再次（可被任何操作唤醒）。
     *
     * @param isSleeping 目前没有真正的睡眠状态，调用方传 false；接口先留着
     */
    fun project(
        mode: PetMode,
        isAngry: Boolean = false,
        isFeeding: Boolean = false,
        isMenuOpen: Boolean = false,
        isIslanded: Boolean = false,
        isAttached: Boolean = false,
        isSleeping: Boolean = false,
    ): PetState {
        val base = when {
            mode == PetMode.DRAG -> PetState.Base.DRAG
            mode == PetMode.THROWN -> PetState.Base.THROWN
            isSleeping -> PetState.Base.ASLEEP
            mode == PetMode.MOVE || mode == PetMode.TURN -> PetState.Base.MOVE
            else -> PetState.Base.IDLE
        }

        val overlays = buildSet {
            // CLICK 是瞬时叠加：PetMode.CLICK 只持续一个短 clip
            if (mode == PetMode.CLICK) add(PetState.Overlay.CLICK)
            if (isAngry) add(PetState.Overlay.ANGRY)
            if (isFeeding) add(PetState.Overlay.EAT)

            // 以下三个与环境相关，必须与主状态互斥：
            // 拖动中不可能还贴着边（按下即解除吸附），飞行中既贴不了边也开不了菜单。
            val settled = base != PetState.Base.DRAG && base != PetState.Base.THROWN
            if (isMenuOpen && base != PetState.Base.THROWN) add(PetState.Overlay.MENU)
            if (isIslanded) add(PetState.Overlay.ISLAND)
            if (isAttached && settled) add(PetState.Overlay.ATTACHED)
        }

        return PetState.of(base, overlays)
    }

    /**
     * 投影结果的合法性自检：主状态与叠加位不能互相矛盾。
     *
     * 例如 `DRAG + CLICK` 是不可能的组合（拖动中的点击不算点击）。
     * 这条检查放在 dump 里跑，真机上一旦出现就立刻暴露。
     */
    fun isConsistent(state: PetState): Boolean = when (state.base) {
        PetState.Base.DRAG -> !state.has(PetState.Overlay.CLICK) && !state.has(PetState.Overlay.ATTACHED)
        PetState.Base.THROWN -> !state.has(PetState.Overlay.ATTACHED) && !state.has(PetState.Overlay.MENU)
        PetState.Base.ASLEEP -> !state.has(PetState.Overlay.MENU) && !state.has(PetState.Overlay.CLICK)
        else -> true
    }
}