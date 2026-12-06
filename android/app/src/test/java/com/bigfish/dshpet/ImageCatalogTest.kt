package com.bigfish.dshpet

import com.bigfish.dshpet.pool.DocumentEntry
import com.bigfish.dshpet.pool.ImageCatalog
import com.bigfish.dshpet.pool.ImageConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P2.5 批 1 的契约测试：目录枚举的**纯逻辑**部分。
 *
 * 为什么这些值得测：「选完文件夹显示 0 张」是这个功能最容易出的 bug，而它的原因
 * 往往不是 SAF 坏了，是过滤规则把图片误判成非图片（很多 provider 返回
 * `application/octet-stream` 或干脆 null）。真机上这种目录不好造，只能靠单测钉住。
 */
class ImageCatalogTest {
    private fun entry(name: String, mime: String?, uri: String = "content://doc/$name") =
        DocumentEntry(uri = uri, name = name, mimeType = mime)

    @Test
    fun mimeImageIsRecognised() {
        assertTrue(ImageCatalog.isImage(entry("a.png", "image/png")))
        assertTrue(ImageCatalog.isImage(entry("b.webp", "image/webp")))
        assertTrue(ImageCatalog.isImage(entry("c.gif", "image/gif")))
    }

    @Test
    fun missingMimeFallsBackToTheExtension() {
        // 部分 provider 不给 MIME；只按 MIME 判会把整库图片判成非图片。
        assertTrue(ImageCatalog.isImage(entry("photo.jpg", null)))
        assertTrue(ImageCatalog.isImage(entry("PHOTO.JPEG", null)))
        assertTrue(ImageCatalog.isImage(entry("anim.webp", "")))
    }

    @Test
    fun octetStreamMimeStillFallsBackToTheExtension() {
        // 这是真机上最常见的一种：MIME 给了个没用的 application/octet-stream。
        assertTrue(ImageCatalog.isImage(entry("x.heic", "application/octet-stream")))
    }

    @Test
    fun nonImagesAreIgnoredNotCounted() {
        val scan = ImageCatalog.scan(
            listOf(
                entry("a.jpg", "image/jpeg"),
                entry("note.txt", "text/plain"),
                entry("doc.pdf", "application/pdf"),
                entry("thumb.dat", null),
            ),
        )
        assertEquals(1, scan.fileCount)
        assertEquals(listOf("doc.pdf", "note.txt", "thumb.dat"), scan.ignored)
    }

    @Test
    fun theCapTruncatesAndSaysSo() {
        val many = (1..ImageConfig.MAX_FILES + 40).map { entry("p$it.png", "image/png") }
        val scan = ImageCatalog.scan(many)
        assertEquals(ImageConfig.MAX_FILES, scan.fileCount)
        assertTrue("超过上限必须显式标记，UI 才能提示用户", scan.truncated)
    }

    @Test
    fun exactlyAtTheCapIsNotTruncated() {
        val exact = (1..ImageConfig.MAX_FILES).map { entry("p$it.png", "image/png") }
        val scan = ImageCatalog.scan(exact)
        assertEquals(ImageConfig.MAX_FILES, scan.fileCount)
        assertFalse("刚好等于上限时不该报截断", scan.truncated)
    }

    @Test
    fun duplicateUrisAppearOnce() {
        val scan = ImageCatalog.scan(
            listOf(
                entry("a.png", "image/png", "content://doc/same"),
                entry("a.png", "image/png", "content://doc/same"),
            ),
        )
        assertEquals(1, scan.fileCount)
    }

    @Test
    fun orderIsStableSoSequenceModeDoesNotJump() {
        val scan = ImageCatalog.scan(
            listOf(
                entry("zebra.png", "image/png"),
                entry("apple.png", "image/png"),
                entry("Mango.png", "image/png"),
            ),
        )
        // 大小写不敏感的名字序：SEQUENCE 模式每次重启看到的第一张必须一样。
        assertEquals(listOf("apple.png", "Mango.png", "zebra.png"), scan.images.map { it.name })
    }

    @Test
    fun applyingAScanResetsTheCursorAndWritesTheTruth() {
        val before = ImageConfig(
            folderUri = "content://tree/x",
            enabled = true,
            displayMs = 5000,
            index = 7,
            fileCount = 99,
        )
        val scan = ImageCatalog.scan(
            listOf(entry("a.png", "image/png"), entry("b.txt", "text/plain")),
        )
        val after = ImageCatalog.withScan(before, scan)
        assertEquals(1, after.fileCount)
        assertEquals(listOf("b.txt"), after.ignored)
        assertEquals("换目录/重扫后游标必须归零", 0, after.index)
        // 其余字段不许被顺手改掉。
        assertEquals("content://tree/x", after.folderUri)
        assertEquals(true, after.enabled)
        assertEquals(5000, after.displayMs)
    }

    @Test
    fun anEmptyFolderScansToZeroWithoutCrashing() {
        val scan = ImageCatalog.scan(emptyList())
        assertEquals(0, scan.fileCount)
        assertTrue(scan.ignored.isEmpty())
        assertFalse(scan.truncated)
    }
}