package com.bigfish.dshpet.plugin

import com.bigfish.dshpet.plugin.api.Permission
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 199 / 0.18.12：授权页文案、`Permission.label` 与中英两份资源之间的**一致性**。
 *
 * 为什么需要这一条：界面文案放在 `strings_plugin.xml`（要可翻译），而 `Permission.label`
 * 是纯 JVM 层的兜底文本。两处各写一份的中文**必然**会漂 —— 漂了用户会在授权页看到
 * 一个别的名字。这个测试把三方的对应关系钉死：中文资源 == label，中英键集合相同。
 */
class PluginPermissionCopyTest {

    /** Gradle 单测的工作目录是模块目录（`repo/android/app`），不是仓库根。 */
    private fun strings(locale: String): Map<String, String> {
        val file = File("src/main/res/$locale/strings_plugin.xml")
        assertTrue("找不到 ${file.absolutePath}", file.isFile)
        val text = file.readText(Charsets.UTF_8)
        return Regex("""<string name="(plugin_perm_[a-z]+)">(.*?)</string>""")
            .findAll(text)
            .associate { it.groupValues[1] to it.groupValues[2] }
    }

    @Test
    fun theChineseLabelOfEveryPermissionMatchesTheStringResource() {
        val zh = strings("values")
        assertEquals(
            "六项权限都必须有文案（`permissionLabelRes` 的 when 是穷尽的，漏了会编译不过）",
            Permission.entries.size,
            zh.size,
        )
        for (permission in Permission.entries) {
            val key = "plugin_perm_" + permission.id.lowercase()
            assertEquals(
                "$key 的中文文案必须与 Permission.${permission.name}.label 完全一致（两处各写一份，漂了用户就看到两种叫法）",
                permission.label,
                zh[key],
            )
        }
    }

    @Test
    fun bothLocalesCarryTheSamePermissionKeys() {
        val zh = strings("values").keys
        val en = strings("values-en").keys
        assertEquals("中英键集合必须相同（缺一条英文会静默回落中文）", zh, en)
        assertTrue("英文文案不能是空的", strings("values-en").values.none { it.isBlank() })
    }
}
