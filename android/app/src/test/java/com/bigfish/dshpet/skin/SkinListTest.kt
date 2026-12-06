package com.bigfish.dshpet.skin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 形象列表的纯逻辑（[SkinList]）。
 *
 * 这些规则都是**用户能直接看到的**：内置形象永远第一、当前使用的那个不许被停用、
 * 停用过的条目仍然留在列表里。UI 重写时它们不能跟着变，所以钉在这里。
 */
class SkinListTest {

    private fun entry(
        id: String,
        name: String = id,
        version: String = "1.0.0",
        enabled: Boolean = true,
        bytes: Long = 1024L * 512,
        fileCount: Int = 12,
    ) = SkinEntry(
        id = id,
        name = name,
        version = version,
        enabled = enabled,
        bytes = bytes,
        fileCount = fileCount,
        installedAt = 1L,
    )

    private fun state(vararg entries: SkinEntry, activeId: String? = null) =
        SkinRegistry.State(entries = entries.toList(), activeId = activeId)

    @Test
    fun builtinRowIsAlwaysFirstAndActiveWhenNothingIsSelected() {
        val rows = SkinList.rows(state(entry("a")), "内置", "永远可用")
        assertEquals(2, rows.size)
        val builtin = rows.first()
        assertTrue("第一行必须是内置形象", builtin.builtin)
        assertNull(builtin.id)
        assertTrue("activeId 为空时内置就是当前形象", builtin.active)
        assertFalse("内置形象不能被删", builtin.removable)
        assertFalse("内置形象不能被停用", builtin.canDisable)
    }

    @Test
    fun builtinStopsBeingActiveOnceAPackIsInUse() {
        val rows = SkinList.rows(state(entry("a"), activeId = "a"), "内置", "hint")
        assertFalse(rows.first().active)
        assertTrue(rows[1].active)
    }

    @Test
    fun rowsKeepRegistryOrderAndBothStates() {
        val rows = SkinList.rows(
            state(entry("a", name = "白厄"), entry("b", name = "菲比", enabled = false)),
            "内置", "hint",
        )
        assertEquals(listOf<String?>(null, "a", "b"), rows.map { it.id })
        assertTrue("启用状态要透传到行上", rows[1].enabled)
        assertFalse(rows[2].enabled)
        assertTrue("停用的条目仍然要显示", rows[2].title.startsWith("菲比"))
    }

    @Test
    fun activeEntryCannotBeDisabledFromTheList() {
        val rows = SkinList.rows(state(entry("a"), activeId = "a"), "内置", "hint")
        val active = rows[1]
        assertTrue(active.active)
        assertFalse("使用中的条目不许停用（登记簿会拒）", active.canDisable)
    }

    @Test
    fun idleEntryOffersDisableWhileDisabledEntryOffersEnable() {
        val enabledRow = SkinList.rows(state(entry("a")), "内置", "hint")[1]
        assertTrue(enabledRow.canDisable)
        assertTrue("已启用的条目按钮应该写停用", enabledRow.toggleIsDisable())

        val disabledRow = SkinList.rows(state(entry("a", enabled = false)), "内置", "hint")[1]
        assertTrue("停用的条目可以再启用", disabledRow.canDisable)
        assertFalse("已停用的条目按钮应该写启用", disabledRow.toggleIsDisable())
    }

    @Test
    fun subtitleCarriesCountAndSizeButNoId() {
        val row = SkinList.rows(state(entry("self.baie.q", bytes = 2L * 1024 * 1024, fileCount = 508)), "内置", "hint")[1]
        assertTrue(row.subtitle.contains("508 个文件"))
        assertTrue(row.subtitle.contains("2.0 MB"))
        // dsh150（用户 2026-11-18 第 2 条）：`id=xxx` 是给做包的人看的，界面上不许出现。
        assertFalse("副标题不该再暴露 id", row.subtitle.contains("id="))
    }

    @Test
    fun sizeFormattingCoversAllThreeUnits() {
        assertEquals("512 B", SkinList.size(512))
        assertEquals("1 KB", SkinList.size(1024))
        assertEquals("1.5 MB", SkinList.size(1024L * 1024 * 3 / 2))
    }

    @Test
    fun activeEntryResolvesOnlyForInstalledIds() {
        val s = state(entry("a"), activeId = "a")
        assertEquals("a", SkinList.activeEntry(s)?.id)
        assertNull("activeId 指向已删除的包时必须返回 null", SkinList.activeEntry(state(entry("a"), activeId = "gone")))
        assertNull(SkinList.activeEntry(state(entry("a"))))
    }

    /**
     * dsh231（用户 2026-11-21 拍板 4）：「shenshen 从形象列表移除」。
     *
     * 官方动作包已并进内置形象，它不再是"另一个形象"。判据是**登记 id**，不是显示名 ——
     * 这三条断言分别锁：不出现、按 id 判定（改名不影响）、残留的 activeId 显示成内置。
     */
    @Test
    fun officialActionPackIsHiddenFromRows() {
        val rows = SkinList.rows(
            state(entry("shenshen", name = "shenshen"), entry("a", name = "白厄")),
            "内置", "hint",
        )
        assertEquals("官方动作包不该出现在列表里", 2, rows.size)
        assertTrue(rows.none { it.id == "shenshen" })
        assertTrue(rows.any { it.id == "a" })
    }

    @Test
    fun officialPackHiddenByIdNotByDisplayName() {
        // 名字被改成"蓝鱼动作包"也必须照样隐藏（判据是 id）。
        val rows = SkinList.rows(state(entry("shenshen", name = "蓝鱼动作包")), "内置", "hint")
        assertEquals(1, rows.size)
    }

    @Test
    fun staleOfficialPackActiveIdShowsAsBuiltin() {
        // 登记簿里残留 activeId = shenshen（历史上手动切过去过）：列表里没它，
        // 内置这一行必须显示"使用中"，否则界面会出现"没有任何一行是当前形象"。
        val rows = SkinList.rows(state(entry("shenshen"), activeId = "shenshen"), "内置", "hint")
        assertEquals(1, rows.size)
        assertTrue("残留的官方包 activeId 要按内置展示", rows.first().active)
    }
}
