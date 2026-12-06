package com.bigfish.dshpet

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 232：无本地模型时，台词编辑的「批量赋予语音」必须和单条赋音一样走 ttsReady。 */
class PhraseEditorTtsGateTest {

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
    fun batchAssignRequiresTtsReady() {
        val page = source("main/java/com/bigfish/dshpet/ui/PhraseEditorPage.kt")
        assertTrue("批量赋音必须带 ttsReady 门禁",
            page.contains("enabled = ttsReady && queue != null"))
        assertTrue("单条赋音仍用同一判据",
            page.contains("if (ttsReady)"))
        assertTrue("批量卸载不依赖 TTS，必须在门禁外",
            page.contains("// 232：批量卸载不依赖 TTS，回到 if(ttsReady) 外面"))
    }
}
