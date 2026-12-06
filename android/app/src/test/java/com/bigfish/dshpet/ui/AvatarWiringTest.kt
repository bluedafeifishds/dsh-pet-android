package com.bigfish.dshpet.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 形象三页的**静态扫描**（原 dsh243 的 `AvatarWiringTest`，dsh245 拆页后重写）。
 *
 * 为什么用扫描而不是 UI 测试：交付点全是"哪个入口挂在哪个页面""哪一页有没有偷用别页的组件"，
 * 真机点一遍只能证明当下是对的；把"不许出现"写成断言才能防回归。
 */
class AvatarWiringTest {

    private val module = findModuleRoot()

    private fun findModuleRoot(): File {
        val candidates = listOf(File("src"), File("app/src"), File("android/app/src"))
        return candidates.map { it.absoluteFile }.firstOrNull { it.isDirectory }
            ?: error("找不到源码根目录，当前目录=${File(".").absolutePath}")
    }

    private fun source(relative: String): String {
        val file = File(module, relative)
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun aboutPageNoLongerHostsAnyImportEntry() {
        val about = source("main/java/com/bigfish/dshpet/ui/page/AboutPage.kt")
        val aboutBody = about.substringAfter("fun AboutPage(")
        assertFalse("关于页不许再挂素材包导入", aboutBody.contains("ImportDebugSection()"))
        assertFalse("关于页不许再挂形象包安装", aboutBody.contains("SkinDebugSection"))
        // C5：关于页只保留「跳到二级确认页」的入口；重置本身（删文件/清设置）不许在这里执行。
        assertTrue("关于页要有应用重置入口", aboutBody.contains("onOpenReset"))
        assertFalse("关于页不许直接执行重置", aboutBody.contains("SettingsRepository.reset()"))
    }

    @Test
    fun debugSkinSectionIsGone() {
        val legacy = File(module, "main/java/com/bigfish/dshpet/ui/SkinDebugSection.kt")
        assertFalse("两套安装 UI 会冲突，旧文件必须删除", legacy.exists())
    }

    /**
     * 三页都必须 `isWired = true`，且旧的 `Page.AVATAR` / `Page.THIRD_PARTY` 彻底消失。
     *
     * 只查"页面有枚举"不够 —— 用户抱怨的正是"有页面但全挤在一起"，
     * 所以下一批断言的是**每页有独立文件 + 路由分派到那个文件**。
     */
    @Test
    fun theThreeSkinPagesAreRealPagesNow() {
        // 注释里讲历史（"以前三件事挤在同一个形象管理页"）不算残留 ⇒ 只看活代码。
        val page = code(source("main/java/com/bigfish/dshpet/ui/Page.kt"))
        listOf("Page.BUILTIN_SKINS -> true", "Page.IMPORTED_SKINS -> true", "Page.SKIN_IMPORT -> true")
            .forEach { assertTrue("$it 必须存在", page.contains(it)) }
        assertFalse("旧的形象管理页必须删掉（用户抱怨的就是它把三件事混在一起）", page.contains("Page.AVATAR"))
        assertFalse("旧的第三方二级屏必须删掉", page.contains("Page.THIRD_PARTY"))

        val tab = code(source("main/java/com/bigfish/dshpet/ui/tab/ResourceTab.kt"))
        assertTrue("必须分派到内置页", tab.contains("Page.BUILTIN_SKINS -> BuiltinSkinsScreen("))
        assertTrue("必须分派到已导入页", tab.contains("Page.IMPORTED_SKINS -> ImportedSkinsScreen("))
        assertTrue("必须分派到导入页", tab.contains("Page.SKIN_IMPORT -> SkinImportScreen("))
    }

    /** 每页的写操作必须真的接上登记簿（否则页面画得再对也切不动形象）。 */
    @Test
    fun eachSkinPageWiresItsOwnOperations() {
        val builtin = source("main/java/com/bigfish/dshpet/ui/skins/BuiltinSkinsScreen.kt")
        assertTrue("内置页要能设为使用", builtin.contains("SkinStore.activate(null)"))

        val imported = source("main/java/com/bigfish/dshpet/ui/skins/ImportedSkinsScreen.kt")
        assertTrue("已导入页要能使用", imported.contains("SkinStore.activate(row.id)"))
        assertTrue("已导入页要能启用/停用", imported.contains("SkinStore.setEnabled"))
        assertTrue("已导入页要能删除（连目录）", imported.contains("SkinStore.removeWithFiles"))
        assertTrue("列表数据必须走纯逻辑层", imported.contains("SkinList.rows"))

        val importPage = source("main/java/com/bigfish/dshpet/ui/skins/SkinImportScreen.kt")
        assertTrue("导入页要能安装", importPage.contains("SkinInstaller("))
        assertTrue("导入页走共享的缓存搬运层", importPage.contains("copyToCache(context, uri)"))
        assertTrue("装完要通知服务重扫素材", importPage.contains("PetOverlayService.RESCAN_ASSETS"))
    }

    @Test
    fun bothLocalesDefineTheImportKeys() {
        val zh = source("main/res/values/strings.xml")
        val en = source("main/res/values-en/strings.xml")
        listOf("avatar_import", "avatar_use")
            .forEach { key ->
                assertTrue("中文缺 $key", zh.contains("name=\"$key\""))
                assertTrue("英文缺 $key", en.contains("name=\"$key\""))
            }
    }
}
