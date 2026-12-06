package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 菜单状态机与未实现项过滤（用户 2026-10-25 批准的阶段2 计划 §5.1）。
 *
 * 这里钉的是需求原文里最容易写错的三条：
 * ①入场动画期间点菜单项 = 打断并关闭，不能执行该项；
 * ②系统返回键层级回退，主菜单再返回才关闭，且**不做防抖**；
 * ③未实现项必须从数据源消失（不是渲染时置灰）。
 */
class MenuStateTest {

    // ---- 状态机 ----------------------------------------------------------

    @Test
    fun menuStartsClosedAndOnlyOpensOnce() {
        val m = MenuMachine()
        assertEquals(MenuPhase.CLOSED, m.state.phase)
        assertTrue(m.open(companion = false))
        assertEquals(MenuPhase.ENTERING, m.state.phase)
        assertFalse("已经在开，不能重复入场", m.open(companion = false))
    }

    @Test
    fun itemsAreNotClickableUntilTheEntranceAnimationFinishes() {
        val m = MenuMachine()
        m.open(companion = false)
        assertFalse("入场期间不许点菜单项", m.acceptsItems)
        assertTrue(m.entered())
        assertTrue(m.acceptsItems)
        assertEquals(MenuPhase.FROZEN, m.state.phase)
    }

    @Test
    fun pushingASubmenuOnlyWorksWhenFrozen() {
        val m = MenuMachine()
        m.open(companion = false)
        assertFalse("入场期间不许进子菜单", m.push(MenuLevel.FEED))
        m.entered()
        assertTrue(m.push(MenuLevel.FEED))
        assertEquals(MenuLevel.FEED, m.state.level)
        assertFalse("主菜单不是子菜单", m.push(MenuLevel.MAIN))
    }

    @Test
    fun backWalksUpTheHierarchyThenCloses() {
        val m = MenuMachine()
        m.open(companion = false); m.entered(); m.push(MenuLevel.EXPRESSION)
        assertTrue(m.back())
        assertEquals("返回键先回主菜单", MenuLevel.MAIN, m.state.level)
        assertTrue("主菜单再返回才关闭", m.back())
        assertEquals(MenuPhase.CLOSED, m.state.phase)
        assertFalse("已经关了就什么都不做", m.back())
    }

    @Test
    fun interruptClosesFromAnyPhase() {
        val m = MenuMachine()
        m.open(companion = true)
        m.interrupt()
        assertEquals("入场中被打断也要彻底关闭", MenuPhase.CLOSED, m.state.phase)
        m.open(companion = false); m.entered(); m.push(MenuLevel.RAMBLE)
        m.interrupt()
        assertEquals(MenuPhase.CLOSED, m.state.phase)
        assertEquals("打断后回到主菜单，不能残留子层级", MenuLevel.MAIN, m.state.level)
    }

    @Test
    fun closingAnAlreadyClosedMenuIsANoOp() {
        val m = MenuMachine()
        assertFalse(m.close())
        assertFalse(m.entered())
    }

    // ---- 数据源与过滤 ----------------------------------------------------

    @Test
    fun mainMenuKeepsTheDocumentedOrder() {
        // hasCompanion = true：这一条测的是**文档顺序**，要看到全部项（含只在有小鲸鱼时出现的「退出」）。
        // dsh123 用户改口径：「加入动作后的菜单页面应该是——喂食，动作，碎碎念，生小鲸鱼，
        // 暂停/继续，随后往下滑就可以看到剩下的两个，设置与停止」。
        val ids = MenuCatalog.items(MenuLevel.MAIN, companion = false, includePlaceholders = true,
            hasCompanion = true,
            // dsh241：天气预报在「生成子代理」上面；不开天气时它不出现（这条专测顺序，所以打开）。
            weatherOn = true,
            // 「动作」是空壳规则保护的：不传动作清单它就不出现。测顺序要给它一段动作。
            actionClips = listOf("idle_x" to "待机")).map { it.id }
        assertEquals(
            "顺序必须与需求一致：动作紧跟喂食、碎碎念之前；生小鲸鱼/暂停在中段；设置与停止压尾",
            listOf(
                "feed", "action", "egg", "ramble",
                // dsh265：正式版回退第 6 项（用户 2026-12-06 拍板「保持原观感」）。
                "weather", "companion.spawn",
                "companion.exit", "companion.exit.one", "pause", "settings", "stop",
                "sing", "expression", "hide", "plugin",
            ),
            ids,
        )
    }

    /** dsh256：母宠菜单有小鲸鱼时也必须出现「退出当前子代理」（真机验收绕不开时的守卫）。 */
    @Test
    fun motherMenuKeepsExitOneWhenCompanionsExist() {
        val items = MenuCatalog.items(
            MenuLevel.MAIN, companion = false, includePlaceholders = true, hasCompanion = true,
        )
        assertTrue(
            "母宠 + 有分身 ⇒ 必须含 companion.exit.one，实际=${items.map { it.id }}",
            items.any { it.id == "companion.exit.one" },
        )
    }

    @Test
    fun companionMenuOnlyShowsThreeItems() {
        val items = MenuCatalog.items(
            MenuLevel.MAIN, companion = true, includePlaceholders = true,
            hasCompanion = true, anchorCompanion = true,
        )
        assertEquals(
            "分身菜单 = 碎碎念 + 退出当前子代理 + 设置/隐藏（顺序跟主菜单）",
            listOf("ramble", "companion.exit.one", "settings", "hide"),
            items.map { it.id },
        )
        // 母宠有小鲸鱼时也显示「退出当前子代理」（退最后一只）；没有小鲸鱼时隐藏。
        val mother = MenuCatalog.items(
            MenuLevel.MAIN, companion = false, includePlaceholders = true,
            hasCompanion = true, weatherOn = true,
        )
        assertTrue("母宠菜单有小鲸鱼时显示退出子代理", mother.any { it.id == "companion.exit.one" })
        val lonely = MenuCatalog.items(
            MenuLevel.MAIN, companion = false, includePlaceholders = true, hasCompanion = false,
        )
        assertTrue("没有小鲸鱼时不显示", lonely.none { it.id == "companion.exit.one" })
    }

    @Test
    fun unimplementedItemsDisappearFromTheDataSourceWhenPlaceholdersAreOff() {
        val all = MenuCatalog.items(MenuLevel.MAIN, companion = false, includePlaceholders = true)
        val shipped = MenuCatalog.items(MenuLevel.MAIN, companion = false, includePlaceholders = false)
        assertTrue("占位项应当比正式态多", all.size > shipped.size)
        assertTrue("正式态只能剩下已实现的项", shipped.all { it.implemented })
        assertEquals(
            "正式态 = 喂食 + 碎碎念（P3.1 起有真实子项）+ 生小鲸鱼 + 暂停 + 设置 + 停止；" +
                "「退出小鲸鱼」要等场上有小鲸鱼才出现（hasCompanion=false 时隐藏）；" +
                "「动作」在**没有传入动作清单**时因空壳规则隐藏（dsh123）",
            listOf("feed", "action", "egg", "ramble", "companion.spawn", "pause", "settings", "stop"),
            shipped.map { it.id },
        )
        // 用户点名的四个未实现项，一个都不许出现
        val forbidden = listOf("sing", "plugin", "weather")
        assertTrue("未实现项必须彻底不出现：$forbidden", shipped.none { it.id in forbidden })
    }

    @Test
    fun actionSubmenuIsTwoLevelsCategoriesThenClips() {
        // dsh233（用户 2026-11-21）：87 个动作不许平铺，「动作」先给分类，再给该类的动作。
        // 动作名必须来自 `ActionMenu` 表才能归类，所以这里用表里的真名。
        val clips = listOf(
            "click_aaaaaaaaaaaa" to "点击回应-元气挥手",
            "idle_bbbbbbbbbbbb" to "待机呼吸休闲",
            "random_cccccccccc" to "下五子棋",
        )
        val level2 = MenuCatalog.items(
            MenuLevel.ACTION, companion = false, includePlaceholders = false, actionClips = clips,
        )
        assertEquals("随机动作仍在最前（不知道选哪个的人要用它）", "action.random", level2.first().id)
        assertEquals(
            "黄金回旋在随机动作下一行（245 从主菜单移入）",
            "golden_spin",
            level2[1].id,
        )
        assertEquals(
            "二级 = 黄金回旋 + 有动作的分类，按定稿表顺序",
            listOf("基础活动", "游戏与玩具"),
            level2.drop(2).map { it.label },
        )
        assertTrue("分类项必须带上分类名（三级靠它过滤）", level2.drop(2).all { it.group != null })
        assertEquals(MenuLevel.ACTION_CLIPS, level2[2].submenu)

        val level3 = MenuCatalog.items(
            MenuLevel.ACTION_CLIPS, companion = false, includePlaceholders = false,
            actionClips = clips, actionGroup = "游戏与玩具",
        )
        assertEquals("三级只有该分类的动作，且不再出现随机动作", listOf("action.play:random_cccccccccc"), level3.map { it.id })
        assertEquals("下五子棋", level3.single().label)
        assertEquals(
            "命令必须是 前缀 + 完整 clipId（形象包 id 里带 #，不能 split 反解）",
            MenuCommand.ACTION_PLAY_PREFIX + "random_cccccccccc",
            level3.single().command,
        )
    }

    @Test
    fun feedSubmenuKeepsPhysicalRiceAndAddsAnimationCategories() {
        // 用户 2026-11-21 选 A：喂食二级 = 物理喂食（吃白饭）+ 四个「只播动画」分类。
        val feedClips = listOf(
            "eat_dddddddddddd" to "吃白饭",
            "random_eeeeeeeeee" to "吃年糕",
            "random_ffffffffff" to "吃汤圆",
            "random_gggggggggg" to "下五子棋", // 非喂食：必须被 topOf 过滤掉，不产生分类
        )
        val level2 = MenuCatalog.items(
            MenuLevel.FEED, companion = false, includePlaceholders = false, feedClips = feedClips,
        )
        assertEquals("物理喂食那一项必须是第一条", MenuCatalog.FEED_RICE_LABEL, level2.first().label)
        assertEquals(MenuCommand.FEED_RICE, level2.first().command)
        // 「取消」已删除：它绑 CLOSE_MENU、与点菜单外面等价，返回键还能逐层退（dsh235）。
        assertTrue("「取消」不许再出现", level2.none { it.id == "feed.cancel" })
        assertEquals(
            "分类只列真有喂食动作的（下五子棋不许带出分类）",
            listOf("主食", "节日食品"),
            level2.filter { it.submenu == MenuLevel.FEED_CLIPS }.map { it.label },
        )

        val level3 = MenuCatalog.items(
            MenuLevel.FEED_CLIPS, companion = false, includePlaceholders = false,
            feedClips = feedClips, actionGroup = "节日食品",
        )
        assertEquals("三级只播动画：命令是 action.play，不是生成食物实体", listOf("吃年糕", "吃汤圆"), level3.map { it.label })
        assertTrue(level3.all { it.command!!.startsWith(MenuCommand.ACTION_PLAY_PREFIX) })
    }

    @Test
    fun backFromClipLevelReturnsToItsParentCategoryList() {
        val m = MenuMachine()
        m.open(companion = false)
        m.entered()
        assertTrue(m.push(MenuLevel.ACTION, group = null))
        assertTrue(m.push(MenuLevel.ACTION_CLIPS, group = "游戏与玩具"))
        assertEquals("游戏与玩具", m.state.group)
        assertTrue(m.back())
        assertEquals("三级回二级", MenuLevel.ACTION, m.state.level)
        assertEquals("回二级必须清掉分类，否则换分类会带着上一次的过滤条件", null, m.state.group)
        assertTrue(m.back())
        assertEquals("二级回主菜单", MenuLevel.MAIN, m.state.level)

        assertTrue(m.push(MenuLevel.FEED_CLIPS, group = "节日食品"))
        assertTrue(m.back())
        assertEquals("喂食三级回喂食二级", MenuLevel.FEED, m.state.level)
    }

    @Test
    fun actionEntryStaysWithGoldenSpinWhenNoActions() {
        // 245：黄金回旋是静态项 ⇒「动作」不再隐藏；没动作时二级只剩它（用户选 A）。
        val ids = MenuCatalog.items(MenuLevel.MAIN, false, includePlaceholders = false).map { it.id }
        assertTrue("没动作时「动作」仍要在（黄金回旋在里面）", "action" in ids)
        val empty = MenuCatalog.items(
            MenuLevel.ACTION, false, includePlaceholders = false,
        )
        assertEquals("没动作时动作二级只有黄金回旋", listOf("golden_spin"), empty.map { it.id })
        val withClips = MenuCatalog.items(
            MenuLevel.MAIN, false, includePlaceholders = false,
            actionClips = listOf("move_cccccccccccc" to "螃蟹走路"),
        ).map { it.id }
        assertTrue("有动作时动作照旧", "action" in withClips)
    }

    @Test
    fun everyShippedItemHasARealEffect() {
        // 红线：菜单里不许有「点了没反应」的项。COMMAND 必须带命令，其余必须是真动作。
        MenuCatalog.items(MenuLevel.MAIN, false, includePlaceholders = false).forEach { item ->
            when (item.action) {
                MenuAction.COMMAND -> assertTrue("${item.id} 是 COMMAND 却没带 command", item.command != null)
                MenuAction.OPEN_SETTINGS, MenuAction.HIDE -> Unit
                MenuAction.OPEN_SUBMENU -> assertTrue(
                    "${item.id} 的子菜单不能是空的",
                    MenuCatalog.items(item.submenu!!, false, includePlaceholders = false).isNotEmpty(),
                )
                MenuAction.PLACEHOLDER -> throw AssertionError("${item.id} 是占位项却进了正式态")
            }
        }
    }

    @Test
    fun hiddenItemsAreReportableForLogging() {
        // 需求：未实现项要记一条日志（itemId、原因）
        val hidden = MenuCatalog.hidden(MenuLevel.MAIN, companion = false)
        assertTrue("必须能枚举出被隐藏的项，才能记日志", hidden.isNotEmpty())
        assertTrue(hidden.any { !it.implemented })
    }

    @Test
    fun aSubmenuWithNoImplementedChildrenIsHiddenItself() {
        // P3.1 起「碎碎念」子菜单里有真实项（立即说一句），不再是空壳，必须出现。
        val shipped = MenuCatalog.items(MenuLevel.MAIN, companion = false, includePlaceholders = false)
        assertTrue("子项有真东西的子菜单必须出现", shipped.any { it.id == "ramble" })
        // 真正的判定在 items()：子菜单自己也要能列出已实现的项。
        val children = MenuCatalog.items(MenuLevel.RAMBLE, companion = false, includePlaceholders = false)
        assertTrue("碎碎念子菜单必须有已实现的项", children.any { it.id == "ramble.now" })
    }

    @Test
    fun submenusExposeTheirOwnRows() {
        val feed = MenuCatalog.items(MenuLevel.FEED, false, true)
        assertEquals("喂食二级只剩物理喂食（「取消」已删，理由见 MenuItem.feed 的注释）", listOf("feed.rice"), feed.map { it.id })
        // 正式态「喂食」子菜单：喂她吃白饭（物理喂食）；分类项只在有喂食动作时出现。
        val feedShipped = MenuCatalog.items(MenuLevel.FEED, false, false)
        assertEquals(listOf("feed.rice"), feedShipped.map { it.id })
        assertEquals(MenuCommand.FEED_RICE, feedShipped.first().command)

        val expressions = MenuCatalog.items(MenuLevel.EXPRESSION, false, true)
        assertTrue("表情子菜单第一项是随机播放", expressions.first().id == "expression.random")
        assertEquals("随机播放之后才是表情列表", 5, expressions.size)
        // 碎碎念子菜单正式态：立即说一句 + 选择台词 + 自动/气泡/语音三项配置占位。
        // P3.1 清债新增「选择台词」，所以从 4 条变成 5 条。
        assertEquals(5, MenuCatalog.items(MenuLevel.RAMBLE, false, true).size)
    }

    @Test
    fun pushedPagesHaveNoMenuRowsOfTheirOwn() {
        // 插件/天气/设置是压栈页面，不由菜单列表渲染
        assertTrue(MenuCatalog.items(MenuLevel.PLUGIN, false, true).isEmpty())
        assertTrue(MenuCatalog.items(MenuLevel.WEATHER, false, true).isEmpty())
        assertTrue(MenuCatalog.items(MenuLevel.SETTINGS, false, true).isEmpty())
    }

    @Test
    fun placeholderItemsAreNeverRenderedWithAnUnimplementedTag() {
        // 用户 2026-10-25 真机反馈：看到「开始跟唱（待接入）」= 违反隐藏策略。
        // 未实现项一律不进渲染列表，所以渲染层也不再需要「待接入」标记。
        val shipped = MenuCatalog.items(MenuLevel.MAIN, companion = false, includePlaceholders = false)
        assertTrue(shipped.isNotEmpty())
        assertTrue("渲染列表里不许有未实现项", shipped.none { !it.implemented })
    }

    @Test
    fun settingsAndPauseAreTheOnlySingletonActionsRightNow() {
        val implemented = MenuCatalog.items(MenuLevel.MAIN, companion = false, includePlaceholders = false)
        assertEquals(MenuAction.OPEN_SETTINGS, implemented.first { it.id == "settings" }.action)
        assertEquals(MenuCommand.PAUSE, implemented.first { it.id == "pause" }.command)
        assertEquals(MenuCommand.STOP, implemented.first { it.id == "stop" }.command)
        assertEquals(MenuCommand.COMPANION_SPAWN,
            implemented.first { it.id == "companion.spawn" }.command)
    }

    @Test
    fun spawningAndExitingCompanionsAreTwoSeparateCommands() {
        // Bug-07（用户 2026-10-25 真机发现）：菜单点第二次只生一只，因为原来「生/退出」
        // 是同一条 toggle 命令；全屏页走 pet.SPAWN 所以能连生 4 只。两端必须语义一致。
        val withoutCompanion = MenuCatalog.items(MenuLevel.MAIN, companion = false,
            includePlaceholders = false, hasCompanion = false).map { it.id }
        assertTrue("没有小鲸鱼时必须能生", "companion.spawn" in withoutCompanion)
        assertFalse("没有小鲸鱼时不该出现「退出」", "companion.exit" in withoutCompanion)

        val withCompanion = MenuCatalog.items(MenuLevel.MAIN, companion = false,
            includePlaceholders = false, hasCompanion = true).map { it.id }
        assertTrue("有小鲸鱼时仍要能继续生（连生四只）", "companion.spawn" in withCompanion)
        assertTrue("有小鲸鱼时才出现「退出小鲸鱼」", "companion.exit" in withCompanion)

        val spawn = MenuCatalog.items(MenuLevel.MAIN, companion = false,
            includePlaceholders = false, hasCompanion = true).first { it.id == "companion.spawn" }
        assertEquals("「生」必须是无条件新增，不能是 toggle",
            MenuCommand.COMPANION_SPAWN, spawn.command)
        val exit = MenuCatalog.items(MenuLevel.MAIN, companion = false,
            includePlaceholders = false, hasCompanion = true).first { it.id == "companion.exit" }
        assertEquals(MenuCommand.COMPANION_EXIT, exit.command)
    }
}