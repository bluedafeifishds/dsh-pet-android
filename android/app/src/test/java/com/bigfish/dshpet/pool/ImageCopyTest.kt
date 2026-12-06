package com.bigfish.dshpet.pool

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图片一键沿用（dsh259 / 157；161 加 OVERWRITE / MERGE 两种模式）。
 * 用户原话：「覆盖的话直接把原来的删了」「不覆盖（新增）…整合在一起」。
 */
class ImageCopyTest {

    private fun tempRoot(): File =
        File(System.getProperty("java.io.tmpdir"), "image-copy-${System.nanoTime()}")

    private fun seed(root: File, rel: String, bytes: ByteArray): LocalImage {
        val file = File(root, rel)
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return LocalImage(rel = rel, name = file.name, bytes = file.length())
    }

    private fun poolOf(
        event: ImageEvent,
        local: List<LocalImage>,
        files: List<String> = emptyList(),
        fileCount: Int = 0,
        index: Int = 0,
    ): InteractionPool = InteractionPool(
        images = mapOf(
            event to ImageConfig(
                enabled = true,
                fileCount = fileCount,
                files = files,
                local = local,
                index = index,
            ),
        ),
    )

    /** ① 覆盖：拷新文件、精确删旧文件（逐个 delete，不是删目录）。 */
    @Test
    fun overwriteReplacesLocalAndDeletesOldFiles() {
        val root = tempRoot()
        try {
            val src1 = seed(root, "images/click/a.jpg", byteArrayOf(1, 2, 3))
            val src2 = seed(root, "images/click/b.jpg", byteArrayOf(4, 5))
            val from = poolOf(ImageEvent.CLICK, listOf(src1, src2))

            val old1 = seed(root, "images/click/old1.jpg", byteArrayOf(9))
            val old2 = seed(root, "images/click/old2.jpg", byteArrayOf(8))
            val to = poolOf(ImageEvent.CLICK, listOf(old1, old2))

            val out = ImageCopy.applyForEvent(
                from, ImageEvent.CLICK, to, root, ImageCopy.Mode.OVERWRITE, confirmed = true,
            )!!
            assertEquals(2, out.copied)
            assertEquals(2, out.deletedOld)
            assertEquals(2, out.pool.imagesOf(ImageEvent.CLICK).local.size)
            assertFalse("旧文件必须被删", File(root, old1.rel).exists())
            assertFalse("旧文件必须被删", File(root, old2.rel).exists())
            // 新文件内容与新 rel
            val rels = out.pool.imagesOf(ImageEvent.CLICK).local.map { it.rel }
            assertTrue(rels.none { it == old1.rel || it == old2.rel })
            assertArrayEquals(byteArrayOf(1, 2, 3), File(root, out.pool.imagesOf(ImageEvent.CLICK).local[0].rel).readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    /** ② 覆盖只删"这一栏旧 local、且不在新列表里"的文件：globalLocal 与别的事件不碰。 */
    @Test
    fun overwriteLeavesGlobalAndOtherEventsAlone() {
        val root = tempRoot()
        try {
            val src = seed(root, "images/click/a.jpg", byteArrayOf(1))
            val from = poolOf(ImageEvent.CLICK, listOf(src))
            val oldClick = seed(root, "images/click/old.jpg", byteArrayOf(2))
            val dragLocal = seed(root, "images/drag/drag.jpg", byteArrayOf(3))
            val globalLocal = seed(root, "images/global/g.jpg", byteArrayOf(4))
            val to = InteractionPool(
                images = mapOf(
                    ImageEvent.CLICK to ImageConfig(enabled = true, local = listOf(oldClick)),
                    ImageEvent.DRAG to ImageConfig(enabled = true, local = listOf(dragLocal)),
                ),
                globalLocal = listOf(globalLocal),
                globalIndex = 1,
            )
            val out = ImageCopy.applyForEvent(
                from, ImageEvent.CLICK, to, root, ImageCopy.Mode.OVERWRITE, confirmed = true,
            )!!
            assertFalse(File(root, oldClick.rel).exists())
            assertTrue("别的栏的图不许删", File(root, dragLocal.rel).isFile)
            assertTrue("全局库的图不许删", File(root, globalLocal.rel).isFile)
            assertEquals(listOf(globalLocal), out.pool.globalLocal)
            assertEquals(1, out.pool.globalIndex)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ③ 新增（MERGE）：按内容去重，只追加不重复的；原文件与 index 不动。 */
    @Test
    fun mergeAppendsOnlyNewContentAndKeepsIndex() {
        val root = tempRoot()
        try {
            val sameContent = byteArrayOf(7, 7, 7)
            val existing = seed(root, "images/click/existing.jpg", sameContent)
            val sameAgain = seed(root, "images/click/same_again.jpg", sameContent) // 不同文件名、同内容
            val brandNew = seed(root, "images/click/new.jpg", byteArrayOf(1, 1))
            val from = poolOf(ImageEvent.CLICK, listOf(sameAgain, brandNew))
            val to = poolOf(ImageEvent.CLICK, listOf(existing), index = 3)

            val out = ImageCopy.applyForEvent(
                from, ImageEvent.CLICK, to, root, ImageCopy.Mode.MERGE, confirmed = true,
            )!!
            assertEquals("内容相同的跳过", 1, out.duplicated)
            assertEquals("只有真新的被复制", 1, out.copied)
            assertEquals(0, out.deletedOld)
            val local = out.pool.imagesOf(ImageEvent.CLICK).local
            assertEquals(2, local.size)
            assertEquals("原图保留", existing.rel, local[0].rel)
            assertTrue("原文件还在", File(root, existing.rel).isFile)
            assertEquals("index 不动", 3, out.pool.imagesOf(ImageEvent.CLICK).index)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ④ 三态：全部相同（copied=0, duplicated=N）。 */
    @Test
    fun mergeAllSameYieldsZeroCopied() {
        val root = tempRoot()
        try {
            val existing = seed(root, "images/click/e.jpg", byteArrayOf(5, 5))
            val from = poolOf(ImageEvent.CLICK, listOf(seed(root, "images/click/s.jpg", byteArrayOf(5, 5))))
            val to = poolOf(ImageEvent.CLICK, listOf(existing))
            val out = ImageCopy.applyForEvent(
                from, ImageEvent.CLICK, to, root, ImageCopy.Mode.MERGE, confirmed = true,
            )!!
            assertEquals(0, out.copied)
            assertEquals(1, out.duplicated)
            assertEquals(1, out.pool.imagesOf(ImageEvent.CLICK).local.size)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑤ 三态：全部新增（duplicated=0）。 */
    @Test
    fun mergeAllNewYieldsNoDuplicates() {
        val root = tempRoot()
        try {
            val from = poolOf(
                ImageEvent.CLICK,
                listOf(
                    seed(root, "images/click/a.jpg", byteArrayOf(1)),
                    seed(root, "images/click/b.jpg", byteArrayOf(2)),
                ),
            )
            val out = ImageCopy.applyForEvent(
                from, ImageEvent.CLICK, InteractionPool(), root, ImageCopy.Mode.MERGE, confirmed = true,
            )!!
            assertEquals(2, out.copied)
            assertEquals(0, out.duplicated)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑥ 复制是单向读：来源文件与来源池一字不变。 */
    @Test
    fun sourceIsUntouched() {
        val root = tempRoot()
        try {
            val src = seed(root, "images/click/aaaa1111.jpg", byteArrayOf(9, 8, 7))
            val a = poolOf(ImageEvent.CLICK, listOf(src))
            val snapshot = a
            ImageCopy.applyForEvent(a, ImageEvent.CLICK, InteractionPool(), root, ImageCopy.Mode.OVERWRITE, confirmed = true)!!
            assertEquals("来源池必须原样", snapshot, a)
            assertTrue(File(root, src.rel).isFile)
            assertTrue(File(root, src.rel).readBytes().contentEquals(byteArrayOf(9, 8, 7)))
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑦ 坏引用：跳过并计数，不产生新 rel。 */
    @Test
    fun missingSourceFilesAreSkippedAndCounted() {
        val root = tempRoot()
        try {
            val ok = seed(root, "images/click/ok.jpg", byteArrayOf(1, 1, 1))
            val gone = LocalImage(rel = "images/click/gone.jpg", name = "gone.jpg", bytes = 123)
            val a = poolOf(ImageEvent.CLICK, listOf(ok, gone))
            val result = ImageCopy.applyForEvent(
                a, ImageEvent.CLICK, InteractionPool(), root, ImageCopy.Mode.OVERWRITE, confirmed = true,
            )!!
            assertEquals(1, result.copied)
            assertEquals(1, result.skippedMissing)
            assertEquals(1, result.pool.imagesOf(ImageEvent.CLICK).local.size)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑧ 纯 SAF 来源 ⇒ "无可复制"，不是"复制了 0 张的成功"。 */
    @Test
    fun safOnlySourceReportsNothingToCopy() {
        val root = tempRoot()
        try {
            val a = poolOf(ImageEvent.CLICK, emptyList(), files = listOf("content://x/1", "content://x/2"))
            val result = ImageCopy.applyForEvent(
                a, ImageEvent.CLICK, InteractionPool(), root, ImageCopy.Mode.MERGE, confirmed = true,
            )!!
            assertTrue(result.sourceHadNothing)
            assertEquals(0, result.copied)
            assertEquals(0, result.pool.imagesOf(ImageEvent.CLICK).local.size)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑨ 覆盖 + 目标已有图片 + 未确认 ⇒ 返回 null，不写配置也不拷/删任何文件。 */
    @Test
    fun unconfirmedOverwriteIsRefusedAndWritesNothing() {
        val root = tempRoot()
        try {
            val src = seed(root, "images/click/aaaa1111.jpg", byteArrayOf(7))
            val a = poolOf(ImageEvent.CLICK, listOf(src))
            val existing = seed(root, "images/click/existing.jpg", byteArrayOf(8))
            val b = poolOf(ImageEvent.CLICK, listOf(existing))
            val before = b
            val beforeCount = File(root, "images/click").listFiles()!!.size

            assertTrue(ImageCopy.needsConfirm(b, ImageEvent.CLICK, ImageCopy.Mode.OVERWRITE))
            assertFalse("新增不需要确认", ImageCopy.needsConfirm(b, ImageEvent.CLICK, ImageCopy.Mode.MERGE))
            assertNull(ImageCopy.applyForEvent(a, ImageEvent.CLICK, b, root, ImageCopy.Mode.OVERWRITE, confirmed = false))
            assertEquals(before, b)
            assertEquals("未确认时不许拷/删文件", beforeCount, File(root, "images/click").listFiles()!!.size)
            assertTrue(File(root, existing.rel).isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑩ `fileCount` 是外部目录扫描数（与 files 一致），两种模式都不许改它。 */
    @Test
    fun fileCountIsNotTouched() {
        val root = tempRoot()
        try {
            val src = seed(root, "images/click/a.jpg", byteArrayOf(3))
            val a = poolOf(ImageEvent.CLICK, listOf(src))
            val to = poolOf(
                ImageEvent.CLICK,
                local = emptyList(),
                files = listOf("content://x/1", "content://x/2"),
                fileCount = 7,
            )
            val out = ImageCopy.applyForEvent(
                a, ImageEvent.CLICK, to, root, ImageCopy.Mode.OVERWRITE, confirmed = true,
            )!!
            assertEquals(7, out.pool.imagesOf(ImageEvent.CLICK).fileCount)
            assertEquals(listOf("content://x/1", "content://x/2"), out.pool.imagesOf(ImageEvent.CLICK).files)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑪ 字节级：复制后的文件与源文件逐字节相等（证明没走重编码）。 */
    @Test
    fun copiedFilesAreByteIdentical() {
        val root = tempRoot()
        try {
            val bytes = ByteArray(4096) { (it * 7).toByte() }
            val src = seed(root, "images/click/a.jpg", bytes)
            val out = ImageCopy.applyForEvent(
                poolOf(ImageEvent.CLICK, listOf(src)), ImageEvent.CLICK, InteractionPool(), root,
                ImageCopy.Mode.OVERWRITE, confirmed = true,
            )!!
            val newRel = out.pool.imagesOf(ImageEvent.CLICK).local[0].rel
            assertNotNull(newRel)
            assertArrayEquals(bytes, File(root, newRel).readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑫ 体积预估 = 源 local 字节总和（界面"会多占约"的依据）。 */
    @Test
    fun estimateIsTheExactSumOfSourceBytes() {
        val root = tempRoot()
        try {
            val a = poolOf(
                ImageEvent.CLICK,
                listOf(
                    seed(root, "images/click/a.jpg", ByteArray(1000)),
                    seed(root, "images/click/b.jpg", ByteArray(2345)),
                ),
            )
            assertEquals(3345L, ImageCopy.estimateBytes(a, ImageEvent.CLICK))
        } finally {
            root.deleteRecursively()
        }
    }

    /**
     * ⑬ 目录守卫：目标这一栏的旧 `local` 里若混进了**别的目录**的 rel（手改配置/老数据），
     * 覆盖时**不许删它**（否则会删掉全局库或别的事件还在用的图）。
     */
    @Test
    fun overwriteRefusesToDeleteRelOutsideOwnEventDir() {
        val root = tempRoot()
        try {
            val src = seed(root, "images/click/new.jpg", byteArrayOf(1))
            val from = poolOf(ImageEvent.CLICK, listOf(src))
            val globalFile = seed(root, "images/global/global.jpg", byteArrayOf(2))
            // 人为把全局库的文件塞进 click 的 local（真实数据不该这样，但守卫必须挡）
            val to = poolOf(ImageEvent.CLICK, listOf(globalFile))
            val out = ImageCopy.applyForEvent(
                from, ImageEvent.CLICK, to, root, ImageCopy.Mode.OVERWRITE, confirmed = true,
            )!!
            assertEquals("跨目录的旧 rel 不许被删", 0, out.deletedOld)
            assertTrue(File(root, globalFile.rel).isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑭ 源里有图但**一张都没写成功** ⇒ 拒绝执行：不删旧文件、不改配置（磁盘坏时最该保守）。 */
    @Test
    fun refusesWhenNothingCouldBeCopied() {
        val root = tempRoot()
        try {
            val gone1 = LocalImage(rel = "images/click/gone1.jpg", name = "g1.jpg", bytes = 10)
            val gone2 = LocalImage(rel = "images/click/gone2.jpg", name = "g2.jpg", bytes = 20)
            val from = poolOf(ImageEvent.CLICK, listOf(gone1, gone2))
            val old = seed(root, "images/click/old.jpg", byteArrayOf(1, 2, 3))
            val to = poolOf(ImageEvent.CLICK, listOf(old))
            val before = to

            val out = ImageCopy.applyForEvent(
                from, ImageEvent.CLICK, to, root, ImageCopy.Mode.OVERWRITE, confirmed = true,
            )!!
            assertTrue("必须拒绝而不是清空", out.refusedNoCopy)
            assertEquals(0, out.copied)
            assertEquals(0, out.deletedOld)
            assertEquals("配置必须原样", before, out.pool)
            assertTrue("旧文件必须还在", File(root, old.rel).isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑮ 覆盖模式部分失败：拷贝成功的进新列表，旧文件被删，结果里能同时报两张数。 */
    @Test
    fun overwritePartialFailureKeepsWhatWasCopiedAndReportsCounts() {
        val root = tempRoot()
        try {
            val ok = seed(root, "images/click/ok.jpg", byteArrayOf(7))
            val gone = LocalImage(rel = "images/click/gone.jpg", name = "gone.jpg", bytes = 9)
            val from = poolOf(ImageEvent.CLICK, listOf(ok, gone))
            val old = seed(root, "images/click/old.jpg", byteArrayOf(1))
            val to = poolOf(ImageEvent.CLICK, listOf(old))

            val out = ImageCopy.applyForEvent(
                from, ImageEvent.CLICK, to, root, ImageCopy.Mode.OVERWRITE, confirmed = true,
            )!!
            assertFalse(out.refusedNoCopy)
            assertEquals(1, out.copied)
            assertEquals(1, out.skippedMissing)
            assertEquals(1, out.deletedOld)
            assertFalse("旧图按覆盖语义被删", File(root, old.rel).exists())
        } finally {
            root.deleteRecursively()
        }
    }
}