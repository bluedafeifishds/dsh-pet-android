package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `dsh285` C3：动作 / 台词 / 菜单按**只**取（源码扫描）。
 *
 * 三条链各自唯一的真源：
 * 1. 长按菜单的动作清单 = 那一只自己的 `SkinRuntime.catalog.clips`（**不读** `PetRuntime.actionClips`）；
 * 2. 播动作/随机动作/立即说一句，目标都是**打开菜单的那一只**（`menuAnchor()`）；
 * 3. 动作配置（点击/闲置槽位）按形象读，每只宠物拿自己形象的槽位。
 */
class PerPetActionsWiringTest {

    private fun src(path: String): String = listOf(
        "src/main/java/com/bigfish/dshpet/$path",
        "app/src/main/java/com/bigfish/dshpet/$path",
    ).map { File(it) }.firstOrNull { it.isFile }!!.readText(Charsets.UTF_8)

    @Test
    fun menuActionsComeFromTheOpenPetNotTheSettingsAnchor() {
        val service = src("PetOverlayService.kt")
        val host = src("MenuHost.kt")
        // 菜单层只吃快照，不再自己读"当前编辑形象"的 StateFlow。
        assertTrue("菜单必须用快照里的 clips", host.contains(".select(snapshot.clips"))
        assertFalse("菜单不许再读 PetRuntime.actionClips（那是设置页的锚）",
            host.contains(".select(PetRuntime.actionClips"))
        val show = service.substringAfter("private fun showActions(")
            .substringBefore("private fun showSpawnPicker(")
        assertTrue("快照 clips 必须按这一只取", show.contains("clips = actionClipsFor(petId, surface.handle.skinId)"))
    }

    @Test
    fun everyMenuCommandTargetsTheAnchorPet() {
        val service = src("PetOverlayService.kt")
        assertTrue("动作菜单播放必须落在锚点宠物",
            service.contains("menuAnchor()?.engine?.playClip(clipId)"))
        assertTrue("随机动作候选必须来自锚点形象",
            service.contains("ActionCatalog.select(actionClipsFor(it.id, it.skinId), ActionPurpose.ACTION)"))
        assertTrue("立即说一句必须指定锚点宠物",
            service.contains("sayNow(menuAnchor()?.id ?: 0)"))
        assertTrue("进入会话要记锚点", service.contains("menuAnchorPetId = petId"))
        assertTrue("退出会话要清锚点", service.contains("menuAnchorPetId = -1"))
    }

    @Test
    fun bubblesSpeakForThatPet() {
        val speech = src("modules/SpeechModule.kt")
        assertTrue("sayNow 必须能指定宠物", speech.contains("fun sayNow(petId: Int = 0)"))
        assertTrue("按 id 找那只，找不到才退回母宠", speech.contains("host.pets.firstOrNull { it.id == petId }"))
    }

    @Test
    fun actionSettingsAreReadPerSkin() {
        val service = src("PetOverlayService.kt")
        assertTrue("闲置槽位按形象读配置", service.contains("val idleCfg = actionSettingsFor(handle.skinId)"))
        assertTrue("点击槽位按形象下发", service.contains("actionSettingsFor(handle.skinId).activeClips(ActionConfig.KIND_CLICK)"))
        assertTrue("每只宠物都要拿到自己的点击槽位", service.contains("for (handle in petMap.values) {"))
    }
}
