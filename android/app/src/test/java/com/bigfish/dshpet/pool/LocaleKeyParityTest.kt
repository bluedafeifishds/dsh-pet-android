package com.bigfish.dshpet.pool

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 拼音资源**按文件**的中英键集合一致性（156 起把原来的单文件检查扩成"全部拆分文件"）。
 *
 * 背景：155 新增 `pool_copy_*` 时只写了中文、忘了英文，
 * `HiddenBuiltinTest.bothLocalesCarryTheSamePoolKeys` 立刻把它抓住 —— 这是"判据做成机器能查"的价值。
 *
 * ## 为什么不是"整个 values 目录的并集"
 * 主文件 `values/strings.xml` 历史上是**部分翻译**（旧注释写的"中文 574 / 英文 153、其余 421 靠回退"
 * 是补齐前的状态，**已作废**）：B3 已把它翻完，现在两边一一对应。
 * 2026-12-05 实测：主文件 576/576，拆分文件合计 354/354（全库 930/930，零回退）。
 * 数字只是快照，判据以本测试为准 —— 别把上面的数字当契约。
 *
 * 主文件仍是**冻结期**：只保留既有历史键，新文案一律进拆分文件（`values/strings.xml` 冻结期规则）。
 * 所以判据只守拆分文件：主文件不再增加键，把它纳入也不会多抓一个漏翻，只会让"翻一条老键"也红。
 *
 * ⇒ 本测试覆盖的是**所有拆分文件**（`strings_*.xml`，例如 `strings_pool.xml`），它们目前逐文件完全对齐；
 * 新增键如果落在这些文件里，漏翻会立刻红。
 *
 * ## ⚠️ 判据的边界（必须点名，否则会有人从缝里钻过去）
 * **"往主文件 `values/strings.xml` 加新键"会直接逃出这条判据。**
 * 新键只许进拆分文件；往 `values/strings.xml` 加键 = 本判据看不见它 = 没人守
 * （配合 `strings.xml` 冻结期规则）。主文件只保留既有历史键，不承接新文案。
 *
 * ## ⚠️ 引用守卫型测试的覆盖范围前，先读它 `File(...)` 里枚举了哪些文件
 * 2026-11-28 的教训：lead 从"这族测试"这个措辞推断它覆盖全库，而 `HiddenBuiltinTest:142-143`
 * 实际只比对 `strings_pool.xml` 一对。**测试名里的 `bothLocales` / `allKeys` 不构成覆盖范围的证据。**
 */
class LocaleKeyParityTest {

    private fun resRoot(): File {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        return candidates.firstOrNull { it.isDirectory } ?: error("找不到 res 目录")
    }

    private fun keysOf(file: File): Set<String> =
        Regex("""name="([a-z0-9_]+)"""")
            .findAll(file.readText(Charsets.UTF_8))
            .map { it.groupValues[1] }
            .toSet()

    @Test
    fun everySplitStringsFileKeepsTheSameKeysInBothLocales() {
        val root = resRoot()
        val zhDir = File(root, "values")
        val enDir = File(root, "values-en")
        val zhFiles = zhDir.listFiles { f -> f.isFile && f.name.matches(Regex("strings_.+\\.xml")) }
            ?.sortedBy { it.name } ?: emptyList()
        assertTrue("一个拆分文件都没找到，路径判据失效了", zhFiles.isNotEmpty())

        for (zh in zhFiles) {
            val en = File(enDir, zh.name)
            assertTrue("缺英文同名文件：values-en/${zh.name}", en.isFile)
            val zhKeys = keysOf(zh)
            val enKeys = keysOf(en)
            assertTrue(
                "${zh.name}：中文有、英文缺：${zhKeys - enKeys}",
                (zhKeys - enKeys).isEmpty(),
            )
            assertTrue(
                "${zh.name}：英文有、中文缺：${enKeys - zhKeys}",
                (enKeys - zhKeys).isEmpty(),
            )
        }
    }
}
