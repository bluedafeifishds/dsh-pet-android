package com.bigfish.dshpet.ui.actionpacks

import com.bigfish.dshpet.skin.PackVolume
import com.bigfish.dshpet.skin.RegistryParse
import com.bigfish.dshpet.skin.SkinPackRegistry
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「动作包补充」页（dsh246）的**逻辑契约 + 接线契约**。
 *
 * 用户 2026-11-22 的验收点落成断言：
 * 1. 资源根屏 5 行、第 5 行是「动作包补充」；
 * 2. 互动池动作 Tab 里搜不到任何动作包字样（本批把 dsh245 的错位搬回来了）；
 * 3. 「下载已完成」必须**重启后仍在** ⇒ 完成态从磁盘算（卷名标记在包目录内）；
 * 4. 卸载后回到未下载态 ⇒ 标记与包目录同生共死；
 * 5. 网址可复制（按钮存在 + 从 core 的 url 推导发布页）；
 * 6. 认不出 ⇒ 「文件格式不支持」，且**只认官方 id**（本批不支持任意动作包）。
 */
class ActionPackHubTest {

    // ---------------------------------------------------------------- 纯逻辑

    /**
     * 发布页推导：`.../releases/download/<tag>/<file>` → `.../releases/tag/<tag>`。
     *
     * 为什么测它：清单里**没有**发布页字段（只有每卷的直链），界面上那个"自己想办法下载"的
     * 地址是算出来的；算错就是把用户指到一个 404。
     */
    @Test
    fun theReleasePageIsDerivedFromTheVolumeUrl() {
        val core = "https://github.com/MerZlin/dsh-pet-indesktop/releases/download/assets-v1/shenshen-2.0.0-base-640x360.core.zip"
        assertEquals(
            "https://github.com/MerZlin/dsh-pet-indesktop/releases/tag/assets-v1",
            ActionPackStore.releasePageUrl(core),
        )
        // 没有 release 目录形状的地址：算不出就返回空串，界面上不显示这张卡（不显示半截 URL）。
        assertEquals("", ActionPackStore.releasePageUrl("not-a-url"))
    }

    /**
     * 完成态 = **7 卷都装过**，不是"目录在"。
     *
     * 这条直接对应用户判据 3/4：装到第 3 卷停了不能显示「下载已完成」；
     * 卸载（删目录）之后必须回到未下载态 ⇒ 标记文件必须**在包目录里面**。
     */
    @Test
    fun theDoneStateLivesInsideThePackDirectoryAndDiesWithIt() {
        val dir = createTempDir("actionpack")
        try {
            val expected = listOf("core", "extra1", "extra2")
            assertFalse("目录在但没有标记 ⇒ 不算完成", ActionPackStore.isComplete(dir, expected))

            ActionPackStore.recordVolume(dir, "core")
            ActionPackStore.recordVolume(dir, "extra1")
            assertFalse("少一卷就不算完成", ActionPackStore.isComplete(dir, expected))

            ActionPackStore.recordVolume(dir, "extra2")
            ActionPackStore.recordVolume(dir, "extra2") // 幂等
            assertTrue("7 卷齐 ⇒ 完成", ActionPackStore.isComplete(dir, expected))
            assertEquals(3, ActionPackStore.readVolumes(dir).size)

            // 标记必须**在包目录内**：`removeWithFiles` 删的是这个目录（deleteRecursively）。
            assertEquals(dir.canonicalFile, ActionPackStore.markerOf(dir).parentFile?.canonicalFile)

            // 模拟卸载：删目录 = 标记消失 = 回到未下载态。
            dir.deleteRecursively()
            assertFalse("卸载后不许再显示已完成", ActionPackStore.isComplete(dir, expected))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 包身份：`part.json`（官方分卷）优先，其次 `manifest.json`（整包）；读不出就是 null。 */
    @Test
    fun theDeclaredIdComesFromThePartOrTheManifest() {
        val dir = createTempDir("zipid")
        try {
            assertEquals(
                "shenshen",
                ActionPackStore.declaredId(zipOf(dir, "part.json", """{"id":"shenshen","parts":["core"],"clips":[]}""")),
            )
            assertEquals(
                "shenshen",
                ActionPackStore.declaredId(zipOf(dir, "manifest.json", """{"id":"shenshen","name":"s"}""")),
            )
            assertEquals(
                "other",
                ActionPackStore.declaredId(zipOf(dir, "pack/part.json", """{"id":"other"}""")),
            )
            assertNull("空 zip ⇒ 认不出", ActionPackStore.declaredId(zipOf(dir, null, null)))
            assertNull("坏 json ⇒ 认不出", ActionPackStore.declaredId(zipOf(dir, "manifest.json", "{not json")))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- 接线

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（工作目录=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    private fun res(relative: String): String {
        val file = File("src/main/res/$relative")
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    @Test
    fun theResourceRootHasFourRowsAndTheLastOneIsActionPacks() {
        val cards = code(source("ui/tab/ResourceCards.kt"))
        val order = listOf(
            "open(Page.BUILTIN_SKINS)",
            "open(Page.IMPORTED_SKINS)",
            "open(Page.SKIN_IMPORT)",
            "open(Page.ACTION_PACKS)",
        ).map { cards.indexOf(it) }
        assertTrue("4 行都得在：$order", order.all { it >= 0 })
        assertEquals("顺序必须 内置 → 第三方 → 导入 → 动作包补充", order.sorted(), order)
    }

    /** 判据 2：互动池动作 Tab 一行动作包都不许留（dsh245 挂错了地方，本批撤回）。 */
    @Test
    fun theActionTabNoLongerMentionsActionPacks() {
        val pool = code(source("ui/page/PoolPage.kt"))
        assertFalse("动作 Tab 不许有下载卡", pool.contains("SkinPackDownloadCard"))
        assertFalse("动作 Tab 不许有卸载卡", pool.contains("ActionPackUninstallCard"))
        assertFalse("动作 Tab 不许再碰动作包安装桥", pool.contains("installPackVolume"))
    }

    /** 判据 1：页面存在、归资源 Tab、图标来自 Page、且**自画顶栏**所以 Tab 层不套外壳。 */
    @Test
    fun thePageIsRoutedAndRendersItsOwnShell() {
        val page = code(source("ui/Page.kt"))
        assertTrue("必须启用", page.contains("Page.ACTION_PACKS -> true"))
        assertTrue("标题键", page.contains("ACTION_PACKS(R.string.action_packs_title"))

        val tabs = code(source("ui/nav/Tabs.kt"))
        assertTrue("必须归资源 Tab", tabs.contains("Page.ACTION_PACKS -> Tab.RESOURCE"))

        val tab = code(source("ui/tab/ResourceTab.kt"))
        assertTrue("必须分派到页面", tab.contains("Page.ACTION_PACKS -> ActionPacksScreen("))
        assertFalse("不许再套一层 SubScreen（双顶栏）", tab.contains("Page.ACTION_PACKS -> SubScreen("))
    }

    /** 三块内容与关键控件都在（缺一块就等于用户说的"找不到"）。 */
    @Test
    fun thePageCarriesTheThreeBlocksTheUserAskedFor() {
        val screen = code(source("ui/actionpacks/ActionPacksScreen.kt"))
        assertTrue("① 官方素材包：未装完用下载卡", screen.contains("SkinPackDownloadCard("))
        assertTrue("① 完成态", screen.contains("R.string.action_packs_done"))
        assertTrue("① 下载地址 + 复制", screen.contains("clipboard.setText(AnnotatedString(page))"))
        assertTrue("② 导入：多选文件", screen.contains("ActivityResultContracts.OpenMultipleDocuments()"))
        assertTrue("② 只认官方 id", screen.contains("declared != ActionPackStore.OFFICIAL_ID"))
        assertTrue("② 认不出说『文件格式不支持』", screen.contains("R.string.action_packs_bad_format"))
        assertTrue("③ 空态", screen.contains("R.string.action_packs_res_empty"))
        assertTrue("③ 查看", screen.contains("R.string.action_packs_view"))
        assertTrue("③ 卸载", screen.contains("SkinStore.removeWithFiles(ActionPackStore.OFFICIAL_ID)"))
        assertTrue("③ 卸载后要重扫动作表", screen.contains("PetOverlayService.RESCAN_ASSETS"))
        // 「在在用」会误导（动作是始终并入的，跟激活哪个形象无关）。
        assertTrue("③ 状态写『动作已并入』", screen.contains("R.string.action_packs_merged"))
        assertFalse("③ 不许标『在用』", screen.contains("avatar_in_use"))
    }

    /** 文案红线：不许承诺"任意动作包"（本批只认官方包），也不许出现做包人的词。 */
    @Test
    fun theCopyDoesNotPromiseUnsupportedPacks() {
        // 只看**值**：文件头的注释里本来就会写"不许出现 manifest / 支持任意动作包"这类管理说明。
        val zh = res("values/strings_actionpacks.xml")
            .replace(Regex("(?s)<!--.*?-->"), "")
        listOf("任意", "未来的动作包", "manifest", "校验").forEach {
            assertFalse("中文文案里不许出现「$it」", zh.contains(it))
        }
        assertTrue("认不出要说人话", zh.contains("文件格式不支持"))
        // dsh298（194）文案批：用户要求把「只认」这种黑话换成人话，值改为
        // 「只支持这套动作素材包：…」。判据的**意图**不变（限制必须写清楚），只是换了措辞。
        //
        // 2026-12-03（lead）：别再钉整句 —— 措辞是用户随时会再改的东西，钉整句会让每次文案变更红一次，
        // 红多了人就开始无脑改断言。保住"意图"即可：**限定词 + 宾语同时在**。
        // 「官方」这个词不许回来由下面 `noStringValueCallsThePacksOurs` 独立负责（两条互补，不合并）。
        assertTrue(
            "导入入口必须写清限制（只接受这一套）",
            Regex("只(认|支持|接受)").containsMatchIn(zh) && zh.contains("动作素材包"),
        )
    }

    /**
     * 用户 2026-12-02：「我们并不是动作素材的制造者，所以一切在官方的文本都要剔除掉。」
     *
     * 素材是 MerZlin 做的，界面文案不许自称「官方」。这条守的是**要求本身**，不是某一句的措辞 ——
     * 下一批谁在文案里加一句「官方动作素材包」，其余测试全绿、用户就再看见一次。
     *
     * 只看 `<string>` 的**值**，不碰注释：文件头注释里本来就会写「官方 4.4 分卷」这类格式事实。
     * `fficial` 一次覆盖 official / Official / OFFICIAL。
     *
     * **枚举目录，不写文件白名单**（2026-12-03，lead）：白名单的写法在下一批新增
     * `strings_weather.xml` 时又漏，而且漏的时候测试是绿的、没人会发现。第一版只扫了 4 个文件，
     * 实际 `values*` 目录下的 `strings{,_xxx}.xml` 有 **20 个**（values 10 + values-en 10；dsh299 新增 strings_plugin.xml）。
     *
     * **下界断言防空转**：目录改名/移走时枚举结果会变成 0 个文件，那不报错的话就成了
     * "看着有守卫、其实什么都没扫"，比不写还糟。
     */
    @Test
    fun noStringValueCallsThePacksOurs() {
        val valueOf = Regex("""<string[^>]*>([^<]*)</string>""")
        val root = File("src/main/res")
        val files = (root.listFiles() ?: emptyArray())
            .filter { it.isDirectory && it.name.startsWith("values") }
            .flatMap { d ->
                (d.listFiles() ?: emptyArray()).filter { it.isFile && it.name.startsWith("strings") }.toList()
            }
            .sortedBy { it.path }
        // 下界防空转：写这条时实测 18 个（values 9 + values-en 9）；dsh299 新增 strings_plugin.xml 后是 20 个。
        // 将来合并/删文件时同步改这个数，**不许为了让测试变绿把它改小**。
        assertTrue(
            "没枚举到 strings*.xml（工作目录=${File(".").absolutePath}，实际=${files.size}）",
            files.size >= 18,
        )
        files.forEach { file ->
            valueOf.findAll(file.readText(Charsets.UTF_8)).forEach { m ->
                val v = m.groupValues[1]
                assertFalse(
                    "界面文案不许自称「官方」（素材不是我们做的）：${file.path} → $v",
                    v.contains("官方") || v.contains("fficial"),
                )
            }
        }
    }

    @Test
    fun bothLocalesDefineTheSameKeys() {
        val keys = Regex("""name="([a-z0-9_]+)"""")
        val zh = keys.findAll(res("values/strings_actionpacks.xml")).map { it.groupValues[1] }.toSet()
        val en = keys.findAll(res("values-en/strings_actionpacks.xml")).map { it.groupValues[1] }.toSet()
        assertTrue("中文有、英文缺：${zh - en}", (zh - en).isEmpty())
        assertTrue("英文有、中文缺：${en - zh}", (en - zh).isEmpty())
        assertTrue("至少 20 条", zh.size >= 20)
    }

    /**
     * 用户批准的两条冻结文案改字（只改这四个字，别的一字不动）。
     *
     * 冻结文件只准动这两行：`resource_framepack_desc` 与 `tts_scope_hint`，
     * 都把「形象管理」换成「资源 → 第三方形象」。多改一处就该被这条拦住。
     */
    @Test
    fun theTwoFrozenLinesPointAtTheRealPageNow() {
        val frozen = res("values/strings.xml")
        assertTrue(
            "resource_framepack_desc 必须指向真实页面",
            frozen.contains("<string name=\"resource_framepack_desc\">这里是给做素材的人换帧用的。日常换形象请去「资源 → 第三方形象」。</string>"),
        )
        assertTrue(
            "tts_scope_hint 必须指向真实页面",
            frozen.contains("<string name=\"tts_scope_hint\">想让某个形象用自己的声音：资源 → 第三方形象 → 该形象 → 【音色绑定】。</string>"),
        )
        assertEquals(
            "冻结文件里只许这两行提到「资源 → 第三方形象」",
            2,
            Regex("资源 → 第三方形象").findAll(frozen).count(),
        )
    }

    // ---------------------------------------------------------------- 完成态按"目录里实际有什么"判（dsh247）

    private fun volume(name: String, vararg clips: String) = PackVolume(
        name = name,
        bytes = 10L,
        unpackedBytes = 10L,
        sha256 = "a".repeat(64),
        url = "https://example.invalid/$name.zip",
        clipDirs = clips.toList(),
    )

    private fun createClipDirs(root: File, dirs: List<String>) {
        dirs.forEach { dir ->
            File(root, dir).mkdirs()
            File(root, "$dir/frame_000.webp").writeText("x")
        }
    }

    /**
     * 判据①：七卷的动作目录都在 ⇒ 直接判完成，**不弹下载**（用户不该为已经存在的东西再付一次代价）。
     *
     * 这正是 GT2 的处境：包是 dsh246 之前装的、没有任何标记。
     */
    @Test
    fun theProbeSeesAFullyInstalledPackWithoutAnyMarker() {
        val dir = createTempDir("probe-full")
        try {
            val volumes = listOf(
                volume("core", "anim/idle/待机呼吸休闲"),
                volume("extra1", "anim/random/下五子棋"),
                volume("extra2", "anim/random/吃汤圆"),
            )
            // 只有文件、没有 `.dsh_volumes`（旧路径装的）。
            createClipDirs(dir, volumes.flatMap { it.clipDirs })

            val presence = ActionPackStore.probe(dir, volumes)
            assertTrue("三卷的目录都在就该是 Complete：$presence", presence is ActionPackStore.PackPresence.Complete)

            // 补标记之后就变成"标记也齐"（下次进页面不用再扫目录）。
            ActionPackStore.backfill(dir, volumes)
            assertTrue(ActionPackStore.isComplete(dir, volumes.map { it.name }))
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 判据②：缺卷要**说得出缺哪几卷**，且"继续下载"只补那几卷。 */
    @Test
    fun theProbeNamesExactlyTheMissingVolumes() {
        val dir = createTempDir("probe-partial")
        try {
            val core = volume("core", "anim/idle/待机呼吸休闲")
            val extra1 = volume("extra1", "anim/random/下五子棋")
            val extra6 = volume("extra6", "anim/random/骑木马")
            createClipDirs(dir, core.clipDirs + extra1.clipDirs)

            val presence = ActionPackStore.probe(dir, listOf(core, extra1, extra6))
            assertTrue("少一卷不能算完成", presence is ActionPackStore.PackPresence.Partial)
            val partial = presence as ActionPackStore.PackPresence.Partial
            assertEquals(listOf("core", "extra1"), partial.present)
            assertEquals("只报缺的那卷", listOf("extra6"), partial.missing)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 判据③：包目录不在 ⇒ 未下载态（照旧显示下载卡）。 */
    @Test
    fun theProbeSaysAbsentWhenNothingIsInstalled() {
        val dir = File(createTempDir("probe-absent"), "characters/shenshen")
        try {
            assertTrue(
                ActionPackStore.probe(dir, listOf(volume("core", "anim/idle/x"))).toString(),
                ActionPackStore.probe(dir, listOf(volume("core", "anim/idle/x")))
                    is ActionPackStore.PackPresence.Absent,
            )
        } finally {
            dir.parentFile?.deleteRecursively()
        }
    }

    /** 判据④：只装了主卷 ⇒ **不是**完成态（否则用户永远看不到补装入口）。 */
    @Test
    fun onlyTheCoreVolumeIsNotComplete() {
        val dir = createTempDir("probe-core-only")
        try {
            val volumes = listOf(
                volume("core", "anim/idle/待机呼吸休闲"),
                volume("extra1", "anim/random/下五子棋"),
            )
            createClipDirs(dir, volumes.first().clipDirs)
            val presence = ActionPackStore.probe(dir, volumes)
            assertFalse("只装 core 不许判完成", presence is ActionPackStore.PackPresence.Complete)
            assertEquals(listOf("extra1"), (presence as ActionPackStore.PackPresence.Partial).missing)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 空目录（半截目录）不算"这一卷在"：有目录但没素材。 */
    @Test
    fun anEmptyClipDirectoryDoesNotCount() {
        val dir = createTempDir("probe-empty-clip")
        try {
            File(dir, "anim/idle/待机呼吸休闲").mkdirs() // 目录在，文件一个没有
            val presence = ActionPackStore.probe(dir, listOf(volume("core", "anim/idle/待机呼吸休闲")))
            assertTrue(presence is ActionPackStore.PackPresence.Partial)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** 清单里的 `clips`（哪一卷带哪些动作目录）必须被解析出来 —— 没有它就只能退回"只认标记"。 */
    @Test
    fun theRegistryCarriesTheClipDirsOfEveryVolume() {
        val sha = "a".repeat(64)
        val json = """
            {"schema":1,"packs":[{"id":"shenshen","name":"s","variant":"base","version":"2.0.0",
            "canvas":[640,360],"parts":[
            {"name":"core","bytes":10,"unpacked_bytes":10,"sha256":"$sha","url":"https://x/c.zip",
             "clips":["anim/idle/a","anim/click/b"]}]}]}
        """.trimIndent()
        val parsed = SkinPackRegistry.parse(json)
        assertTrue("应当解析成功：$parsed", parsed is RegistryParse.Ok)
        val volume = (parsed as RegistryParse.Ok).plan.volumes.single()
        assertEquals(listOf("anim/idle/a", "anim/click/b"), volume.clipDirs)
    }

    // ---------------------------------------------------------------- ⑦ 分步提示（dsh247）

    /** 阶段顺序只有一处定义：检查空间 → 下载 → 核对 → 安装 → 完成。 */
    @Test
    fun theStagesAreDeclaredInTheOrderTheUserSeesThem() {
        val source = code(source("ui/actionpacks/PackStage.kt"))
        val expected = listOf(
            "CHECKING_SPACE", "CHECKING_FILES", "DOWNLOADING", "VERIFYING", "INSTALLING", "DONE",
        )
        val actual = Regex("""^\s{4}([A-Z_]+),\s*$""", RegexOption.MULTILINE)
            .findAll(source.substring(source.indexOf("internal enum class PackStage")))
            .map { it.groupValues[1] }
            .toList()
        assertEquals("阶段顺序（声明顺序即推进顺序）", expected, actual)
    }

    /** 每一步都有自己的一句话，且失败时给的是"断在哪 + 怎么办"。 */
    @Test
    fun everyStageHasItsOwnMessageAndAFailureHint() {
        val stage = code(source("ui/actionpacks/PackStage.kt"))
        listOf(
            "skin_pack_stage_checking_space",
            "skin_pack_stage_checking_files",
            "skin_pack_stage_downloading",
            "skin_pack_stage_verifying",
            "skin_pack_stage_installing",
            "skin_pack_stage_done",
        ).forEach { assertTrue("缺阶段文案：$it", stage.contains(it)) }
        listOf(
            "skin_pack_fail_space",
            "skin_pack_fail_files",
            "skin_pack_fail_download",
            "skin_pack_fail_verify",
            "skin_pack_fail_install",
        ).forEach { assertTrue("缺失败提示：$it", stage.contains(it)) }

        val zh = res("values/strings_actionpacks.xml")
        listOf(
            "正在检查已有文件",
            "正在下载（%1\$d/%2\$d）",
            "正在检查文件是否完整",
            "正在安装（%1\$d/%2\$d）",
        ).forEach { assertTrue("阶段文案要按用户口径：$it", zh.contains(it)) }
        listOf("继续下载", "重新下这一部分", "清出").forEach {
            assertTrue("失败提示要带做法：$it", zh.contains(it))
        }
        // dsh150：文案里不许出现这些词。
        listOf("zip", "sha256", "校验", "manifest", "解压").forEach {
            assertFalse("文案里不许出现「$it」", zh.replace(Regex("(?s)<!--.*?-->"), "").contains(it))
        }
    }

    /** 阶段文案只有一处定义：界面不许自己拼"正在下载"。 */
    @Test
    fun theStageCopyIsDefinedOnlyOnce() {
        val card = code(source("ui/SkinPackDownloadSection.kt"))
        assertTrue("阶段状态由枚举驱动", card.contains("PackStage.CHECKING_SPACE"))
        assertTrue("先检查已有文件", card.contains("PackStage.CHECKING_FILES"))
        assertTrue("下载中由进度回调推进", card.contains("stage = if (p.bytes >= volume.bytes) PackStage.VERIFYING"))
        assertTrue("装之前切到安装阶段", card.contains("stage = PackStage.INSTALLING"))
        assertTrue("收尾显示已完成", card.contains("stage = PackStage.DONE"))
        assertFalse("界面不许自己写阶段文案", card.contains("正在下载（"))
        assertFalse("界面不许自己写阶段文案", card.contains("正在核对"))
    }

    /** 与完成态共用同一份事实：① 用 probe 的结果决定显示什么，不再另算一套。 */
    @Test
    fun theDownloadCardOnlyHandlesTheMissingVolumes() {
        val card = code(source("ui/SkinPackDownloadSection.kt"))
        assertTrue("要能只处理部分卷", card.contains("only: Set<String>? = null"))
        assertTrue("卷列表按 only 过滤", card.contains("plan.volumes.filter { it.name in only }"))
        assertTrue("总进度按本次的卷算", card.contains("volumes.sumOf { it.bytes }"))

        val screen = code(source("ui/actionpacks/ActionPacksScreen.kt"))
        assertTrue("缺卷时只补缺的", screen.contains("only = known.missing.toSet()"))
        assertTrue("检查中要有话说", screen.contains("R.string.action_packs_checking"))
        assertTrue("完成态不留下载按钮", screen.contains("is ActionPackStore.PackPresence.Complete -> SettingsCard("))
    }

    // ---------------------------------------------------------------- 工具

    private fun createTempDir(prefix: String): File =
        File.createTempFile(prefix, "").let { file ->
            file.delete()
            file.mkdirs()
            file
        }

    /** 造一个只含一个条目（或空）的 zip；[entryName] 为 null 时是空 zip。 */
    private fun zipOf(dir: File, entryName: String?, content: String?): File {
        val name = "z" + System.nanoTime() + ".zip"
        val file = File(dir, name)
        ZipOutputStream(file.outputStream()).use { out ->
            if (entryName != null && content != null) {
                out.putNextEntry(ZipEntry(entryName))
                out.write(content.toByteArray(Charsets.UTF_8))
                out.closeEntry()
            }
        }
        return file
    }
}
