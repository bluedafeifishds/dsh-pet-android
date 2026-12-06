package com.bigfish.dshpet.ui.glass

import android.os.Build

/**
 * 液态玻璃的**三档降级**（dsh157）。
 *
 * 为什么要分档：真折射来自 AGSL `RuntimeShader`，只有 **API 33（Tiramisu）** 才有；
 * **API 31~32（S）** 只有 `RenderEffect` 的模糊；**API 30（本项目 minSdk）** 两者都没有，
 * 只能退回"半透明底 + 描边"。三档必须是**同一套组件**、视觉连贯地退化，
 * 而不是低版本直接白屏或崩。
 *
 * 判定必须只依赖 [Build.VERSION.SDK_INT]（不依赖运行时探测）：同一台设备每次进来档位要一致，
 * 否则用户会看到玻璃风格在页面间跳变。
 *
 * **文案红线（dsh150 用户明令）**：界面上禁止出现 AGSL / RuntimeShader / RenderEffect / px / dp
 * 这类开发期措辞。所以本类分两个出口：
 * - [label] / [shortLabel]：**给人看的人话**，只许出现在 UI 与吐司里；
 * - [technicalName]：技术名，**只许出现在 dump / 日志**里。
 */
enum class GlassTier {
    /** API 30：无模糊无折射——半透明染色 + 1dp 内描边。 */
    SOLID,

    /** API 31~32：背景模糊（`RenderEffect.createBlurEffect`）。 */
    BLUR,

    /** API 33+：真折射（AGSL `RuntimeShader`，边缘弯折 + 可选色散）。 */
    REFRACT,
    ;

    /** 界面上用的人话（完整版）。 */
    val label: String
        get() = when (this) {
            REFRACT -> "清晰折射"
            BLUR -> "柔和模糊"
            SOLID -> "半透明"
        }

    /** 按钮等窄位置用的人话（更短）。 */
    val shortLabel: String
        get() = when (this) {
            REFRACT -> "折射"
            BLUR -> "模糊"
            SOLID -> "纯色"
        }

    /**
     * 技术名：仅供 `dumpsys` / 日志 / 验收报告使用。
     * **绝对不要**把它塞进任何 Text 组件。
     */
    val technicalName: String
        get() = when (this) {
            REFRACT -> "REFRACT(RuntimeShader/AGSL, API33+)"
            BLUR -> "BLUR(RenderEffect, API31-32)"
            SOLID -> "SOLID(no blur, API30)"
        }

    companion object {

        /** 系统实际支持的档位。 */
        fun of(sdk: Int = Build.VERSION.SDK_INT): GlassTier = when {
            sdk >= Build.VERSION_CODES.TIRAMISU -> REFRACT
            sdk >= Build.VERSION_CODES.S -> BLUR
            else -> SOLID
        }
    }
}
