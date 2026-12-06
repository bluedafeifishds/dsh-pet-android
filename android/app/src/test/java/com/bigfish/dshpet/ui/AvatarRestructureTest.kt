package com.bigfish.dshpet.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh245（用户 2026-11-22）**形象管理彻底拆页**的接线契约。
 *
 * 用户逐字抱怨（这批的验收标准）：
 * 「形象管理根本没有分离出来，
 *  1，第三方资源导入，只是加个跳转开关，不管你导入成没成功都会进入形象管理页面。
 *  2，已导入的第三方形象中还含有"内置形象（深蓝大肥鱼）"，"第三方形象-导入形象包"。
 *  3，内置形象/内置皮肤点进去可以"看到第三方形象-导入形象包"和"已导入的第三方形象。"
 *  到底能不能做成独立的页面？」
 *
 * ⇒ 现在三页互不重叠；本用例钉住**这四件事**：入口落点、导入成功才跳、跳过去不留在栈里、
 * 每一页**不许出现**别页的东西。静态扫描的理由同 dsh243：真机点一遍只证明当下对，
 * 改天有人把三页又合并回去照样能跑。
 */
class AvatarRestructureTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    // ---------------------------------------------------------------- 入口：4 行各自落点

    /**
     * 根屏行**顺序与落点**：
     * 内置形象 → BUILTIN_SKINS / 第三方形象 → IMPORTED_SKINS / 导入形象包 → SKIN_IMPORT / 动作包补充 → ACTION_PACKS。
     *
     * 顺序也要钉：`EntryRow` 是按书写顺序渲染的，改顺序用户第一眼就看出来。
     */
    @Test
    fun theResourceRootHasFourRowsInTheUsersOrder() {
        val cards = code(source("ui/tab/ResourceCards.kt"))
        val builtin = cards.indexOf("open(Page.BUILTIN_SKINS)")
        val imported = cards.indexOf("open(Page.IMPORTED_SKINS)")
        val import = cards.indexOf("open(Page.SKIN_IMPORT)")
        val packs = cards.indexOf("open(Page.ACTION_PACKS)")
        assertTrue("四行都得在：$builtin/$imported/$import/$packs", listOf(builtin, imported, import, packs).all { it >= 0 })
        assertTrue("顺序必须是 内置 → 第三方 → 导入 → 动作包", builtin < imported && imported < import && import < packs)

        // 旧的两个中间层页面必须彻底消失（枚举、路由、入口都不许留）。
        assertFalse("根屏不许再指向 AVATAR", cards.contains("Page.AVATAR"))
        assertFalse("根屏不许再指向 THIRD_PARTY", cards.contains("Page.THIRD_PARTY"))
    }

    /** 用户 ②：「点『导入形象包』直接导入，不要再点一次导入按钮」⇒ 先 request() 再压栈。 */
    @Test
    fun theImportRowRequestsAPickBeforeNavigating() {
        val cards = code(source("ui/tab/ResourceCards.kt"))
        val request = cards.indexOf("SkinPickRequest.request()")
        val open = cards.indexOf("open(Page.SKIN_IMPORT)")
        assertTrue("导入行必须请求一次拉起选择器", request >= 0)
        assertTrue("必须先请求再压栈（顺序反了页面就收不到信号）", request < open)
    }

    // ---------------------------------------------------------------- ① 导入成功才跳

    @Test
    fun theImportScreenLeavesOnlyAfterASuccessfulInstall() {
        val text = code(source("ui/skins/SkinImportScreen.kt"))

        // 成功分支：Done ⇒ reload + 重扫 + onImported()。
        val done = text.indexOf("is SkinInstaller.Result.Done ->")
        assertTrue("必须有 Done 分支", done >= 0)
        val doneBlock = text.substring(done, text.indexOf("is SkinInstaller.Result.NeedConfirm"))
        assertTrue("只有 Done 才允许离开本页", doneBlock.contains("onImported()"))

        // 失败 / 要确认 / 取消选择器：都不许调 onImported。
        val rest = text.substring(text.indexOf("is SkinInstaller.Result.NeedConfirm"))
        assertFalse("失败与确认分支不许跳页", rest.contains("onImported()"))

        // 选了又没选就返回 ⇒ 什么都不发生（不跳页、不写状态）。
        assertTrue("uri == null 必须直接 return", text.contains("if (uri == null) return@rememberLauncherForActivityResult"))
    }

    /**
     * 用户 ①：「返回直接回第三方形象、不回导入页」⇒ 跳过去时把导入页从返回栈摘掉。
     *
     * 本层只有 `open` / `back` 两个导航能力，所以是 `back()`（弹掉导入页）再 `open(IMPORTED_SKINS)`。
     * **顺序不能反**：先 open 再 back 会把刚压上去的已导入页弹掉。
     */
    @Test
    fun leavingTheImportPageAlsoRemovesItFromTheBackStack() {
        val tab = code(source("ui/tab/ResourceTab.kt"))
        val handler = tab.indexOf("onImported = {")
        assertTrue("ResourceTab 必须接成功回调", handler >= 0)
        val body = tab.substring(handler, tab.indexOf("}", tab.indexOf("open(Page.IMPORTED_SKINS)", handler)))
        val back = body.indexOf("back()")
        val open = body.indexOf("open(Page.IMPORTED_SKINS)")
        assertTrue("必须先 back() 摘掉导入页", back >= 0)
        assertTrue("再压入已导入页", open >= 0)
        assertTrue("顺序不能反", back < open)
    }

    // ---------------------------------------------------------------- ②③ 三页互不越界

    /** ③ 内置形象页**只有内置形象**：不许有第三方列表、不许有删除、不许有导入。 */
    @Test
    fun theBuiltinPageShowsNothingThirdParty() {
        val text = code(source("ui/skins/BuiltinSkinsScreen.kt"))
        assertTrue("必须有内置形象卡", text.contains("BuiltinEntryCard("))
        assertTrue("必须能设为使用", text.contains("SkinStore.activate(null)"))
        assertTrue("外壳用 SubScreen（只有一张卡）", text.contains("SubScreen("))
        assertFalse("内置页不许有第三方列表", text.contains("rows.drop("))
        assertFalse("内置页不许删除形象", text.contains("SkinStore.remove"))
        assertFalse("内置页不许有导入卡", text.contains("SkinInstaller"))
        assertFalse("内置页不许出现导入页的标题键", text.contains("resource_import_row_title"))
    }

    /** ② 已导入页**只有第三方卡片**：不许内置卡、不许导入卡。 */
    @Test
    fun theImportedPageShowsOnlyThirdPartyCards() {
        val text = code(source("ui/skins/ImportedSkinsScreen.kt"))
        assertTrue("列表必须是 rows.drop(1)", text.contains("items(rows.drop(1)"))
        assertTrue("外壳必须是 SubScreenList（自带 LazyColumn）", text.contains("SubScreenList("))
        assertFalse("已导入页不许出现内置卡", text.contains("BuiltinEntryCard("))
        assertFalse("已导入页不许出现导入卡", text.contains("SkinInstaller("))
        assertFalse("已导入页不许再兼职导入（只指路）", text.contains("rememberLauncherForActivityResult"))
        // 空态：只有第三方为空时给一张卡 + 「去导入」。
        assertTrue("空态必须有去导入按钮", text.contains("EmptyCard(onInstall = onImport)"))
        assertTrue("空态只在第三方为 0 时出现", text.contains("if (rows.size <= 1)"))
    }

    /** 已导入页是**自画顶栏**的：ResourceTab 里直接渲染，不许再套 SubScreen（双顶栏）。 */
    @Test
    fun theImportedPageIsNotWrappedInASecondShell() {
        val tab = code(source("ui/tab/ResourceTab.kt"))
        assertTrue("必须直接渲染", tab.contains("Page.IMPORTED_SKINS -> ImportedSkinsScreen("))
        assertFalse("不许套 SubScreen", tab.contains("Page.IMPORTED_SKINS -> SubScreen("))
    }

    // ---------------------------------------------------------------- 动作包搬走

    /**
     * dsh246 修正：动作包**不再挂在互动池**。
     *
     * dsh245 曾把两张卡挂到「互动池 → 动作」，那是搬错地方（用户 11-20 说的是"别占第三方形象
     * 导入的位置"，不是"搬去动作 Tab"）。现在动作包全部归「资源 → 动作包补充」，
     * 互动池动作 Tab 一行动作包相关的东西都不留。
     */
    @Test
    fun theActionPackUILeftTheActionTab() {
        val resource = code(source("ui/tab/ResourceCards.kt"))
        assertFalse("资源根屏只留入口行，不许再挂下载卡", resource.contains("SkinPackDownloadCard"))
        assertFalse("资源根屏只留入口行，不许再挂卸载卡", resource.contains("ActionPackUninstallCard"))

        val pool = code(source("ui/page/PoolPage.kt"))
        assertFalse("互动池不许再有下载卡", pool.contains("SkinPackDownloadCard"))
        assertFalse("互动池不许再有卸载卡", pool.contains("ActionPackUninstallCard"))

        val hub = code(source("ui/actionpacks/ActionPacksScreen.kt"))
        assertTrue("下载卡必须在新页面里", hub.contains("SkinPackDownloadCard("))
        assertTrue("卸载必须在动作包资源那一块", hub.contains("removeWithFiles(ActionPackStore.OFFICIAL_ID)"))
    }

    // ---------------------------------------------------------------- 文案

    @Test
    fun bothLocalesDefineTheNewKeys() {
        // 基准目录是 `src/main/java/com/bigfish/dshpet/`（`main` 下共 4 级）⇒ 资源在 `src/main/res`，要上四级。
        val zh = source("../../../../res/values/strings_resource.xml")
        val en = source("../../../../res/values-en/strings_resource.xml")
        listOf(
            "resource_builtin_page_title",
            "resource_avatar_imported_section",
            "resource_import_row_title",
            "resource_import_row_hint",
            "resource_import_page_hint",
            "resource_import_pick",
            "resource_import_after_hint",
            "resource_imported_empty_hint",
            "resource_imported_more_hint",
            "resource_avatar_empty_install",
        ).forEach { key ->
            assertTrue("中文缺 $key", zh.contains("name=\"$key\""))
            assertTrue("英文缺 $key", en.contains("name=\"$key\""))
        }
    }

    /** 中英键集合必须**双向**相等（漏一个英文设备就回落中文）。 */
    @Test
    fun theResourceStringKeySetsMatch() {
        val keys = Regex("""name="([a-z0-9_]+)"""")
        val zh = keys.findAll(source("../../../../res/values/strings_resource.xml")).map { it.groupValues[1] }.toSet()
        val en = keys.findAll(source("../../../../res/values-en/strings_resource.xml")).map { it.groupValues[1] }.toSet()
        assertTrue("中文有、英文缺：${zh - en}", (zh - en).isEmpty())
        assertTrue("英文有、中文缺：${en - zh}", (en - zh).isEmpty())
    }

    /** 英文仍然说 avatar（项目里"形象"统一这个说法），且导入页的按钮要说人话。 */
    @Test
    fun theEnglishStillSaysAvatarNotLooks() {
        val en = source("../../../../res/values-en/strings_resource.xml")
        assertTrue("已导入页标题用 avatars", en.contains("name=\"resource_avatar_imported_section\">Imported third-party avatars<"))
        assertTrue("空态按钮用 Import", en.contains("name=\"resource_avatar_empty_install\">Import<"))
        assertTrue("导入行用包（package）", en.contains("name=\"resource_import_row_title\">Import an avatar package<"))
    }
}
