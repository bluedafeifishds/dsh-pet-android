package com.bigfish.dshpet.actions

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 216 接线守卫：全局设置/服务/引擎/UI 四处都在，且不新增第二个随机池。 */
class ActionTempoWiringTest {

    private val module: File = listOf(File("src"), File("app/src"), File("android/app/src"))
        .map { it.absoluteFile }
        .firstOrNull { it.isDirectory }
        ?: error("找不到源码根目录")

    private fun source(relative: String): String {
        val f = File(module, relative)
        assertTrue("源文件不存在：${f.path}", f.isFile)
        return f.readText(Charsets.UTF_8)
    }

    @Test
    fun settingsAreGlobalAndWatched() {
        val prefs = source("main/java/com/bigfish/dshpet/PetPreferences.kt")
        listOf(
            "val actionWeights: ActionWeights",
            "val animationGapSeconds: Float",
            "KEY_ACTION_WEIGHT_IDLE",
            "KEY_ANIMATION_GAP",
        ).forEach { assertTrue("缺设置：$it", prefs.contains(it)) }
        assertTrue("必须进 WATCHED_KEYS", prefs.contains("KEY_ACTION_WEIGHT_ACTION, KEY_ANIMATION_GAP"))
    }

    @Test
    fun serviceOwnsTheSingleDecisionAndGap() {
        val service = source("main/java/com/bigfish/dshpet/PetOverlayService.kt")
        assertTrue(service.contains("ActionTempoPolicy.pick("))
        assertTrue(service.contains("engine.ambientScheduler = true"))
        assertTrue(service.contains("engine.consumeIdleCycleEnd()"))
        assertTrue(service.contains("tempoGapUntil"))
        assertTrue(service.contains("ActionCatalog.selectActs("))
        assertTrue(service.contains("pubActs="))
        assertTrue(service.contains("ActionPurpose.ACTION"))
        assertFalse("不许新建第二个随机池设置", service.contains("randomPool"))
    }

    @Test
    fun engineExposesTheThreeOutcomesWithoutNewTimer() {
        val engine = source("main/java/com/bigfish/dshpet/PetEngine.kt")
        assertTrue(engine.contains("var ambientScheduler"))
        assertTrue(engine.contains("fun consumeIdleCycleEnd()"))
        assertTrue(engine.contains("fun wanderStep()"))
        assertTrue(engine.contains("fun turnInPlace()"))
        assertTrue(engine.contains("idleCycleEnded = true"))
        assertFalse("引擎不读设置文件", engine.contains("ActionWeights"))
        assertFalse("引擎不依赖 ActionMenu", engine.contains("ActionMenu"))
    }

    @Test
    fun uiHasFourSlidersAndNoSecondPoolEntry() {
        val ui = source("main/java/com/bigfish/dshpet/ui/ActionTempoCard.kt")
        listOf(
            "action_weight_idle", "action_weight_move", "action_weight_turn", "action_weight_action",
            "action_gap_title",
        ).forEach { assertTrue("缺控件：$it", ui.contains(it)) }
        val page = source("main/java/com/bigfish/dshpet/ui/page/PoolPage.kt")
        assertTrue(page.contains("ActionTempoCard(options, onChanged)"))
        assertTrue("A 方案：只显示自己的数字", ui.contains("valueText = value.toString()"))
        assertFalse("B 的混音器入口已撤回", ui.contains("withShare"))
        assertTrue("动作行要有查看入口", ui.contains("action_weight_view"))
        assertTrue("动作频率卡要有共用恢复默认", ui.contains("RestoreDefaultsButton"))
        assertTrue("查看只读动作池", ui.contains("PetRuntime.actionActs"))
        val all = source("main/java/com/bigfish/dshpet/ui/page/PoolAllActions.kt")
        assertTrue("全部动作读服务侧已过滤池", all.contains("PetRuntime.actionPool"))
        // KDoc 里可以提旧实现；这里只要求代码里不再自己调 select。
    }

    @Test
    fun theServicePublishesTheFilteredPoolsAndCounts() {
        val service = source("main/java/com/bigfish/dshpet/PetOverlayService.kt")
        assertTrue(service.contains("PetRuntime.actionPool.value = actions"))
        assertTrue(service.contains("PetRuntime.actionFeeding.value = feeding"))
        assertTrue(service.contains("PetRuntime.actionActs.value = acts"))
        assertTrue(service.contains("pubAction="))
        assertTrue(service.contains("pubActs="))
        assertTrue(service.contains("pubSynthetic="))
    }
}
