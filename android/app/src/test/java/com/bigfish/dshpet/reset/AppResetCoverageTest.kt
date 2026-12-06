package com.bigfish.dshpet.reset

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 白名单的**全覆盖守卫**：源码里出现的每一个落盘一级目录，都必须在 [ResetPlan.KNOWN_TOP_LEVEL] 里。
 *
 * 为什么值得写这个测试：重置最可怕的缺陷不是"删错"，而是"**漏删**"——用户点了重置，
 * 1.4 GB 形象包还在，或者插件 dex 还在。漏删不会闪退、不会报错，只会让"初始化"变成谎话。
 * 靠人每次新增存储时记得改清单，迟早会漏；这里把"记得"变成红绿。
 *
 * 扫描口径：只看**从 filesDir 出发的字面量**与 `DIR`/`ROOT`/`ROOT_NAME` 三个根目录常量
 * （`reset` 包自己不扫，否则白名单会自证）。新增一类存储如果写成
 * `File(filesDir, "newthing")` 或 `const val DIR = "newthing"`，就会在这里红。
 */
class AppResetCoverageTest {

    private val module = findModuleRoot()

    private fun findModuleRoot(): File {
        val candidates = listOf(File("src"), File("app/src"), File("android/app/src"))
        return candidates.map { it.absoluteFile }.firstOrNull { it.isDirectory }
            ?: error("找不到源码根目录，当前目录=${File(".").absolutePath}")
    }

    /** 已知的"不是 filesDir 一级"的目录常量：导入包缓存落在自己的子目录下。 */
    private val subDirConstants = setOf("packs")

    @Test
    fun everyStorageRootFoundInSourcesIsWhitelisted() {
        val main = File(module, "main/java/com/bigfish/dshpet")
        assertTrue("源码目录不存在：${main.path}", main.isDirectory)

        val found = sortedSetOf<String>()
        val filesDirLiteral = Regex("filesDir\\s*,\\s*\"([^\"]+)\"")
        val rootConstant = Regex("const val (?:DIR|ROOT|ROOT_NAME)\\s*(?:\\s*:\\s*String)?\\s*=\\s*\"([^\"]+)\"")

        main.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            // 白名单自己的字面量不算证据（否则"我把我写的名字抄一遍"永远对）。
            .filterNot { it.path.contains("/reset/") }
            .forEach { file ->
                val text = file.readText(Charsets.UTF_8)
                filesDirLiteral.findAll(text).forEach { match ->
                    val raw = match.groupValues[1]
                    // 带 `$` 的是字符串模板（`"$DIR/$FILE"`）——根目录由常量扫描负责，
                    // 这里跳过，否则会把变量名当成目录名。
                    if (!raw.contains('$')) found += topLevelOf(raw)
                }
                rootConstant.findAll(text).forEach { match ->
                    val name = topLevelOf(match.groupValues[1])
                    if (name !in subDirConstants) found += name
                }
            }

        assertTrue(
            "扫描一条都没抓到时这个守卫是假的（检查正则/路径）",
            found.size >= ResetPlan.KNOWN_TOP_LEVEL.size,
        )
        found.forEach { name ->
            assertTrue(
                "源码里出现了新的落盘项 `$name`，但 ResetPlan.KNOWN_TOP_LEVEL 没有它 —— " +
                    "重置会漏删它。请把它加进白名单（并同步 targets/rows/测试）。",
                name in ResetPlan.KNOWN_TOP_LEVEL,
            )
        }
        // 反向：白名单里每一项都要真的在源码里有一处落盘（防止清单里留着已经删掉的历史目录）。
        ResetPlan.KNOWN_TOP_LEVEL.forEach { name ->
            assertTrue("白名单里的 `$name` 在源码里找不到落盘点，可能是过时的条目", name in found)
        }
    }

    @Test
    fun whitelistHasNoDuplicates() {
        assertEquals(
            "重复项会让界面上出现两行同名、journal 出现两条同 key",
            ResetPlan.KNOWN_TOP_LEVEL.size,
            ResetPlan.KNOWN_TOP_LEVEL.toSet().size,
        )
    }

    private fun topLevelOf(path: String): String = path.substringBefore('/')
}
