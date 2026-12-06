package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「生成子代理」形象列表（`dsh271`）：列表是**动态**的，但规则必须钉死。
 *
 * 这一层是纯 Kotlin（`MenuCatalog` 无 Android 依赖），所以能在这里把
 * "内置排第一 / 含当前形象 / 命令形状 / 内置哨兵"全部测掉，不必靠真机点。
 */
class SkinPickerMenuTest {

    private val skins = listOf<Pair<String?, String>>(
        null to "内置形象",
        "self.baie.q" to "白厄",
    )

    @Test
    fun theListContainsEverySkinWithBuiltinFirst() {
        val rows = MenuCatalog.items(
            level = MenuLevel.SKIN,
            companion = false,
            includePlaceholders = false,
            skins = skins,
        )
        assertEquals(listOf("内置形象", "白厄"), rows.map { it.label })
    }

    @Test
    fun currentSkinIsStillSelectable() {
        // 含当前形象是**有意的**（选它 = 老行为"再复制一只同形象"），不是漏过滤。
        val rows = MenuCatalog.items(MenuLevel.SKIN, false, false, skins = skins)
        assertTrue("当前形象必须在列表里", rows.any { it.command == MenuCommand.COMPANION_SPAWN_PREFIX + "self.baie.q" })
    }

    @Test
    fun builtinRowUsesTheBuiltinSentinel() {
        val rows = MenuCatalog.items(MenuLevel.SKIN, false, false, skins = skins)
        val builtin = rows.first { it.label == "内置形象" }
        assertEquals(MenuCommand.COMPANION_SPAWN_PREFIX + MenuCommand.BUILTIN_SKIN, builtin.command)
        assertNull(MenuCommand.spawnSkinIdOf(builtin.command!!))
    }

    @Test
    fun spawnCommandCarriesTheRealSkinId() {
        val rows = MenuCatalog.items(MenuLevel.SKIN, false, false, skins = skins)
        val baie = rows.first { it.label == "白厄" }
        assertEquals("self.baie.q", MenuCommand.spawnSkinIdOf(baie.command!!))
    }

    @Test
    fun emptySkinListStillOffersBuiltin() {
        // 生产里服务永远至少传内置；测试/极端情况下也不能出现"点进去是空列表"。
        val rows = MenuCatalog.items(MenuLevel.SKIN, false, false)
        assertEquals(1, rows.size)
        assertEquals("内置形象", rows.single().label)
    }

    @Test
    fun mainMenuKeepsTheSpawnEntryAsASubmenuOpener() {
        val rows = MenuCatalog.items(MenuLevel.MAIN, companion = false, includePlaceholders = false)
        val spawn = rows.first { it.id == "companion.spawn" }
        assertEquals(MenuLevel.SKIN, spawn.submenu)
        assertEquals(MenuAction.OPEN_SUBMENU, spawn.action)
    }

    @Test
    fun machineCanOpenDirectlyAtTheSkinLevel() {
        // dsh275：快捷操作卡片的按钮要**一步**弹形象列表，所以状态机必须支持"直接开到子层"。
        val machine = MenuMachine()
        assertTrue(machine.open(companion = false, level = MenuLevel.SKIN))
        assertEquals(MenuLevel.SKIN, machine.state.level)
        assertEquals(MenuPhase.ENTERING, machine.state.phase)
        assertTrue(machine.entered())
        assertEquals(MenuPhase.FROZEN, machine.state.phase)
        // 从子层返回仍是"回主菜单"，不是直接关（和长按菜单里的返回一致）。
        assertTrue(machine.back())
        assertEquals(MenuLevel.MAIN, machine.state.level)
    }

    @Test
    fun machineStillDefaultsToTheMainLevel() {
        val machine = MenuMachine()
        assertTrue(machine.open(companion = true))
        assertEquals(MenuLevel.MAIN, machine.state.level)
    }
}
