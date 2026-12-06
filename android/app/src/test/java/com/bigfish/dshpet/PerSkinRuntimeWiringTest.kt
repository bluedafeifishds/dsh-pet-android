package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `dsh284` C2：**每只宠物用自己的形象**的接线判据（源码扫描）。
 *
 * 三条红线（来自 177 的 ANR 教训与 lead 的验收要求）：
 * 1. `runtimeFor` 是渲染/挂窗热路径 —— **里面绝不许建 catalog**；
 * 2. 预建必须真落实：形象列表弹出的那一刻后台预热；
 * 3. 预建失败要有 `Log.w`（"变过身/没建成"必须有证据）。
 */
class PerSkinRuntimeWiringTest {

    private fun service(): String = listOf(
        "src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
        "app/src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
    ).map { File(it) }.firstOrNull { it.isFile }!!.readText(Charsets.UTF_8)

    @Test
    fun runtimeForNeverBuildsAnything() {
        val text = service()
        val body = text.substringAfter("private fun runtimeFor(")
            .substringBefore("/**")
        listOf("SkinCatalog.build", "loadRuntimeSource", "newLoader(", "getOrCreateCapped").forEach {
            assertFalse("runtimeFor 在热路径上，绝不许出现 $it（会 ANR）", body.contains(it))
        }
    }

    @Test
    fun theSpawnPickerPrewarmsTheWholeList() {
        val text = service()
        val picker = text.substringAfter("private fun showSpawnPicker()")
            .substringBefore("private fun enterMenuSession(")
        assertTrue("弹出列表那一刻必须后台预热", picker.contains("prewarmRuntimes("))
        assertTrue(
            "列表覆盖所有已装形象（含内置），但排除 shenshen 官方包（只在动作包页显示）",
            picker.contains("MergedBuiltinCatalog.OFFICIAL_PACK_ID") && picker.contains("+ null"),
        )
        val skins = text.substringAfter("private fun menuSkins()")
            .substringBefore("private fun openActivityForPage")
        assertTrue("分身形象列表同样排除 shenshen", skins.contains("OFFICIAL_PACK_ID"))
        assertFalse("预建绝不许阻塞列表（不能在这里同步 build）", picker.contains("SkinCatalog.build"))
    }

    @Test
    fun perPetGeometryAndCursorUseTheirOwnRuntime() {
        val text = service()
        val attach = text.substringAfter("private fun attach(handle: PetHandle): Boolean {")
            .substringBefore("private fun detachSurface(")
        assertTrue("挂窗必须取自己的包", attach.contains("runtimeFor(handle.id, handle.skinId)"))
        // `dsh297`（193）：游标必须来自**这只宠物自己形象**的 loader —— 旧写法
        // `rt.loader.cursor(handle.id)` 在 rt 是母宠回退包时，会把分身的 clip 打到母宠的源上
        // （open 永远 null ⇒ 成片 miss ⇒ 服务自杀）。现在统一走 cursorFor(handle)。
        assertTrue("游标必须来自自己的 loader", attach.contains("surface.cursor = cursorFor(handle)"))
        val cursorFor = text.substringAfter("private fun cursorFor(handle: PetHandle)")
            .substringBefore("private fun closeLoader(")
        assertTrue("cursorFor 只查自己的包，包不在就不给游标",
            cursorFor.contains("runtimes.peek(handle.skinId)") && cursorFor.contains("return null"))
        assertTrue("外壳/摆放必须用自己的包（dsh289 起物理占位框是 rt.catalog.anchor）",
            attach.contains("rt.catalog.anchor"))
        val render = text.substringAfter("private fun render(surface: Surface")
            .substringBefore("private fun clampToSafeBounds(")
        assertTrue("渲染必须取自己的包", render.contains("runtimeFor(surface.handle.id, surface.handle.skinId)"))
        assertFalse("渲染里不许再裸用全局 catalog.body", render.contains("            catalog.body,"))
    }

    @Test
    fun aLateRuntimeTransformsThePetWithEvidence() {
        val text = service()
        val spawn = text.substringAfter("override fun spawnCompanion(skinId: String?)")
            .substringBefore("override fun exitCompanion(")
        assertTrue("没预建好时先按母宠出生", spawn.contains("spawn with mother"))
        assertTrue("必须留下'变过身'的证据", spawn.contains("Log.w("))
        assertTrue("建好后要热应用", text.contains("private fun applyRuntimeToPets("))
        assertTrue("失败要有原因", text.contains("runtime prewarm failed"))
    }
}
