package com.bigfish.dshpet.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 动作 / 喂食的分类与过滤（dsh116）。
 *
 * 用户死命令（原话）：「在读取素材库的 clips 时，请给动作打上标签（food / action）。
 * 在渲染"动作选择器"的列表时，**直接在数据源过滤掉所有属于喂食的 clip，绝不能在 UI 层做隐藏**」
 * 「动作列表除去喂食类的动作不可以出现在喂食中，不然你在喂食中出现一个下五子棋的选项，多别扭」。
 */
class ActionCatalogTest {

    private val clips = listOf(
        ActionClip("click_1", "点击回应-元气挥手", "click"),
        ActionClip("move_1", "螃蟹走路", "move"),
        ActionClip("idle_1", "待机呼吸休闲", "idle"),
        ActionClip("random_1", "下五子棋", "random"),
        ActionClip("eat_1", "吃白饭", "eat"),
        ActionClip("food_1", "喝奶茶", "food"),
    )

    @Test
    fun `food clips are tagged by group and never by their name`() {
        assertTrue(ActionCatalog.isFood(ActionClip("x", "吃白饭", "eat")))
        assertTrue("官方包的备用分组名也要认", ActionCatalog.isFood(ActionClip("y", "随便", "food")))
        // 名字里带"吃"的才艺动作不能被误判
        assertFalse("名字不能当判据", ActionCatalog.isFood(ActionClip("z", "吃我一拳", "random")))
        assertEquals(setOf(ActionTag.ACTION), ActionCatalog.tagsOf(ActionClip("m", "螃蟹走路", "move")))
    }

    @Test
    fun `the action picker never sees a feeding clip`() {
        val picked = ActionCatalog.select(clips, ActionPurpose.ACTION).map { it.id }
        assertTrue("动作列表必须排除 eat", "eat_1" !in picked)
        assertTrue("food 分组也要排除", "food_1" !in picked)
        assertTrue("才艺动作要留下", "random_1" in picked)
        assertEquals("排除 2 个喂食类", 4, picked.size)
    }

    @Test
    fun `the feeding picker only sees feeding clips`() {
        val picked = ActionCatalog.select(clips, ActionPurpose.FEEDING).map { it.id }
        assertEquals(listOf("eat_1", "food_1"), picked)
        assertFalse("下五子棋绝不能出现在喂食里", "random_1" in picked)
    }

    @Test
    fun `acts pool excludes the core engine groups`() {
        val acts = ActionCatalog.selectActs(clips).map { it.id }
        // clips: click/move/idle/random/eat/food -> 只有 random 是“动作”
        assertEquals(listOf("random_1"), acts)
    }

    @Test
    fun `saving sanitizes stale or hand edited ids`() {
        // 手改 JSON / 换形象后旧 id 失效 / 把喂食 id 塞进动作配置——都要在保存入口被剔除。
        val clean = ActionCatalog.sanitize(
            clips = clips,
            purpose = ActionPurpose.ACTION,
            ids = listOf("click_1", "eat_1", "ghost_clip", "click_1", "  ", "random_1"),
        )
        assertEquals(listOf("click_1", "random_1"), clean)
    }

    @Test
    fun `order is preserved so the picker looks stable`() {
        val ids = clips.map { it.id }
        assertEquals(ids, ActionCatalog.select(clips, ActionPurpose.ALL).map { it.id })
    }

    /**
     * dsh231：必需组兜底的**合成副本**不许进用户可选列表，但要在 `ALL` 里留得下。
     *
     * 背景（真机实测过）：素材包缺 `eat` 组时 `SkinCatalog` 复制一段真实动作、只改 group、id 不变，
     * 于是动作列表里出现**两条同名**。用户看到的是"同一动作两个条目"，
     * 而它其实是引擎占位。修法必须在**数据层**（用户 2026-11-07 死命令：不许 UI 隐藏）。
     */
    @Test
    fun `synthetic engine placeholders never reach the pickers`() {
        val withPlaceholder = clips + ActionClip(
            id = "random_1", // 与真实动作同一个 id（同 id = 同一份帧缓存）
            name = "下五子棋",
            group = "eat",
            synthetic = true,
        )
        val actions = ActionCatalog.select(withPlaceholder, ActionPurpose.ACTION).map { it.id }
        assertEquals("动作列表里只能有一个 random_1（真实那条）", 1, actions.count { it == "random_1" })
        assertEquals("合成副本不能顶替真实动作", 4, actions.size)

        val feeding = ActionCatalog.select(withPlaceholder, ActionPurpose.FEEDING)
        assertTrue("合成副本即使 group=eat 也不进喂食", feeding.none { it.synthetic })
        assertEquals(listOf("eat_1", "food_1"), feeding.map { it.id })

        assertEquals("ALL 要保留它（dump 靠它看组齐不齐）", 7, ActionCatalog.select(withPlaceholder, ActionPurpose.ALL).size)

        // 保存入口同样要挡住：手改 JSON 塞进合成 id 也要被剔除。
        val clean = ActionCatalog.sanitize(
            clips = withPlaceholder,
            purpose = ActionPurpose.ACTION,
            ids = listOf("random_1"),
        )
        assertEquals(listOf("random_1"), clean)
        assertEquals(
            "喂食配置里塞合成 id 必须被剔除",
            emptyList<String>(),
            ActionCatalog.sanitize(withPlaceholder, ActionPurpose.FEEDING, listOf("random_1")),
        )
    }
}