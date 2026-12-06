package com.bigfish.dshpet.pool

import com.bigfish.dshpet.config.ConfigPaths
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 清理无主图片（dsh263 / 160）。第一原则：**宁可清不掉，也不许误删**。
 */
class ImageOrphansTest {

    private fun root(): File = File(System.getProperty("java.io.tmpdir"), "image-orphans-${System.nanoTime()}")

    private fun seedImage(root: File, rel: String, bytes: ByteArray): File {
        val f = File(root, rel)
        f.parentFile?.mkdirs()
        f.writeBytes(bytes)
        return f
    }

    /** 造一个只引用指定 rel 的 InteractionImages.json（形状与真实文件一致）。 */
    private fun writeConfig(root: File, skinId: String?, locals: List<String>, globalLocals: List<String> = emptyList()) {
        val dir = ConfigPaths.dirFor(root, skinId)
        dir.mkdirs()
        fun localArray(rels: List<String>): String =
            rels.joinToString(",", "[", "]") { """{"rel":"$it","name":"x","animated":false,"frames":1,"durationMs":0,"bytes":1}""" }
        val events = ImageEvent.entries.joinToString(",") { e ->
            """"${e.key}":{"enabled":false,"fileCount":0,"files":[],"local":${localArray(emptyList())},"ignored":[],"index":0}"""
        }
        // 只有第一个事件带上 locals（测试不关心分布，只关心并集）
        val withLocals = if (locals.isEmpty()) events else events.replaceFirst(
            """"${ImageEvent.entries.first().key}":{"enabled":false,"fileCount":0,"files":[],"local":[]""",
            """"${ImageEvent.entries.first().key}":{"enabled":false,"fileCount":0,"files":[],"local":${localArray(locals)}""",
        )
        val json = """{"version":4,"globalFolderUri":null,"globalFiles":[],"globalLocal":${localArray(globalLocals)},"globalIndex":0,"images":{$withLocals}}"""
        File(dir, "InteractionImages.json").writeText(json)
    }

    /** ① 配置存在但读不出来 ⇒ 拒绝执行，一个文件都不删。 */
    @Test
    fun unreadableConfigRefusesAndDeletesNothing() {
        val root = root()
        try {
            val img = seedImage(root, "images/click/a.jpg", byteArrayOf(1, 2, 3))
            val dir = ConfigPaths.dirFor(root, null)
            dir.mkdirs()
            File(dir, "InteractionImages.json").writeText("{ this is not json ")

            val scanned = ImageOrphans.scan(root)
            assertTrue(scanned is ImageOrphans.Result.Refused)
            val path = (scanned as ImageOrphans.Result.Refused).unreadableConfig
            assertNotNull("必须给出读不出来的配置文件路径", path)

            val cleaned = ImageOrphans.clean(root)
            assertTrue(cleaned is ImageOrphans.CleanResult.Refused)
            assertTrue("拒绝执行时不许删任何文件", img.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ② 并集覆盖三个来源；只删那张真孤儿（git 里最容易漏的是 globalLocal 与 legacy）。 */
    @Test
    fun unionCoversEverySourceAndOnlyTrueOrphansAreDeleted() {
        val root = root()
        try {
            val fromSkinA = seedImage(root, "images/click/a.jpg", byteArrayOf(1))
            val fromGlobal = seedImage(root, "images/global/g.webp", byteArrayOf(2))
            val fromLegacy = seedImage(root, "images/move/l.jpg", byteArrayOf(3))
            val orphan = seedImage(root, "images/click/orphan.jpg", byteArrayOf(4, 5, 6, 7))

            writeConfig(root, "a", locals = listOf("images/click/a.jpg"))
            writeConfig(root, null, locals = emptyList(), globalLocals = listOf("images/global/g.webp"))
            val legacyDir = File(root, "interaction")
            legacyDir.mkdirs()
            File(legacyDir, "InteractionImages.json").writeText(
                """{"version":4,"globalLocal":[],"images":{"move":{"enabled":false,"fileCount":0,"files":[],"local":[{"rel":"images/move/l.jpg","name":"l","animated":false,"frames":1,"durationMs":0,"bytes":1}],"ignored":[],"index":0}}}""",
            )

            val scanned = ImageOrphans.scan(root) as ImageOrphans.Result.Ok
            assertEquals(listOf("images/click/orphan.jpg"), scanned.files.map { it.rel })
            assertEquals(4L, scanned.bytes)

            val cleaned = ImageOrphans.clean(root) as ImageOrphans.CleanResult.Deleted
            assertEquals(1, cleaned.count)
            assertEquals(4L, cleaned.bytes)
            assertFalse("真孤儿必须被删", orphan.exists())
            assertTrue("skin 配置引用的不许删", fromSkinA.isFile)
            assertTrue("globalLocal 引用的不许删", fromGlobal.isFile)
            assertTrue("legacy 老路径引用的不许删", fromLegacy.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ③ files/config、files/characters、files/audio 一个字节不动；也不删目录。 */
    @Test
    fun neverTouchesOtherDirectoriesOrDirectories() {
        val root = root()
        try {
            seedImage(root, "images/click/orphan.jpg", byteArrayOf(9))
            val configFile = File(root, "config/a/PhrasePool.json").also { it.parentFile.mkdirs(); it.writeText("{}") }
            val charFile = File(root, "characters/x/manifest.json").also { it.parentFile.mkdirs(); it.writeText("{}") }
            val audioFile = File(root, "audio/k.wav").also { it.parentFile.mkdirs(); it.writeBytes(byteArrayOf(1)) }
            writeConfig(root, "a", locals = emptyList())

            val before = listOf(configFile, charFile, audioFile, File(root, "images/click")).map { it.exists() }
            ImageOrphans.clean(root)
            assertEquals(before, listOf(configFile, charFile, audioFile, File(root, "images/click")).map { it.exists() })
            assertTrue("目录不许删", File(root, "images/click").isDirectory)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ④ 没有任何配置却有图片 ⇒ 不敢当孤儿删（拒绝执行）。 */
    @Test
    fun noConfigAtAllRefusesInsteadOfDeletingEverything() {
        val root = root()
        try {
            val img = seedImage(root, "images/click/a.jpg", byteArrayOf(1))
            val scanned = ImageOrphans.scan(root)
            assertTrue(scanned is ImageOrphans.Result.Refused)
            assertNull("这条不是'配置读不出来'，而是'一个配置都没有'", (scanned as ImageOrphans.Result.Refused).unreadableConfig)
            ImageOrphans.clean(root)
            assertTrue(img.isFile)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑤ 配置都存在、且都在用 ⇒ 0 孤儿（UI 那一行会整行不渲染）。 */
    @Test
    fun noOrphansWhenEverythingIsReferenced() {
        val root = root()
        try {
            seedImage(root, "images/click/a.jpg", byteArrayOf(1))
            writeConfig(root, "a", locals = listOf("images/click/a.jpg"))
            val scanned = ImageOrphans.scan(root) as ImageOrphans.Result.Ok
            assertTrue(scanned.files.isEmpty())
            assertEquals(0L, scanned.bytes)
        } finally {
            root.deleteRecursively()
        }
    }

    /** ⑥ 字节统计用真实大小（不是条数、也不是配置里的 bytes 字段）。 */
    @Test
    fun byteTotalUsesRealFileSizes() {
        val root = root()
        try {
            seedImage(root, "images/click/o1.jpg", ByteArray(1000))
            seedImage(root, "images/click/o2.jpg", ByteArray(2000))
            writeConfig(root, "a", locals = emptyList())
            val scanned = ImageOrphans.scan(root) as ImageOrphans.Result.Ok
            assertEquals(2, scanned.files.size)
            assertEquals(3000L, scanned.bytes)
        } finally {
            root.deleteRecursively()
        }
    }
}
