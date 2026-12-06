package com.bigfish.dshpet.actions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FR-09 数据层（dsh188）：**动作菜单的显式分组表**。
 *
 * ## 这一批钉的是什么
 *
 * 素材只给 `category`（`random` 89 / `events` 6 / `click` 5 / `move` 3 / `turn`·`drag`·`idle` 各 1），
 * **`random` 占 84%**，和用户定的 9 个分类完全对不上；按名字猜又会把 `吃我一拳` 判成喂食。
 * 所以分组来自用户 2026-11-19 定稿的 md，由脚本转成 [ActionMenu.groups]。
 *
 * **这张表一旦漂移，菜单就会把喂食塞进动作列表（或反之）—— 而那是最容易"看起来正常"的错误。**
 *
 * ## 数量口径（用户定稿，别改）
 *
 * 喂食 **21**（4 / 9 / 5 / 3）+ 动作 **85**（11 / 13 / 10 / 11 / 8 / 12 / 10 / 4 / 6）= **106**。
 */
class ActionMenuTest {

    @Test
    fun total_is_106_and_splits_21_feeding_plus_85_actions() {
        assertEquals(106, ActionMenu.totalActions)
        assertEquals(21, ActionMenu.actionsFor(MenuTop.FEED).size)
        assertEquals(85, ActionMenu.actionsFor(MenuTop.ACTION).size)
        // 4 + 9 = 13 个子分类
        assertEquals(13, ActionMenu.groups.size)
        assertEquals(4, ActionMenu.groupsFor(MenuTop.FEED).size)
        assertEquals(9, ActionMenu.groupsFor(MenuTop.ACTION).size)
    }

    @Test
    fun every_subgroup_matches_the_counts_the_user_approved() {
        val feed = ActionMenu.groupsFor(MenuTop.FEED).associate { it.name to it.actions.size }
        assertEquals(
            mapOf("主食" to 4, "节日食品" to 9, "零食与甜品" to 5, "特殊食物" to 3),
            feed,
        )
        val action = ActionMenu.groupsFor(MenuTop.ACTION).associate { it.name to it.actions.size }
        assertEquals(
            mapOf(
                "基础活动" to 11,
                "节日与季节" to 13,
                "才艺与表演" to 10,
                "游戏与玩具" to 11,
                "工作与学习" to 8,
                "日常生活" to 12,
                "奇幻特效" to 10,
                "角色表达" to 4,
                "余额相关" to 6,
            ),
            action,
        )
    }

    /** 同名动作不许出现两次：分组表用 map 索引，重复会让后一条**静默**顶掉前一条。 */
    @Test
    fun no_action_name_appears_twice_and_none_is_blank() {
        val names = ActionMenu.groups.flatMap { it.actions }
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.none { it.isBlank() })
        // 名字首尾空白同样会让"按名字查表"落空
        assertTrue(names.all { it == it.trim() })
    }

    /** 喂食与动作**交集必须为空**：一个动作不能同时出现在两个入口。 */
    @Test
    fun feeding_and_actions_are_disjoint() {
        val feed = ActionMenu.actionsFor(MenuTop.FEED).toSet()
        val action = ActionMenu.actionsFor(MenuTop.ACTION).toSet()
        assertEquals(emptySet<String>(), feed.intersect(action))
    }

    /** 数据源过滤：动作菜单里**不许**出现任何喂食动作（项目红线：数据层过滤，不在 UI 隐藏）。 */
    @Test
    fun action_menu_contains_no_feeding_group() {
        val menu = ActionMenu.actionMenu()
        assertEquals(9, menu.size)
        assertTrue(menu.all { it.top == MenuTop.ACTION })
        assertEquals(85, menu.sumOf { it.actions.size })
        val feedNames = ActionMenu.actionsFor(MenuTop.FEED).toSet()
        assertTrue(menu.none { g -> g.actions.any { it in feedNames } })
    }

    /** 用户点名的三处分组（第二轮专门改过的）——钉住，防止有人"按直觉"挪回去。 */
    @Test
    fun the_three_groups_the_user_reassigned_stay_put() {
        assertEquals("才艺与表演", ActionMenu.groupOf("整体换装试色")?.name)
        assertEquals("日常生活", ActionMenu.groupOf("是啊，吃什么")?.name)
        // 素材里**只有"重力"那一条**，"重心"是原清单的笔误，不该出现在表里
        assertEquals("奇幻特效", ActionMenu.groupOf("原地重力下蹲压缩")?.name)
        assertNull(ActionMenu.groupOf("原地重心下蹲压缩"))
    }

    /** 「吃」字开头的都在喂食，但含"吃"的不一定 —— 这条钉的是"不靠关键字猜"这条红线。 */
    @Test
    fun feeding_follows_the_table_not_the_word_eat() {
        assertEquals(MenuTop.FEED, ActionMenu.topOf("吃年糕"))
        assertEquals(MenuTop.FEED, ActionMenu.topOf("偷吃零食被抓住"))
        assertEquals(MenuTop.FEED, ActionMenu.topOf("吃Token"))
        // 表里没有"吃我一拳"（素材里也没有），这里验的是判据不是名字：
        // 一个**含着吃字**但不在喂食表里的名字必须判为未知，而不是被关键字规则吞进喂食。
        assertNull(ActionMenu.topOf("吃我一拳"))
    }

    /** 未知动作**落到「未分类」并且仍在动作菜单里**，不许抛异常、不许静默消失。 */
    @Test
    fun unknown_action_falls_back_instead_of_vanishing() {
        val reported = mutableListOf<String>()
        val g = ActionMenu.classify("某个还没收纳的新动作") { reported.add(it) }
        assertEquals(ActionMenu.UNCLASSIFIED, g.name)
        assertEquals(MenuTop.ACTION, g.top)
        assertEquals(listOf("某个还没收纳的新动作"), g.actions)
        assertEquals(listOf("某个还没收纳的新动作"), reported)

        // 表里有的动作不会触发回调
        val known = mutableListOf<String>()
        val knownGroup = ActionMenu.classify("吃年糕") { known.add(it) }
        assertEquals("节日食品", knownGroup.name)
        assertEquals(emptyList<String>(), known)
    }

    /** 查表要吃掉首尾空白（素材名/配置名可能带空格）。 */
    @Test
    fun lookup_trims_whitespace() {
        assertNotNull(ActionMenu.groupOf("  吃年糕  "))
        assertEquals(MenuTop.FEED, ActionMenu.topOf(" 吃年糕"))
    }

    /** `ActionCatalog` 必须优先用这张表：喂食类素材 group 是 `random` 也要能判对。 */
    @Test
    fun catalog_prefers_the_table_over_the_asset_group() {
        // 真机上"吃年糕"落在 anim/random 下：只看 group 会误判成动作
        val moonCake = ActionClip(id = "x1", name = "吃年糕", group = "random")
        assertEquals(setOf(ActionTag.FOOD), ActionCatalog.tagsOf(moonCake))
        assertEquals(ActionPurpose.FEEDING, purposeOf(moonCake))
        // 反向：素材 group 叫 eat 但表里说是动作 ⇒ 以表为准
        val notFood = ActionClip(id = "x2", name = "写代码", group = "eat")
        assertEquals(setOf(ActionTag.ACTION), ActionCatalog.tagsOf(notFood))
        // 表里没有 ⇒ 才退回旧的 group 判据（形象包自带动作走这条）
        val unknown = ActionClip(id = "x3", name = "形象包自带动作", group = "eat")
        assertEquals(setOf(ActionTag.FOOD), ActionCatalog.tagsOf(unknown))
    }

    private fun purposeOf(clip: ActionClip): ActionPurpose =
        if (ActionCatalog.select(listOf(clip), ActionPurpose.FEEDING).isNotEmpty()) {
            ActionPurpose.FEEDING
        } else {
            ActionPurpose.ACTION
        }
}
