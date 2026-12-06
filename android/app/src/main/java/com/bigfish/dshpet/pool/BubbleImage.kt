package com.bigfish.dshpet.pool

/**
 * dsh244 **文图共放**：一个气泡里同时有台词（上）和图片（下）——用户原话
 * 「触发后会同时出现文字和图片……气泡中同时可以出现台词与图片，其中气泡里台词在上面图片在下」。
 *
 * ## 和旧「混合播放」的区别（别搞混）
 * 旧方案（**已作废**）是"以图代字"：按 30% 概率出图、这一句不说。
 * 现在要的是**同时出现**：文字照说，下面再配一张图。没有概率、没有二选一。
 *
 * ## 和 `ImageRunner.fire`/`showEgg`（独立图片层）的关系
 * 两条不同通道：本 object 只定义"尺寸/映射"这类纯规则，选图由
 * `ImageRunner.pickForBubble` 做（事件自己的池优先 → 空则全局库），
 * 最终贴进**气泡内的 ImageView**，不走 `ImageHost` 那个独立悬浮层。
 */
object BubbleImage {

    /**
     * 配图框（dp，**不按屏宽算**）。借原项目 `SELF_TALK_IMAGE_BOX_W/H` 的固定框口径：
     * 参考图再大也只占这么大，避免把气泡顶成半屏。
     */
    const val BOX_W_DP = 220f
    const val BOX_H_DP = 140f

    /** 等比缩小后的下限（dp）；再小看图没有说话必要。 */
    const val MIN_H_DP = 64f

    /**
     * 气泡**总高上限** = 安全区高度的 55%。
     *
     * 为什么要有具体数：气泡是独立窗口，太高会顶出安全区/挡住桌宠；
     * 55% 保证"文字 + 一张图"在小屏上也放得下，同时留出上下定位余量。
     * 超过就**等比压图**（文字不压）——文字被压缩会直接看不清。
     */
    const val MAX_BUBBLE_SCREEN_RATIO = 0.55f

    /**
     * 同一张气泡配图在 [SAME_IMAGE_GAP_MS] 内不重复（池里只有 1 张时除外——没得换）。
     *
     * 用户 2026-12-06：图池只有一张时，每句都配同一张会像卡了；这条只防观感，
     * **不引入新的持久化键**（重启即忘，够用）。
     */
    const val SAME_IMAGE_GAP_MS = 10_000L

    /**
     * 按安全区高度算配图框（像素）。返回 `null` = **放不下图**（只显示文字）。
     *
     * @param textHeightPx  文字实测高度（已按最大文字宽度 measure）
     * @param verticalPaddingPx 气泡上下内边距之和
     * 规则：目标高 = min(140dp, 上限 − 文字高 − 内边距)，按比例缩宽度；
     * 低于 64dp 就放弃（塞一张 3px 图不如不塞）。
     */
    fun imageBoxPx(
        safeHeightPx: Int,
        textHeightPx: Int,
        verticalPaddingPx: Int,
        density: Float,
    ): Pair<Int, Int>? {
        if (safeHeightPx <= 0 || density <= 0f) return null
        val boxH = (BOX_H_DP * density).toInt()
        val boxW = (BOX_W_DP * density).toInt()
        val minH = (MIN_H_DP * density).toInt()
        val cap = (safeHeightPx * MAX_BUBBLE_SCREEN_RATIO).toInt()
        val available = cap - textHeightPx - verticalPaddingPx
        if (available < minH) return null
        val h = minOf(boxH, available)
        val w = (boxW.toFloat() * h / boxH).toInt().coerceAtLeast(1)
        return w to h
    }

    /**
     * 台词状态 → 配图用哪个图片事件（该事件自己的池优先）。
     *
     * `null` = 没有对位事件（碎碎念 / 闲置 / 菜单 / 天气…），配图走全局库；
     * 全局库也空 ⇒ 气泡只显示文字（不是"不显示气泡"）。
     */
    fun eventFor(state: PhraseState): ImageEvent? = when (state) {
        PhraseState.CLICK -> ImageEvent.CLICK
        PhraseState.DRAG -> ImageEvent.DRAG
        PhraseState.EAT -> ImageEvent.EAT
        PhraseState.ANGRY -> ImageEvent.ANGRY
        // 台词枚举叫 WALK、图片事件叫 MOVE —— 这对映射别写反。
        PhraseState.WALK -> ImageEvent.MOVE
        else -> null
    }
}

/**
 * 气泡配图的选图结果。
 *
 * @param event 图片来自哪个事件池；`null` = 全局库。
 *   **只有非 null 才通知独立图片层"这次别出这张"**（去重只针对同一事件的规则图）。
 */
data class BubblePick(
    val key: String,
    val local: Boolean,
    val event: ImageEvent?,
)
