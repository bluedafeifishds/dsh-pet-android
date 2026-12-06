package com.bigfish.dshpet

/**
 * 岛尺寸/内容不透明度变化的插值 —— **纯算术，与 Android 无关，可直接 JVM 单测**。
 *
 * ## 名字里的 `Resize` 是"双向"的意思（2026-11-20 dsh189 改名）
 *
 * 这个对象原来叫 `IslandShrink`（只管缩小）。用户 2026-11-20 要求"点开的时候也要有过渡"：
 * 「在用户点击隐藏状态的区域来恢复灵动岛时，其实可以将灵动岛缩小成隐藏态的动画**倒放**」。
 *
 * **⚠️ 旧结论作废**：本对象 KDoc 里原本抄了参考项目的理由——「放大期间窗口越来越大 ⇒
 * 临时多圈出吃点击的死区，所以放大一步到位」。**那条理由不适用于我们的结构**：
 * [IslandHost] 的 `capsule` 是**撑满窗口**的 `LinearLayout`，视觉尺寸恒等于窗口尺寸，
 * 放大动画期间窗口的每一像素**都是看得见的胶囊**，没有死区。
 * ⇒ 双向都做动画，见 [shouldAnimate]。
 *
 * ## 两条容易写错的约定（被单测钉住）
 *
 * 1. **等宽不动画**；空岛不动画；起点宽度为 0（还没写过 `params.width`）不动画；
 * 2. **端点值必须精确命中** —— `t=1` 差 1px 就会在动画结束那一瞬间"跳一下"。
 *
 * ## 中断语义（不在本对象里实现，但由它决定）

 * 打断时**按当前 phase 重算目标、直接落新目标**，绝不回到动画起点 —— 否则用户点第二下会
 * 看到岛"从 168px 重新长一遍"。
 */
internal object IslandResize {

    /**
     * 尺寸动画时长（毫秒），**两个方向共用**。
     *
     * ## 380ms 是用户实测定的，不是"理论上限"
     *
     * 用户 2026-11-20 验收 `dsh183`（180ms + `DecelerateInterpolator`）的原话：
     * 「**动画太快了，基本上是在0.5秒缩进去。**」（"0.5 秒"是主观估算，不用核这个数字，
     * 以"他要更慢"为准。）
     *
     * **⚠️ 旧注释写的是「150–200ms … 别再调长」—— 已被上面这次验收推翻，别再照它调回去。**
     * 当时"太快"的**主因其实是插值**：`DecelerateInterpolator` 在 t=0.5 已走完约 75% 的距离。
     * 现在用 `LinearInterpolator` 匀速；**只调时长不动插值，观感改善会打折**。
     *
     * 展开与缩回**先共用同一个时长**（一次只动一个变量）。要分开调，先各测一遍再定。
     */
    const val DURATION_MS = 380L

    /**
     * 这一次 [IslandHost.render] 该不该走尺寸动画。
     *
     * 判据三条，缺一不可：
     * 1. `occupied` —— 空岛的 `p.alpha` 本来就是 0，给它做动画等于让用户看一段"看不见的东西在动"；
     * 2. `targetWidth != currentWidth` —— 等宽没有可动的东西；
     * 3. `currentWidth > 0` —— 刚 attach 时 `params.width` 可能还没写过，别拿 0 当起点。
     *
     * **方向不限**（2026-11-20 起）：缩小与放大都动画，理由是 capsule 撑满窗口、无死区，
     * 见类 KDoc。
     */
    fun shouldAnimate(currentWidth: Int, targetWidth: Int, occupied: Boolean): Boolean =
        occupied && currentWidth > 0 && targetWidth != currentWidth

    /**
     * 内容不透明度的目标值：**这是"隐身"的唯一落点**（窗口 alpha 恒 1f，见 `IslandHost.visualAlpha`）。
     *
     * ## 为什么要抽成纯函数（dsh187 的 bug 就是漏了对称性）
     *
     * dsh187 把隐身从窗口 alpha 挪到了内容 alpha，但 `render()` 的**跳变分支**只落了
     * `width/height`，漏了内容 alpha ⇒ 从淡出态点开时，岛**用 0.15 的颜色展开**
     * （用户原话：「以隐藏状态的窗口透明度来展开，并不会恢复原来的颜色」）。
     *
     * ⇒ 现在这个映射只有**一份**，`render()` 两条分支都必须用它落目标值：
     * 跳变分支直接 apply，动画分支把它当插值终点。
     */
    fun visualAlphaFor(occupied: Boolean, dimmed: Boolean, dimAlpha: Float): Float = when {
        !occupied -> 0f
        dimmed -> dimAlpha
        else -> 1f
    }

    /** 线性插值：`t` 已被夹到 0..1，端点值必须**精确**命中，不能因取整漂 1px。 */
    fun lerp(from: Int, to: Int, t: Float): Int {
        val clamped = t.coerceIn(0f, 1f)
        if (clamped <= 0f) return from
        if (clamped >= 1f) return to
        return (from + (to - from) * clamped).toInt()
    }

    /**
     * 同上，浮点版。**当前插的是"内容不透明度"（背景色 + 文字），不是窗口 alpha** ——
     * 窗口 alpha 必须恒 1f，否则真我 GT8 会把窗口判成不可见、隐藏态直接丢触摸
     * （详见 `IslandHost.visualAlpha` 的说明）。
     */
    fun lerpAlpha(from: Float, to: Float, t: Float): Float {
        val clamped = t.coerceIn(0f, 1f)
        if (clamped <= 0f) return from
        if (clamped >= 1f) return to
        return from + (to - from) * clamped
    }
}
