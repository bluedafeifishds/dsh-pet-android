package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `dsh282` C1：资源包登记表的**接线**（只读源码扫描），配合 `SkinRuntimeRegistryTest` 的纯逻辑用例。
 *
 * C1 的目标是"行为不变、只把 catalog/frameSource/loader 打包登记"：
 * 母宠路径与 178 完全一致，分身仍回退母宠包但要走新入口（`runtimeFor`）。
 */
class RuntimeBundleWiringTest {

    private fun service(): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
            "app/src/main/java/com/bigfish/dshpet/PetOverlayService.kt",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 PetOverlayService.kt（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun theServiceRegistersOneBundlePerSkin() {
        val text = service()
        assertTrue(
            "登记表必须是 SkinRuntime 包（catalog+source+loader 同生共死）",
            text.contains(
                "SkinRuntimeRegistry<SkinRuntime<AssetCatalog, FrameSource, FrameLoader>>(FRAME_BUDGET_BYTES)",
            ),
        )
        // 三个调用点：startPet 就位、applySkin 完成、runtimeFor 兜底自登记。
        assertTrue("startPet 必须登记", text.contains("registerActiveRuntime(\"startPet\")"))
        assertTrue("applySkin 必须登记", text.contains("registerActiveRuntime(\"applySkin\")"))
        assertTrue("取包入口必须存在", text.contains("private fun runtimeFor("))
        assertTrue("造引擎只许走 runtimeOf/catalogFor", text.contains("private fun runtimeOf("))
    }

    @Test
    fun capWarningNamesWhoIsInUse() {
        val text = service()
        assertTrue(
            "撞 5 形象上限的 Log.e 必须带 inUse（否则投诉时只能猜）",
            text.contains("inUse=") && text.contains("skin cap reached"),
        )
        assertTrue("登记表要提供 inUse()", File("src/main/java/com/bigfish/dshpet/SkinRuntime.kt").let {
            val f = if (it.isFile) it else File("app/src/main/java/com/bigfish/dshpet/SkinRuntime.kt")
            f.readText(Charsets.UTF_8).contains("fun inUse()")
        })
    }

    @Test
    fun theBundleIsSharedPerSkinAndRemovedWithItsLoader() {
        // 纯逻辑：同形象两只拿到同一个包（含 loader 字段），remove 时 loader 被关。
        val registry = SkinRuntimeRegistry<SkinRuntime<String, String, String>>(24L * 1024 * 1024)
        var created = 0
        val first = registry.getOrCreate("self.baie.q") {
            created++
            SkinRuntime("self.baie.q", "catalog", "source", "loader")
        }
        val second = registry.getOrCreate("self.baie.q") {
            created++
            SkinRuntime("self.baie.q", "catalog2", "source2", "loader2")
        }
        assertSame("同形象两只必须共用同一个包", first, second)
        assertEquals(1, created)
        var closed: String? = null
        registry.remove("self.baie.q") { closed = it.loader }
        assertEquals("loader", closed)
        assertEquals(0, registry.skinCount())
    }
}
