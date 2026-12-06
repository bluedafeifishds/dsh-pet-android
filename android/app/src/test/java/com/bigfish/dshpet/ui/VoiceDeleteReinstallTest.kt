package com.bigfish.dshpet.ui

import com.bigfish.dshpet.tts.TtsModelStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 音色包页面两件事的契约（dsh248）：
 *
 * 1. **删用户的包必须先问一句**，而且要说清"删的是哪个、多大、删了会怎样"；
 *    删完列表要**在同一屏内**变（否则用户以为没删掉，会再点一次）。
 * 2. **「重新安装内置语音」不是下载** —— 它只把安装包里自带的那套语音重铺一遍；
 *    成功/失败都要有反馈，失败的话要能说人话（不出现内部术语）。
 *
 * 这几条都是用户直接看得见的东西，所以用源码断言钉住接线，用文案断言钉住措辞。
 */
class VoiceDeleteReinstallTest {

    private fun source(relative: String): String {
        val candidates = listOf(
            "src/main/java/com/bigfish/dshpet/$relative",
            "app/src/main/java/com/bigfish/dshpet/$relative",
        )
        val file = candidates.map { File(it) }.firstOrNull { it.isFile }
            ?: error("找不到 $relative（cwd=${File(".").absolutePath}）")
        return file.readText(Charsets.UTF_8)
    }

    private fun res(relative: String): String {
        val file = File("src/main/res/$relative")
        assertTrue("源文件不存在：${file.path}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    /** 去掉行注释与 KDoc，只看真正会跑的代码（注释里提到旧行为不算违规）。 */
    private fun code(text: String): String = text.lines()
        .map { it.substringBefore("//") }
        .filterNot { it.trimStart().startsWith("*") }
        .joinToString("\n")

    // ---------------------------------------------------------------- 删除二次确认

    @Test
    fun deletingASoundPackAsksFirst() {
        val ui = code(source("ui/TtsModelSection.kt"))
        assertTrue("删除按钮只能打开确认框", ui.contains("onClick = { pendingDelete = m }"))
        assertTrue("确认框要有个 pendingDelete 状态", ui.contains("var pendingDelete by remember"))
        val dialogAt = ui.indexOf("pendingDelete?.let")
        val removeAt = ui.indexOf("TtsModelStore.remove(")
        assertTrue("确认框必须存在", dialogAt >= 0)
        assertTrue("真正的删除必须在确认框里面", removeAt > dialogAt)
    }

    @Test
    fun theConfirmDialogNamesThePackAndSaysWhatIsLost() {
        val ui = code(source("ui/TtsModelSection.kt"))
        assertTrue("标题要点名包与体积", ui.contains("R.string.voice_delete_title"))
        assertTrue("体积走现成的人话换算", ui.contains("sizeLabel(target.bytes)"))
        assertTrue("要写清这是用户自己导入的", ui.contains("R.string.voice_delete_body_imported"))
        assertTrue("要写清内置语音不受影响", ui.contains("R.string.voice_delete_body_builtin_ok"))
        assertTrue("要有「取消」", ui.contains("R.string.action_cancel"))
        assertTrue("删除按钮用危险色令牌", ui.contains("contentColor = PetPalette.Danger"))
        assertTrue("不许硬写颜色", !ui.contains("Color(0xFF"))
    }

    @Test
    fun theListRefreshesWithoutLeavingTheScreen() {
        val ui = code(source("ui/TtsModelSection.kt"))
        val block = ui.substringAfter("TtsModelStore.remove(").take(260)
        val refreshAt = block.indexOf("refresh()")
        val closeAt = block.indexOf("pendingDelete = null")
        assertTrue("删完必须刷新列表", refreshAt >= 0)
        assertTrue("先刷新再关弹窗：同一屏内看到这一行消失", closeAt < 0 || refreshAt < closeAt)
    }

    // ---------------------------------------------------------------- 重新安装内置语音

    @Test
    fun reinstallUsesTheInstalledModelInsteadOfDownloading() {
        val ui = code(source("ui/TtsModelSection.kt"))
        assertTrue("走内置引擎的重放路径", ui.contains("VitsZhEngine.reinstallBundled(context)"))
        assertTrue("这个入口不许再下载任何东西", !ui.contains("VoicePackDownloader"))
        assertTrue("也不许走导入管道", !ui.contains("importZipFile"))
        assertTrue("不许把下载地址带进这一块", !ui.contains("HIGH_END_PACK_URL"))
    }

    @Test
    fun reinstallAlwaysReportsAResult() {
        val ui = code(source("ui/TtsModelSection.kt"))
        assertTrue("进行中要有话", ui.contains("R.string.voice_reinstall_running"))
        assertTrue("成功要有话", ui.contains("R.string.voice_reinstall_ok"))
        assertTrue("失败要分类", ui.contains("reinstallFailureHint(context)"))
        val helper = code(source("ui/TtsModelSection.kt"))
        assertTrue("包不完整一类", helper.contains("R.string.voice_reinstall_fail_broken"))
        assertTrue("空间不够一类", helper.contains("R.string.voice_reinstall_fail_space"))
        assertTrue("剩余一类", helper.contains("R.string.voice_reinstall_fail_retry"))
        assertTrue("空间判断用可用空间", helper.contains("usableSpace"))
    }

    @Test
    fun reinstallDeletesTheReleaseDirAndRebuildsFromTheApk() {
        val engine = code(source("tts/VitsZhEngine.kt"))
        assertTrue("要有公开入口", engine.contains("fun reinstallBundled(context: Context): Boolean"))
        assertTrue("要清掉释放目录", engine.contains("File(context.filesDir, DIR).deleteRecursively()"))
        assertTrue("要重新释放并建 session", engine.contains("tryInit(context, null)"))
        assertTrue(
            "安装包里没有模型时不许先删用户的目录",
            engine.indexOf("if (!hasAsset) return false") > 0,
        )
    }

    // ---------------------------------------------------------------- 页面只剩一个"装音色包"入口（A）

    @Test
    fun theVoicePageKeepsExactlyOneWayToInstallAPack() {
        val page = code(source("ui/page/VoicePage.kt"))
        assertTrue(
            "贴 URL 的下载卡不再渲染（用户拍板 A）",
            !page.contains("VoicePackDownloadSection("),
        )
        // 为什么 A 是对的：装包的正经入口在同一页的 TtsModelSection 里。
        val section = code(source("ui/TtsModelSection.kt"))
        assertTrue("必须还有「导入 zip」入口", section.contains("tts_model_import_zip"))
        assertTrue("必须还有「导入文件夹」入口", section.contains("tts_model_import_dir"))
        // 代码保留，但必须写明保留原因，否则下一任会当成死代码删掉。
        assertTrue(
            "要写明保留原因（debug 直通仍在用下载器）",
            File("src/main/java/com/bigfish/dshpet/ui/VoicePackDownloadSection.kt")
                .takeIf { it.isFile }
                ?.readText(Charsets.UTF_8)
                ?.contains("pet.TTS_DOWNLOAD") == true,
        )
    }

    // ---------------------------------------------------------------- 包名（dsh249）

    @Test
    fun theListShowsThePacksOwnNameInsteadOfAnAdjective() {
        val ui = code(source("ui/TtsModelSection.kt"))
        assertTrue("列表项显示 displayName", ui.contains("m.displayName"))
        assertTrue("名字为空才回落文案", ui.contains("R.string.tts_voice_pack_name"))
        assertTrue("同名包靠体积+导入时间区分", ui.contains("importedAt(m.dir)"))
        assertTrue(
            "不许用序号区分（会随排序变）",
            !ui.contains("第 %1\$d 个") && !ui.contains("index + 1"),
        )
    }

    @Test
    fun theDisplayNamePrefersTheManifestThenTheDirectory() {
        // manifest.name 优先；没有 manifest 就用目录名（VITS 包没有 manifest）。
        // 目录名要精确断言，所以自己建固定名字的子目录（createTempDirectory 会加随机后缀）。
        val root = java.nio.file.Files.createTempDirectory("packs").toFile()
        try {
            val named = java.io.File(root, "manifest-pack").apply { mkdirs() }
            java.io.File(named, "manifest.json").writeText("{\"type\":\"x\",\"name\":\"我的音色\"}")
            assertEquals("我的音色", TtsModelStore.check(named).displayName)

            val plain = java.io.File(root, "imported").apply { mkdirs() }
            java.io.File(plain, "manifest.json").writeText("{\"type\":\"x\"}")
            assertEquals("imported", TtsModelStore.check(plain).displayName)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun theSevenFrozenStringsNoLongerPromiseQuality() {
        val zh = res("values/strings.xml")
        listOf("高阶", "大肥鱼等", "更甜美").forEach {
            assertTrue("冻结文案里还留着品质承诺：$it", !zh.contains(it))
        }
        listOf(
            "<string name=\"tts_model_section_title\">导入音色包</string>",
            "<string name=\"tts_model_section_hint\">在这里导入音色包（支持 .zip 或文件夹），导入后在下面选用。</string>",
            "<string name=\"tts_voice_current_custom\">当前使用：已导入的音色包（%1\$s）</string>",
            "<string name=\"tts_voice_pack_name\">已导入的音色包</string>",
            "<string name=\"tts_model_go_download\">重新安装内置语音</string>",
            "<string name=\"tts_model_need_pack_hint\">还没导入音色包，现在用的是内置音色。</string>",
            "<string name=\"builtin_voice_lead\">当前为内置音色。想要别的声音，可以导入音色包或配置云端 API。</string>",
        ).forEach { expected -> assertTrue("定稿值未落盘：$expected", zh.contains(expected)) }
    }

    // ---------------------------------------------------------------- 文案

    @Test
    fun theSpaceHintDoesNotQuoteAnInventedNumber() {
        // 每个文件体积是能算出来的（≈41.9MB），但"要清多少空间"算不准；写错比不写更糟。
        val zh = res("values/strings_voice.xml")
        val en = res("values-en/strings_voice.xml")
        assertTrue("中文里不许出现空间数字", !Regex("""\d+\s*MB""").containsMatchIn(zh))
        assertTrue("英文里不许出现空间数字", !Regex("""\d+\s*MB""").containsMatchIn(en))
    }

    @Test
    fun theStringsSayNothingAboutInternals() {
        val zh = res("values/strings_voice.xml")
        val en = res("values-en/strings_voice.xml")
        // 只封"内部目录名/工程术语"；imported / downloaded 在英文里是普通词（"was imported by you"），
        // 封它会把正常文案也判死，真正要防的是目录名与文件名。
        val forbidden = listOf(
            "tts_models", "builtin_voice", "releaseAssets", "version.txt",
            "deleteRecursively", "modelId", ".onnx",
        )
        forbidden.forEach { word ->
            assertTrue("中文文案里出现了内部术语：$word", !zh.contains(word))
            assertTrue("英文文案里出现了内部术语：$word", !en.contains(word))
        }
        val keys = Regex("""name="([a-z0-9_]+)"""")
        val zhKeys = keys.findAll(zh).map { it.groupValues[1] }.toSet()
        val enKeys = keys.findAll(en).map { it.groupValues[1] }.toSet()
        assertEquals("中英键集合必须相同", zhKeys, enKeys)
        listOf(
            "voice_reinstall_builtin",
            "voice_reinstall_running",
            "voice_reinstall_ok",
            "voice_reinstall_fail_space",
            "voice_reinstall_fail_broken",
            "voice_reinstall_fail_retry",
            "voice_delete_title",
            "voice_delete_body_imported",
            "voice_delete_body_builtin_ok",
        ).forEach { assertTrue("缺键 $it", it in zhKeys) }
    }

    @Test
    fun theDeleteConfirmIsAskingNotTelling() {
        val zh = res("values/strings_voice.xml")
        assertTrue("标题必须是一个问句", zh.contains("删除「%1\$s」？"))
        assertTrue("正文要点明需要重新导入", zh.contains("重新导入"))
        assertTrue("正文要写内置不受影响", zh.contains("内置语音不受影响"))
    }

    @Test
    fun theDangerColourComesFromThePalette() {
        // 颜色单源：PetPalette 定义在 PetTheme.kt 里，删除按钮只许引用这个令牌。
        val palette = code(source("ui/PetTheme.kt"))
        assertTrue("危险色必须来自 PetPalette", palette.contains("val Danger"))
    }
}
