package com.bigfish.dshpet.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ActionMenu.groupClips`：动作选择器折叠面板的**分组与顺序**（dsh190）。
 *
 * 为什么它值得单独测：折叠面板在 Compose 里，JVM 单测碰不到；
 * 而"分组漏了 / 顺序变了 / 空组标题"这些错误在真机上表现为
 * "我明明勾了喂食却在动作 Tab"或"标题写着 9 但只有 8 行"——**看起来像数据坏了**。
 *
 * 这里把分组逻辑做成纯函数，就是为了让这类错误在跑单测时就红。
 */
class ActionMenuGroupingTest {

    private fun clip(id: String, name: String) = ActionClip(id = id, name = name, group = "random")

    @Test
    fun feeding_clips_split_into_the_four_approved_groups() {
        // 直接取全量喂食动作，模拟"喂食 Tab 里挑候选"的真实输入
        val feed = ActionMenu.actionsFor(MenuTop.FEED).mapIndexed { i, n -> clip("f$i", n) }
        val groups = ActionMenu.groupClips(feed)
        assertEquals(
            listOf("主食", "节日食品", "零食与甜品", "特殊食物"),
            groups.map { it.first },
        )
        assertEquals(listOf(4, 9, 5, 3), groups.map { it.second.size })
        assertEquals(21, groups.sumOf { it.second.size })
    }

    @Test
    fun action_clips_split_into_the_nine_approved_groups() {
        val action = ActionMenu.actionsFor(MenuTop.ACTION).mapIndexed { i, n -> clip("a$i", n) }
        val groups = ActionMenu.groupClips(action)
        assertEquals(9, groups.size)
        assertEquals(
            listOf("基础活动", "节日与季节", "才艺与表演", "游戏与玩具", "工作与学习",
                "日常生活", "奇幻特效", "角色表达", "余额相关"),
            groups.map { it.first },
        )
        assertEquals(listOf(11, 13, 10, 11, 8, 12, 10, 4, 6), groups.map { it.second.size })
        assertEquals(85, groups.sumOf { it.second.size })
    }

    /** 组内保持输入顺序（素材顺序 = 上架顺序），**不许重排**。 */
    @Test
    fun order_inside_a_group_follows_the_input() {
        val first = ActionMenu.actionsFor(MenuTop.FEED).first()          // 吃早餐
        val second = ActionMenu.actionsFor(MenuTop.FEED)[1]              // 吃午餐
        val groups = ActionMenu.groupClips(listOf(clip("b", second), clip("a", first)))
        assertEquals(listOf(second, first), groups.first().second.map { it.name })
    }

    /** 没有候选的组**不出标题**：空标题会让用户以为"这一类是空的、是不是坏了"。 */
    @Test
    fun empty_groups_produce_no_heading() {
        val onlyRice = ActionMenu.groupClips(listOf(clip("x", "吃早餐")))
        assertEquals(1, onlyRice.size)
        assertEquals("主食", onlyRice.first().first)
    }

    /** 表外的动作落到最后那一组 `未分类`，**不许丢**。 */
    @Test
    fun unknown_clips_go_to_the_last_unclassified_group() {
        val groups = ActionMenu.groupClips(
            listOf(
                clip("u", "形象包自带的新动作"),
                clip("f", "吃早餐"),
            ),
        )
        assertEquals(listOf("主食", ActionMenu.UNCLASSIFIED), groups.map { it.first })
        assertEquals(listOf("形象包自带的新动作"), groups.last().second.map { it.name })
    }

    /** 空输入返回空列表（UI 侧另有"当前形象还没有可用动作"的文案）。 */
    @Test
    fun empty_input_is_empty_output() {
        assertTrue(ActionMenu.groupClips(emptyList()).isEmpty())
    }

    /** 分组结果的 id 集合必须与输入完全一致 —— 这是"一个都没丢"的可执行判据。 */
    @Test
    fun no_clip_is_lost_or_duplicated() {
        val all = ActionMenu.actionsFor(MenuTop.ACTION).mapIndexed { i, n -> clip("a$i", n) }
        val ids = ActionMenu.groupClips(all).flatMap { it.second }.map { it.id }
        assertEquals(all.map { it.id }, ids)
        assertEquals(ids.size, ids.toSet().size)
    }
}
