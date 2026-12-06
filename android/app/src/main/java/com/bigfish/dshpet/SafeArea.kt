package com.bigfish.dshpet

/**
 * 菜单/设置卡片的**安全区计算**（用户 2026-10-25 批准的阶段2 计划 §一）。
 *
 * 为什么单独抽出来：宠物窗口故意不扣 Insets（dsh17 为修「边界死区」让宠物能顶到物理边沿），
 * 但**卡片**必须避开状态栏、导航栏、挖孔，否则菜单会压到状态栏下面。两套口径不能混用一个函数。
 *
 * 需求原文：竖屏最大高度 = 可用高度 **70%**，横屏 **60%**，宽度不超过可用宽度 **70%**；
 * 内容不足时自适应内容高度（所以这里给的是**上限**，不是固定尺寸）；内容超出时内部滚动。
 *
 * 纯 Kotlin、无 Android 依赖 —— 单位统一是**像素**，dp 换算只在 Compose 侧做一次，
 * 这样 70%/60%/70% 的语义可以在 JVM 单测里钉死（`SafeAreaTest`），不会被设备密度稀释。
 */
data class SafeInsets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        val NONE = SafeInsets(0, 0, 0, 0)
    }
}

/** 扣掉 Insets 之后的可用区域（像素）。 */
data class SafeRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}

/** 卡片尺寸上限（像素）。 */
data class CardSize(val width: Int, val height: Int)

object SafeArea {

    /** 竖屏最大高度占比。 */
    const val PORTRAIT_HEIGHT_RATIO = 0.70

    /** 横屏最大高度占比。 */
    const val LANDSCAPE_HEIGHT_RATIO = 0.60

    /** 最大宽度占比（横竖屏一致）。 */
    const val WIDTH_RATIO = 0.70

    /** 下限保护：极端 Insets（分屏、折叠、超大挖孔）下也不返回 0 尺寸。 */
    const val MIN_WIDTH_PX = 240
    const val MIN_HEIGHT_PX = 160

    /**
     * 可用区域 = 屏幕 bounds 扣掉 insets。
     *
     * 所有取值都做了钳制：insets 为负、或大到超过屏幕时，保证返回的是**合法矩形**
     * （宽高至少 1px），绝不返回倒挂的 left>right。
     */
    fun usable(width: Int, height: Int, insets: SafeInsets): SafeRect {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val left = insets.left.coerceIn(0, w - 1)
        val top = insets.top.coerceIn(0, h - 1)
        val right = (w - insets.right).coerceAtLeast(left + 1).coerceAtMost(w)
        val bottom = (h - insets.bottom).coerceAtLeast(top + 1).coerceAtMost(h)
        return SafeRect(left, top, right, bottom)
    }

    /**
     * 卡片的最大宽高。
     *
     * 注意返回的是**上限**：内容比它矮时卡片要自适应内容高度（需求「不强制撑满」），
     * 所以调用方应该用 `heightIn(max = ...)` 而不是 `height(...)`。
     */
    fun maxCard(width: Int, height: Int, insets: SafeInsets, portrait: Boolean): CardSize {
        val usable = usable(width, height, insets)
        val ratio = if (portrait) PORTRAIT_HEIGHT_RATIO else LANDSCAPE_HEIGHT_RATIO
        val cardWidth = (usable.width * WIDTH_RATIO).toInt()
            .coerceAtLeast(MIN_WIDTH_PX)
            .coerceAtMost(usable.width)
        val cardHeight = (usable.height * ratio).toInt()
            .coerceAtLeast(MIN_HEIGHT_PX)
            .coerceAtMost(usable.height)
        return CardSize(cardWidth, cardHeight)
    }

    /** 把卡片摆在可用区域里水平居中、垂直居中的位置（返回窗口左上角 x,y）。 */
    fun centerIn(usable: SafeRect, cardWidth: Int, cardHeight: Int): Pair<Int, Int> {
        val x = usable.left + ((usable.width - cardWidth) / 2)
        val y = usable.top + ((usable.height - cardHeight) / 2)
        return x.coerceAtLeast(usable.left) to y.coerceAtLeast(usable.top)
    }

    /**
     * 把卡片摆在**锚点正上方**（用户 2026-10-25 真机反馈：菜单弹在屏幕中央，离桌宠十万八千里）。
     *
     * [anchor] 是桌宠当前的屏幕矩形。这是实际的定位方式：卡片贴着桌宠的上沿，
     * 水平方向与桌宠中心对齐，两端 clamp 进可用区域。
     *
     * 上方放不下（桌宠被拖到屏幕顶端、或横屏时卡片比桌宠还高）才翻到**下方**；
     * 下方也放不下就顶到可用区底部——始终保证整张卡片在安全区内，绝不压状态栏。
     *
     * 纯函数，`SafeAreaTest` 钉死。
     *
     * @param gapPx 卡片与桌宠之间的缝隙（dp 在调用侧换算）
     * @return 窗口左上角 x,y
     */
    fun anchorAbove(
        usable: SafeRect,
        anchor: SafeRect,
        cardWidth: Int,
        cardHeight: Int,
        gapPx: Int,
    ): Pair<Int, Int> {
        val x = clampX(usable, anchor.left + anchor.width / 2 - cardWidth / 2, cardWidth)

        val above = anchor.top - gapPx - cardHeight
        if (above >= usable.top) return x to above

        // 上方不够：翻到桌宠下方
        val below = anchor.bottom + gapPx
        val lowest = usable.bottom - cardHeight
        val y = when {
            below <= lowest -> below
            // 上下都放不下（卡片比屏幕还高）：贴着可用区顶，超出的部分由内部滚动消化
            lowest < usable.top -> usable.top
            else -> lowest
        }
        return x to y
    }

    /** 水平方向 clamp：卡片比可用区还宽时贴左边。 */
    private fun clampX(usable: SafeRect, x: Int, cardWidth: Int): Int {
        val maxX = usable.right - cardWidth
        return if (maxX <= usable.left) usable.left else x.coerceIn(usable.left, maxX)
    }

    /** 竖屏判定用 bounds 本身，不看系统 rotation（分屏/折叠屏下更可靠）。 */
    fun isPortrait(width: Int, height: Int): Boolean = height >= width
}