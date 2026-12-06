package com.bigfish.dshpet.ui

import com.bigfish.dshpet.pool.InteractionPool
import com.bigfish.dshpet.pool.PhraseConfig
import com.bigfish.dshpet.pool.PhraseState
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh256：第三方形象下互动池不再出现内置台词（用户验收 152 后的原话：
 * 「互动池处在第三方形象时还有内置台词（点击后显示内置桌宠的碎碎念）」）。
 *
 * ⚠️ 这是**源码结构 + 数据层**断言，不是 UI 运行时测试；真机观感要装机验。
 */
class PoolBuiltinGateTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        return candidates.map { File(it) }.firstOrNull { it.isFile }
            ?.readText(Charsets.UTF_8)
            ?: error("找不到 $relative")
    }

    private fun res(relative: String): String {
        val candidates = listOf("src/main/res/$relative", "app/src/main/res/$relative")
        return candidates.map { File(it) }.firstOrNull { it.isFile }?.readText(Charsets.UTF_8)
            ?: error("找不到 res/$relative")
    }

    @Test
    fun builtinPhrasesOnlyExistForTheBuiltinSkin() {
        val section = source("ui/PoolPhraseSection.kt")
        assertTrue(
            "要按当前形象判断，而不是无条件列内置",
            section.contains("PetRuntime.skinPhraseInfo") &&
                section.contains("val builtinSkin = phraseInfo.skinId == null"),
        )
        assertTrue(
            "第三方形象下 builtin 必须取空（屏蔽入口/恢复入口/预览/摘要都靠它自然消失）",
            section.contains("if (builtinSkin) PhraseBook.builtinFor(state) else emptyList()"),
        )
        assertTrue(
            "摘要行也不许再写「使用内置台词」",
            section.contains("builtinSkin -> stringResource(R.string.pool_using_builtin)"),
        )
    }

    @Test
    fun theHiddenBuiltinDataIsKeptOnPurpose() {
        // 屏蔽数据必须原样留在 PhrasePool.json：切回内置形象还要用它。
        val pool = InteractionPool(
            phrases = mapOf(
                PhraseState.IDLE to PhraseConfig(
                    enabled = true,
                    hiddenBuiltin = listOf("我不喜欢这句"),
                ),
            ),
        )
        val json = pool.toPhrasesJson()
        assertTrue("hiddenBuiltin 必须仍然写盘", json.contains("hiddenBuiltin"))
        assertTrue(json.contains("我不喜欢这句"))

        val section = source("ui/PoolPhraseSection.kt")
        assertTrue("恢复入口还在（数据没被删）", section.contains("config.copy(hiddenBuiltin = emptyList())"))
        assertTrue("屏蔽弹窗的写回还在", section.contains("config.copy(hiddenBuiltin = next)"))
    }

    @Test
    fun theCardItselfSurvivesForThirdPartySkins() {
        val section = source("ui/PoolPhraseSection.kt")
        // 卡片本体（开关 / 摘要 / 编辑入口）不许被 builtinSkin 条件包住。
        assertTrue("卡片本体必须还在", section.contains("SettingsCard {"))
        assertTrue("写台词/编辑入口必须还在", section.contains("R.string.pool_edit"))
        assertTrue(
            "编辑按钮不能在 builtinSkin 分支里",
            section.contains(
                "TextButton(onClick = { if (onOpenEditor != null) onOpenEditor(state) else editing = true })",
            ),
        )
        // 整卡早退只允许因为"这个状态被关掉"，不许因为"不是内置形象"。
        assertTrue(
            "只允许因 enabled=false 早退",
            section.contains("if (!config.enabled) return@SettingsCard"),
        )
        assertFalse(
            "禁止按形象整卡早退（否则第三方形象连写台词的地方都没了）",
            section.contains("if (!builtinSkin) return@SettingsCard"),
        )
    }

    @Test
    fun theFeedSlotNoteNoLongerClaimsAModuleThatDoesNotExist() {
        val zh = res("values/strings.xml")
        val line = zh.lines().first { it.contains("name=\"action_feed_consume_note\"") }
        assertFalse("旧文案是假话，必须改掉", line.contains("等喂食模块接入后"))
        assertTrue("要说清楚什么时候演", line.contains("长时间闲着"))
        assertTrue("用「演一遍」不说「吃一遍」（没有食物、循环播）", line.contains("演一遍"))
        assertTrue("「白饭无关」这半句仍然对，必须保留", line.contains("白饭"))
        assertFalse("不写具体分钟数", line.contains("5 分钟") || line.contains("300"))
    }
}
