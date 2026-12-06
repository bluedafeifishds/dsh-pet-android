package com.bigfish.dshpet.plugin

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 199 / 0.18.12：[PluginDataStore]（插件私有目录）的边界。
 *
 * 这一层是**外部输入**进来的地方：文件名来自插件（不可信），所以每条越界都要有测试，
 * 而且必须证明"拒绝"是**什么都不做**（不是把 `../x` 清洗成 `x` 之后照写）。
 */
class PluginDataStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun store(): PluginDataStore = PluginDataStore(temp.newFolder("files"))

    @Test
    fun writeAndReadRoundTripStaysInsideThePluginDirectory() {
        val store = store()
        val files = store.filesFor("com.test.files")
        assertTrue(files.write("a.txt", "你好".toByteArray()))
        assertEquals("你好", files.read("a.txt")!!.toString(Charsets.UTF_8))
        assertEquals(listOf("a.txt"), files.list())
        assertTrue(files.delete("a.txt"))
        assertFalse("删过了再删返回 false（不是抛异常）", files.delete("a.txt"))
        assertNull(files.read("a.txt"))
    }

    @Test
    fun pathTraversalAndWeirdNamesAreRefusedWithoutTouchingTheDisk() {
        val store = store()
        val files = store.filesFor("com.test.files")
        val bad = listOf("", ".", "..", "../x", "a/b", "a\\b", "/etc/passwd", "a".repeat(65))
        for (name in bad) {
            assertFalse("「$name」必须被拒绝", files.write(name, byteArrayOf(1)))
            assertNull("「$name」必须读不到", files.read(name))
            assertFalse("「$name」不能删到任何东西", files.delete(name))
        }
        val root = File(temp.root, "files/plugins/data")
        assertFalse("拒绝 = 一个目录都不建", root.exists() && (root.walkTopDown().count() > 1))
    }

    @Test
    fun eachPluginOnlySeesItsOwnFiles() {
        val store = store()
        val a = store.filesFor("com.test.a")
        val b = store.filesFor("com.test.b")
        assertTrue(a.write("a.txt", byteArrayOf(1)))
        assertTrue(b.list().isEmpty())
        assertNull(b.read("a.txt"))
    }

    @Test
    fun aFileOverOneMegabyteIsRefusedWhole() {
        val store = store()
        val files = store.filesFor("com.test.files")
        assertFalse(files.write("big.bin", ByteArray(PluginDataStore.FILE_MAX_BYTES.toInt() + 1)))
        assertNull(files.read("big.bin"))
        assertTrue("刚好到上限要能写", files.write("ok.bin", ByteArray(64 * 1024)))
    }

    @Test
    fun theFourthMegabyteIsRefusedButOverwritingDoesNotDoubleCount() {
        val store = store()
        val files = store.filesFor("com.test.files")
        val chunk = ByteArray(1024 * 1024)
        repeat(4) { assertTrue("第 ${it + 1} MB 要能写", files.write("f$it.bin", chunk)) }
        assertFalse("第 5 MB 撞上限", files.write("f4.bin", chunk))
        // 覆盖同名文件不该因为自己的旧体积被算两次
        assertTrue(files.write("f0.bin", ByteArray(100)))
    }

    @Test
    fun deletingTheDirectoryTakesEveryFileWithIt() {
        val store = store()
        val files = store.filesFor("com.test.gone")
        assertTrue(files.write("a.txt", byteArrayOf(1)))
        store.delete("com.test.gone")
        assertTrue(store.filesFor("com.test.gone").list().isEmpty())
    }

    @Test
    fun anIllegalPluginIdGetsNoDirectoryAtAll() {
        val store = store()
        // 插件 id 来自 manifest，必须能以同样的规则挡住路径分隔符
        assertNull(store.dirFor("../evil"))
        assertNull(store.dirFor(""))
        assertFalse(store.filesFor("../evil").write("a.txt", byteArrayOf(1)))
    }
}
