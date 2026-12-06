package com.bigfish.dshpet.pool

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 应用背景（dsh154）的纯逻辑部分：扩展名白名单 + 路径还原。
 *
 * 这两件事必须单测，因为它们是**安全边界**：设置是持久化数据，用户/其它进程可以手改，
 * 还原路径时一旦放过 `..` 就能读任意文件。真机导入走 SAF，覆盖不到这些分支。
 */
class BackgroundStoreTest {

    private lateinit var root: File

    @Before
    fun setUp() {
        root = Files.createTempDirectory("bg-test").toFile()
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    @Test
    fun extensionsAccepted() {
        assertEquals(".jpg", BackgroundStore.extensionOf("photo.JPG", null))
        assertEquals(".jpg", BackgroundStore.extensionOf("photo.jpeg", null))
        assertEquals(".png", BackgroundStore.extensionOf("a.png", "image/png"))
        assertEquals(".webp", BackgroundStore.extensionOf("a.webp", null))
        assertEquals(".gif", BackgroundStore.extensionOf("loop.gif", null))
    }

    @Test
    fun extensionFallsBackToMime() {
        assertEquals(".png", BackgroundStore.extensionOf(null, "image/png"))
        assertEquals(".gif", BackgroundStore.extensionOf("noext", "image/gif"))
        // 显示名优先：文件名说是 png 就按 png，不信 ROM 给的笼统 MIME。
        assertEquals(".png", BackgroundStore.extensionOf("x.png", "image/jpeg"))
    }

    @Test
    fun rejectsNonImage() {
        assertNull(BackgroundStore.extensionOf("notes.txt", "text/plain"))
        assertNull(BackgroundStore.extensionOf("a.zip", "application/zip"))
        assertNull(BackgroundStore.extensionOf(null, null))
    }

    @Test
    fun fileOfResolvesOwnFile() {
        val dir = BackgroundStore.rootOf(root).apply { mkdirs() }
        val file = File(dir, "bg-12345678.png")
        file.writeBytes(byteArrayOf(1, 2, 3))
        val resolved = BackgroundStore.fileOf(root, "background/bg-12345678.png")
        assertNotNull(resolved)
        assertEquals(file.absolutePath, resolved!!.absolutePath)
    }

    @Test
    fun fileOfRejectsEscapes() {
        BackgroundStore.rootOf(root).mkdirs()
        assertNull(BackgroundStore.fileOf(root, null))
        assertNull(BackgroundStore.fileOf(root, ""))
        assertNull(BackgroundStore.fileOf(root, "images/bg-1.png"))
        assertNull(BackgroundStore.fileOf(root, "background/../secret.png"))
        assertNull(BackgroundStore.fileOf(root, "background/"))
        assertNull(BackgroundStore.fileOf(root, "background/bg-1.png/../../x.png"))
    }

    @Test
    fun fileOfRequiresExistingFile() {
        BackgroundStore.rootOf(root).mkdirs()
        assertNull(BackgroundStore.fileOf(root, "background/bg-missing.png"))
    }

    @Test
    fun removeAndClear() {
        val dir = BackgroundStore.rootOf(root).apply { mkdirs() }
        val a = File(dir, "bg-aaaaaaaa.png").apply { writeBytes(byteArrayOf(9)) }
        val b = File(dir, "bg-bbbbbbbb.png").apply { writeBytes(byteArrayOf(9)) }
        BackgroundStore.remove(root, "background/${a.name}")
        assertTrue(!a.exists())
        assertTrue(b.exists())
        BackgroundStore.clear(root)
        assertTrue(!dir.exists())
    }
}
