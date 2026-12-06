package com.bigfish.dshpet.reset

import com.bigfish.dshpet.ui.Page
import com.bigfish.dshpet.ui.isWired
import com.bigfish.dshpet.ui.nav.Tab
import com.bigfish.dshpet.ui.nav.routeOf
import com.bigfish.dshpet.ui.nav.tab
import com.bigfish.dshpet.ui.nav.tabOfRoute
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C5 的**接线扫描**：二级页真的能到、旧的一键重置真的没了。
 *
 * 用"真函数 + 静态扫描"两路：路由用 `routeOf`/`tabOfRoute`（编译期就绑死），
 * 入口与执行点用源码扫描（"关于页是不是又偷偷直接删了"这种只能靠文本断言）。
 */
class AppResetWiringTest {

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
    fun theSecondLevelPageIsARealRouteInTheAdvancedTab() {
        assertEquals("tab/advanced/app_reset", routeOf(Page.APP_RESET))
        assertEquals(Tab.ADVANCED, tabOfRoute(routeOf(Page.APP_RESET)))
        assertEquals(Tab.ADVANCED, Page.APP_RESET.tab)
        assertTrue("APP_RESET 必须是真页面（不是空壳）", Page.APP_RESET.isWired)
    }

    @Test
    fun theEntryLivesInAboutAndThePageRendersItself() {
        val about = code(source("main/java/com/bigfish/dshpet/ui/page/AboutPage.kt"))
        assertTrue("关于页要有入口行", about.contains("EntryRow("))
        assertTrue("入口行指向重置页", about.contains("Page.APP_RESET.icon"))

        val advanced = code(source("main/java/com/bigfish/dshpet/ui/tab/AdvancedTab.kt"))
        assertTrue("关于页要能把人送到二级页", advanced.contains("open(Page.APP_RESET)"))
        assertTrue(
            "自画顶栏的页面必须**直接渲染**（套 SubScreen 会双层竖直滚动 ⇒ 真机必崩）",
            advanced.contains("Page.APP_RESET -> AppResetPage(onBack = back)"),
        )
        assertFalse("APP_RESET 分支不许出现 SubScreen(", advanced.contains("Page.APP_RESET -> SubScreen("))
    }

    /**
     * P0 守卫（2026-12-04 真机点进必崩）：本页**只能有一层竖直滚动**。
     *
     * 崩法：`SubScreen` 的内容区是 `verticalScroll`，页面自己再来一层 ⇒ 内层拿到无限高约束
     * ⇒ `IllegalStateException: Vertically scrollable component was measured with an infinity
     * maximum height constraints`。这条约束**JVM 单测测不到**（没有 Compose 运行时），
     * 只能把形状钉死 + 真机走一次。
     *
     * 形状照 `NavShellWiringTest.theGrantsRouteIsNotWrappedInSubScreen`：
     * 外壳（`SubScreenList`）拥有唯一滚动层，页面 body 只许放内容。
     */
    @Test
    fun theResetPageNeverBuildsASecondScrollContainer() {
        val page = code(source("main/java/com/bigfish/dshpet/ui/page/AppResetPage.kt"))
        assertTrue("必须走自画顶栏的外壳（← + 标题 + 唯一 LazyColumn）", page.contains("SubScreenList("))
        assertFalse("页面自己不许再建滚动容器：${"verticalScroll"} 出现即双层", page.contains("verticalScroll"))
        assertFalse("页面自己不许再建 LazyColumn（滚动归外壳）", page.contains("LazyColumn("))
        assertFalse("不许套 SubScreen（双层滚动 = 无限高约束 = 闪退）", page.contains("SubScreen("))

        // 外壳里也只能有一层：SubPages.kt 全文只允许一个 LazyColumn（SubScreenList 的那一个）。
        val subPages = code(source("main/java/com/bigfish/dshpet/ui/SubPages.kt"))
        assertEquals(
            "SubPages.kt 只许有一个 LazyColumn（SubScreenList 的滚动层）",
            1,
            Regex("LazyColumn\\(").findAll(subPages).count(),
        )
    }

    @Test
    fun theOldOneTapResetIsGoneEverywhere() {
        val main = code(source("main/java/com/bigfish/dshpet/MainActivity.kt"))
        assertFalse("MainActivity 里不许再直接清设置", main.contains("SettingsRepository.reset()"))
        assertFalse("旧的确认弹框必须删掉", main.contains("reset_message"))
        assertFalse("旧的确认状态必须删掉", main.contains("resetConfirmation"))

        val advanced = code(source("main/java/com/bigfish/dshpet/ui/tab/AdvancedTab.kt"))
        assertFalse("高级 Tab 不该再直连旧的 onReset", advanced.contains("deps.onReset"))

        val deps = code(source("main/java/com/bigfish/dshpet/ui/nav/AppDeps.kt"))
        assertFalse("AppDeps 里的旧回调要删掉", deps.contains("val onReset"))
    }

    @Test
    fun theServiceExposesTeardownButKeepsTheFeatureOutOfItsOtherPath() {
        val service = code(source("main/java/com/bigfish/dshpet/PetOverlayService.kt"))
        assertTrue("要有拆除段", service.contains("private fun teardownForReset()"))
        assertTrue("要有 RESET_BEGIN 动作", service.contains("const val RESET_BEGIN"))
        assertTrue("拆除段不许调用 stopSelf（会把旧位置写回去）", !service.substringAfter("private fun teardownForReset()").substringBefore("private fun").contains("stopSelf"))
        assertTrue("dump 要能看出正在重置", service.contains("resetting=\$resetting"))
        // 订阅挪到 onCreate：这是"原地重建不会再注册第二份"的唯一保证。
        val onCreate = service.substringAfter("override fun onCreate()").substringBefore("override fun onStartCommand")
        assertTrue("三条全局订阅必须在 onCreate", onCreate.contains("SettingsRepository.options.drop(1)"))
        assertTrue("互动池订阅必须在 onCreate", onCreate.contains("PoolRepository.pool.drop(1)"))
        assertTrue("形象订阅必须在 onCreate", onCreate.contains("SkinStore.state.drop(1)"))
        assertTrue("拆除态不许驱动换形象", service.contains("if (!started) return@collect"))
    }

    @Test
    fun bothLocalesDefineTheSameResetKeys() {
        fun keys(locale: String): Set<String> {
            val xml = source("main/res/values$locale/strings_reset.xml")
            return Regex("name=\"([a-z0-9_]+)\"").findAll(xml).map { it.groupValues[1] }.toSet()
        }

        val zh = keys("")
        val en = keys("-en")
        assertTrue("中文文案一条都没有，扫错文件了", zh.size >= 20)
        assertEquals("中英重置文案的键必须一一对应（缺一个就是运行时崩溃/英文界面露中文）", zh, en)
    }
}
