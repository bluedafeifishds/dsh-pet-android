package com.bigfish.dshpet.skin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 形象包动作名 → 引擎动画组的映射（用户 2026-11-01 第 3 条拍板的兜底链）。
 *
 * 这段逻辑错了的表现很难看：缺 `click` 组 = 点了没反应；缺 `drag` 组 = `PetEngine`
 * 初始化时 `groups.getValue("drag")` 直接抛异常，宠物起不来。所以每个必需组都必须有值。
 */
class SkinCatalogTest {

    private val required = listOf("idle", "move", "turn", "click", "drag")

    @Test
    fun fullPackMapsEveryGroupToItsOwnAction() {
        val map = SkinCatalog.mapGroups(listOf("idle", "walk", "daze", "feed"))
        assertEquals("idle", map["idle"])
        assertEquals("walk", map["move"])
        assertEquals("walk", map["turn"])
        assertEquals("daze", map["click"])
        assertEquals("daze", map["drag"])
        assertEquals("feed", map["eat"])
    }

    @Test
    fun everyRequiredGroupIsAlwaysPresentWhenThePackHasIdle() {
        val map = SkinCatalog.mapGroups(listOf("idle"))
        for (group in required) {
            assertTrue("缺组 $group 会让引擎抛异常", map.containsKey(group))
            assertEquals("只剩 idle 时所有组都该退到 idle", "idle", map[group])
        }
        assertEquals("idle", map["eat"])
    }

    @Test
    fun walkOnlyPackStillFillsClickAndDragFromIdle() {
        val map = SkinCatalog.mapGroups(listOf("idle", "walk"))
        assertEquals("walk", map["move"])
        assertEquals("idle", map["click"])
        assertEquals("idle", map["drag"])
    }

    @Test
    fun realBaieActionNamesAreCovered() {
        // 真实包（白厄 0.1.0）的动作名：多出 ascended_* 这类扩展动作，不能干扰映射。
        val map = SkinCatalog.mapGroups(
            listOf("idle", "walk", "daze", "feed", "ascended_idle", "ascended_walk"),
        )
        assertEquals(6, map.size)
        assertEquals("walk", map["turn"])
    }

    @Test
    fun noIdleMeansNothingToPlay() {
        // idle 都没有 = 这个包不可播：[SkinCatalog.build] 会返回 null 让服务退回内置。
        // 注意其它组仍会映射出去（walk 还在），所以判据是"没有 idle"，不是"映射为空"。
        val map = SkinCatalog.mapGroups(listOf("walk", "daze"))
        assertTrue("没有 idle 就不能算可用形象", !map.containsKey("idle"))
        assertEquals("walk", map["move"])
    }
}
