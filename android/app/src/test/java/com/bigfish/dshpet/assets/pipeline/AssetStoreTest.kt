package com.bigfish.dshpet.assets.pipeline

import java.io.File
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 内容寻址图层库。
 *
 * 关键不是"能存能取"，而是三条纪律：
 * 1. 同内容只存一份（去重）；
 * 2. 写入中断不留半成品（`.part` 不残留、`resolve` 不会把半截文件当合法）；
 * 3. 长度不符必须判为不可用（sha 相同而长度不同 = 被截断或替换）。
 */
class AssetStoreTest {

    private lateinit var tmp: File
    private lateinit var store: AssetStore

    @Before
    fun setUp() {
        tmp = File(System.getProperty("java.io.tmpdir"), "assetstore-${UUID.randomUUID()}").also { it.mkdirs() }
        store = AssetStore(File(tmp, "assets"))
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    private fun fileOf(name: String, content: String): File =
        File(tmp, name).apply { writeText(content) }

    @Test
    fun `sha256 matches known vector`() {
        assertEquals(
            "abc 的 sha256 是固定向量，用来证明不是随便算的",
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AssetStore.sha256Of("abc".toByteArray()),
        )
    }

    @Test
    fun `put is idempotent and deduplicates`() {
        val src = fileOf("a.bin", "same-content")
        val first = store.put(src, "webp")
        val second = store.put(src, "webp")

        assertEquals("同内容必须得到同一个 sha", first.sha256, second.sha256)
        val stored = store.pathOf(first)
        assertTrue("文件必须存在", stored.isFile)

        val count = store.assetsRootCount()
        assertEquals("重复 put 只允许产生一个物理文件", 1, count)
    }

    @Test
    fun `different content goes to different files`() {
        val a = store.put(fileOf("a.bin", "aaa"), "webp")
        val b = store.put(fileOf("b.bin", "bbb"), "webp")
        assertTrue("不同内容 sha 必须不同", a.sha256 != b.sha256)
        assertEquals(2, store.assetsRootCount())
    }

    @Test
    fun `resolve rejects truncated files`() {
        val ref = store.put(fileOf("a.bin", "0123456789"), "webp")
        assertTrue("正常文件必须能解析", store.resolve(ref) != null)

        // 模拟写入被中断：文件在，但长度不对
        val stored = store.pathOf(ref)!!
        stored.writeText("012")
        assertNull("长度不符必须判为不可用", store.resolve(ref))

        stored.delete()
        assertNull("文件缺失必须判为不可用", store.resolve(ref))
    }

    @Test
    fun `path is sharded by sha prefix`() {
        val ref = store.put(fileOf("a.bin", "content"), "webp")
        val path = store.pathOf(ref)
        assertEquals("必须落在前两位子目录里", ref.sha256.take(2), path.parentFile?.name)
        assertEquals("${ref.sha256}.webp", path.name)
    }

    @Test
    fun `usedBytes counts stored files`() {
        store.put(fileOf("a.bin", "12345"), "webp")
        store.put(fileOf("b.bin", "1234567890"), "webp")
        assertEquals(15L, store.usedBytes())
    }

    @Test
    fun `no part files are left behind`() {
        store.put(fileOf("a.bin", "content"), "webp")
        val leftovers = File(tmp, "assets").walkTopDown().filter { it.name.endsWith(".part") }.toList()
        assertTrue("失败或成功都不许留下 .part：$leftovers", leftovers.isEmpty())
    }

    private fun AssetStore.assetsRootCount(): Int =
        File(tmp, "assets").walkTopDown().count { it.isFile && !it.name.endsWith(".part") }
}