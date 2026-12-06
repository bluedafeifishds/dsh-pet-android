package com.bigfish.dshpet.ui

/**
 * 「进形象管理页的同时，把系统文件选择器拉起来」的**一次性交接**（dsh241）。
 *
 * ## 为什么不是 `rememberSaveable` 布尔的页面参数
 * 用户 ② 的要求是「点『第三方资源导入』这一行**直接**导入形象包，不要再点一次导入按钮」。
 * 最自然的写法是在资源 Tab 里放一个 `autoPick` 标记、进页后消费 —— 但那样的标记如果是
 * **可保存状态**（`rememberSaveable` / `SavedStateHandle`），它会在**配置变更后恢复**：
 * 用户转到横屏、切深色、改字号，进页逻辑再跑一遍，**文件选择器又弹一次**。
 *
 * ## 这里的语义：进程内**一次性**信号，消费即清零
 * - [request]：资源根屏的「导入形象包」行在 `open(Page.SKIN_IMPORT)` 之前调用；
 * - [consume]：导入页在**真正拉起选择器之前**调用，返回 `true` 表示这次该拉。
 *
 * 顺序是"先 `consume()` 再 `launch()`"，所以即使页面重组、配置变更、甚至导航往返，
 * **至多只拉起一次**；进程被杀则信号自然丢失（那时页面也不在了）。
 *
 * ## 它故意不是"状态"
 * 这里没有任何订阅者、没有 `StateFlow`、没有持久化 —— 它不参与界面渲染，
 * 所以不会变成"第二条真相"。真正的形象数据永远只在 [com.bigfish.dshpet.skin.SkinStore]。
 */
object SkinPickRequest {

    @Volatile
    private var requested = false

    /** 请求"下次进形象管理页时立刻拉起选择器"。 */
    fun request() {
        requested = true
    }

    /**
     * 取走信号并清零。
     *
     * @return `true` = 这次确实有人请求过（调用方应当拉起选择器）；`false` = 没有请求。
     */
    fun consume(): Boolean {
        if (!requested) return false
        requested = false
        return true
    }
}
