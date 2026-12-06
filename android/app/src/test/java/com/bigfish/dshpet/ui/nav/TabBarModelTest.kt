package com.bigfish.dshpet.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * “三档共用同一套 Tab 选中状态与切换逻辑”的**可检查形式**。
 *
 * 用户/lead 的硬约束（2026-11-21）：不许写成三套导航交互。这条约束光靠"约定"守不住——
 * 只要有人为了玻璃态另写一个 `GlassTabBar`，编译、真机都不会报错，只有肉眼看得出"两个态的
 * Tab 数不一样 / 点着点着不联动"。
 *
 * 所以把"项清单"抽成纯函数 [tabItems]，对三个材质各跑同一组断言：
 * 项数、顺序、选中下标、点击目标、选中项唯一性，**必须完全一致**。
 */
class TabBarModelTest {

    @Test
    fun everyMaterialRendersTheSameTabsInTheSameOrder() {
        val reference = tabItems(Tab.BASIC, TabMaterial.SOLID).map { it.tab }
        for (material in TabMaterial.entries) {
            assertEquals(
                "$material 的 Tab 列表与纯黑态不一致 —— 说明有人给某个材质另写了一份列表",
                reference,
                tabItems(Tab.BASIC, material).map { it.tab },
            )
        }
    }

    @Test
    fun itemCountIsFiveInEveryMaterial() {
        for (material in TabMaterial.entries) {
            assertEquals("$material 必须是 5 个 Tab", 5, tabItems(Tab.BASIC, material).size)
        }
    }

    @Test
    fun selectedIndexIsIdenticalAcrossMaterials() {
        for (current in Tab.entries) {
            val reference = tabItems(current, TabMaterial.SOLID).indexOfFirst { it.selected }
            for (material in TabMaterial.entries) {
                assertEquals(
                    "当前是 $current 时，$material 的选中下标与纯黑态不一致",
                    reference,
                    tabItems(current, material).indexOfFirst { it.selected },
                )
            }
        }
    }

    @Test
    fun clickingIndexPicksTheSameTabInEveryMaterial() {
        for (material in TabMaterial.entries) {
            val items = tabItems(Tab.BASIC, material)
            items.forEachIndexed { index, item ->
                assertEquals("$material 第 $index 项的下标字段必须就是它的位置", index, item.index)
                assertEquals("$material 第 $index 项点下去必须还是同一个 Tab", Tab.entries[index], item.tab)
            }
        }
    }

    @Test
    fun exactlyOneItemIsSelectedAndItIsTheCurrentTab() {
        for (current in Tab.entries) {
            for (material in TabMaterial.entries) {
                val items = tabItems(current, material)
                assertEquals("$material 下必须恰好一项选中", 1, items.count { it.selected })
                assertEquals(current, items.first { it.selected }.tab)
            }
        }
    }
}
