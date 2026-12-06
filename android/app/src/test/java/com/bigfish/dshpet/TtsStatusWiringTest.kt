package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 232：无内置模型时 status/内置调节/云端卡的一致性。 */
class TtsStatusWiringTest {

    private val root: File = listOf(File("src"), File("app/src"), File("android/app/src"))
        .map { it.absoluteFile }
        .firstOrNull { it.isDirectory }
        ?: error("找不到源码根目录")

    private fun source(path: String): String {
        val f = File(root, path)
        assertTrue("源文件不存在：${f.path}", f.isFile)
        return f.readText(Charsets.UTF_8)
    }

    @Test
    fun builtinStatusRequiresTheActualModel() {
        val service = source("main/java/com/bigfish/dshpet/tts/TtsService.kt")
        assertTrue("BUILTIN 分支必须检查 isBundled",
            service.contains("wantedVoice() == VoiceBindingStore.BUILTIN &&"))
        assertTrue("不能无条件返回 builtin", !service.contains(
            "if (wantedVoice() == VoiceBindingStore.BUILTIN) {\n                return \"builtin-zh-vits-8k",
        ))
        assertTrue("无模型最终归类为 none", service.contains("return \"none\""))
    }

    @Test
    fun builtinToneControlsHideWhenNoModel() {
        val page = source("main/java/com/bigfish/dshpet/ui/page/VoicePage.kt")
        assertTrue(page.contains("hasLocalModel"))
        assertTrue(page.contains("if (hasLocalModel) BuiltinVoiceSection()"))
    }

    @Test
    fun cloudApiUsesTwoSettingsCards() {
        val ui = source("main/java/com/bigfish/dshpet/ui/TtsApiSection.kt")
        assertTrue("配置和启用开关必须各一张 SettingsCard",
            ui.split("SettingsCard").size - 1 >= 2)
        assertTrue(ui.contains("R.string.tts_api_title"))
        assertTrue(ui.contains("R.string.tts_api_enabled"))
    }
}
