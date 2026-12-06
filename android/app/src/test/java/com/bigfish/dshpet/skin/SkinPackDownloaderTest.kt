package com.bigfish.dshpet.skin

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 分卷下载器的**可离线判定**部分（dsh191）。
 *
 * 真下载要联网，JVM 单测不碰；但"什么时候能追加、什么时候必须重下"这类判定
 * 恰恰是最容易写错、又最难在真机上复现的地方（代理返回 200 整个文件时追加 =
 * 拼出一个双倍大的坏 zip，最后表现为"校验不一致"）。所以把它抽成纯函数钉死。
 */
class SkinPackDownloaderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun volume(bytes: Long = 10, sha: String = "a".repeat(64)) = PackVolume(
        name = "core",
        bytes = bytes,
        unpackedBytes = bytes,
        sha256 = sha,
        url = "https://example.com/core.zip",
    )

    @Test
    fun no_range_header_at_offset_zero() {
        assertNull(SkinPackDownloader.resumeHeader(0))
        assertNull(SkinPackDownloader.resumeHeader(-5))
        assertEquals("bytes=1024-", SkinPackDownloader.resumeHeader(1024))
    }

    @Test
    fun only_206_may_append() {
        assertEquals(SkinPackDownloader.Mode.APPEND, SkinPackDownloader.classify(206, 500))
    }

    /** 服务器不理 Range、直接给整个文件：必须重下，追加会拼出两倍大的坏文件。 */
    @Test
    fun a_plain_200_restarts_instead_of_appending() {
        assertEquals(SkinPackDownloader.Mode.RESTART, SkinPackDownloader.classify(200, 500))
        assertEquals(SkinPackDownloader.Mode.RESTART, SkinPackDownloader.classify(200, 0))
    }

    @Test
    fun range_unsatisfiable_is_its_own_case() {
        assertEquals(
            SkinPackDownloader.Mode.RANGE_UNSATISFIABLE,
            SkinPackDownloader.classify(416, 500),
        )
    }

    @Test
    fun other_status_codes_are_errors() {
        for (code in listOf(301, 403, 404, 500, 503)) {
            assertEquals("HTTP $code", SkinPackDownloader.Mode.ERROR, SkinPackDownloader.classify(code, 0))
        }
    }

    /** sha256 流式实现要能算出已知值（用一段可预测的内容验）。 */
    @Test
    fun sha256_matches_a_known_digest() {
        val f = tmp.newFile("probe.bin")
        f.writeText("abc")
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            SkinPackDownloader.sha256Of(f),
        )
    }

    @Test
    fun short_sha_is_eight_chars_and_never_empty() {
        assertEquals("64d81c15", SkinPackDownloader.shortSha("64d81c15c2ea85e1"))
        assertEquals("abc", SkinPackDownloader.shortSha("abc"))
        assertEquals("?", SkinPackDownloader.shortSha(""))
    }

    /** 已下完 + 大小对得上 → 直接复用，不重复下载（"继续"按钮的语义基础）。 */
    @Test
    fun completed_volume_is_reused() {
        val dir = tmp.newFolder("packs")
        val dl = SkinPackDownloader(dir)
        val v = volume(bytes = 3)
        dl.finalFile(v).writeText("abc")
        assertEquals(dl.finalFile(v), dl.completed(v))
    }

    /** 大小不对的残留不能当"已下完"（半截文件被当成完整包是最坏的一种"静默错"）。 */
    @Test
    fun a_file_with_wrong_length_is_not_treated_as_complete() {
        val dir = tmp.newFolder("packs2")
        val dl = SkinPackDownloader(dir)
        val v = volume(bytes = 10)
        dl.finalFile(v).writeText("abc")
        assertNull(dl.completed(v))
    }

    @Test
    fun part_file_sits_next_to_the_final_one_and_is_not_named_zip() {
        val dir = tmp.newFolder("packs3")
        val dl = SkinPackDownloader(dir)
        val v = volume()
        assertTrue(dl.partFile(v).name.endsWith(".zip.part"))
        assertTrue(!dl.partFile(v).name.endsWith(".part.zip"))
        assertEquals(dl.finalFile(v).parentFile, dl.partFile(v).parentFile)
    }

    /**
     * "继续"时显示的进度 = **已完成块**的字节数，不是文件长度。
     *
     * `.part` 被预分配成整卷大小，长度永远等于总量 —— 拿它当进度会让按钮一按就显示 100%。
     */
    @Test
    fun existing_bytes_counts_finished_chunks_not_the_preallocated_file() {
        val dir = tmp.newFolder("packs4")
        val dl = SkinPackDownloader(dir)
        val v = volume(bytes = 40L * 1024 * 1024)
        assertEquals(0L, dl.existingBytes(v))
        // 第一版留下的顺序前缀：前两块（16MB）覆盖完整 ⇒ 认成已完成
        dl.partFile(v).writeBytes(ByteArray(16 * 1024 * 1024))
        assertEquals(16L * 1024 * 1024, dl.existingBytes(v))
    }

    /** 预分配出来的"满长度文件"**不能**被当成下完了（一个字节都没校验过）。 */
    @Test
    fun a_preallocated_full_length_file_is_not_treated_as_finished() {
        val dir = tmp.newFolder("packs6")
        val dl = SkinPackDownloader(dir)
        val v = volume(bytes = 40L)
        dl.partFile(v).writeBytes(ByteArray(40))
        assertEquals(0L, dl.existingBytes(v))
    }

    /** 本地残留比清单还大 = 坏文件，不能被当成续传起点（否则永远下不完）。 */
    @Test
    fun an_oversized_leftover_is_not_used_as_a_resume_offset() {
        assertEquals(37L, SkinPackDownloader.resumeOffsetFor(37, 100))
        assertEquals(0L, SkinPackDownloader.resumeOffsetFor(101, 100))
        assertEquals(0L, SkinPackDownloader.resumeOffsetFor(-1, 100))
        assertEquals(0L, SkinPackDownloader.resumeOffsetFor(0, 100))
    }

    @Test
    fun double_volume_names_map_to_distinct_files() {
        assertTrue(
            PackVolume.fileNameOf("extra1") != PackVolume.fileNameOf("extra2"),
        )
        assertEquals(File("extra1.zip").name, PackVolume.fileNameOf("EXTRA1"))
    }

    /** 直连不通时的备用路线：只换前缀，路径与文件名不动（sha256 仍然按原内容校验）。 */

    // ---- 源的选择 -------------------------------------------------------------

    @Test
    fun sources_are_direct_then_gh_proxy_com_then_ghproxy_net() {
        val d = SkinPackDownloader(File("unused-dir"))
        val url = "https://github.com/o/r/releases/download/v1/core.zip"
        // 顺序就是实测速度顺序：直连最快，ghproxy.net 只有 0.002MB/s，只能兜底。
        assertEquals(
            listOf("直连", "gh-proxy.com", "ghproxy.net"),
            d.sourcesFor(url).map { it.label },
        )
        assertEquals("https://gh-proxy.com/$url", d.sourcesFor(url)[1].url)
    }

    @Test
    fun a_non_github_url_gets_no_mirror_because_prefixing_would_be_meaningless() {
        val d = SkinPackDownloader(File("unused-dir"))
        assertEquals(
            listOf("直连"),
            d.sourcesFor("https://example.com/core.zip").map { it.label },
        )
    }

    // ---- 速度窗口（分块与单流共用） --------------------------------------------

    @Test
    fun a_fast_source_never_trips_the_watchdog() {
        var now = 0L
        val window = SourceSpeedWindow(
            floorBps = 50_000,
            windowNanos = 6_000_000_000L,
            clock = { now },
        )
        // 6 秒内 6MB ⇒ 1MB/s，远高于门槛。
        repeat(6) {
            now += 1_000_000_000L
            assertFalse("快源不该被判慢", window.add(1_000_000L))
        }
    }

    @Test
    fun a_source_slower_than_the_floor_trips_after_one_window() {
        var now = 0L
        val window = SourceSpeedWindow(
            floorBps = 50_000,
            windowNanos = 6_000_000_000L,
            clock = { now },
        )
        // 6 秒只走 60KB ⇒ 10KB/s，低于 50KB/s 门槛 ⇒ 该换源。
        now += 6_000_000_000L
        assertTrue("慢源必须被判慢", window.add(60_000L))
    }

    @Test
    fun the_watchdog_does_not_judge_before_the_window_elapses() {
        var now = 0L
        val window = SourceSpeedWindow(50_000, 6_000_000_000L, clock = { now })
        now += 100_000_000L // 0.1 秒
        assertFalse("窗口没到就不判，否则首帧抖动会误杀快源", window.add(1L))
    }

    // ---- 单流续传 -------------------------------------------------------------

    @Test
    fun a_partial_single_stream_file_resumes_with_a_range_header() {
        // 单流路径当初写死 offset=0（从 0 重下 266MB）；这条钉住"起点来自已有字节"。
        val dir = File("build/tmp/downloader-resume-${System.nanoTime()}")
        dir.mkdirs()
        val v = volume(bytes = 1_000_000)
        val downloader = SkinPackDownloader(dir)
        val part = downloader.partFile(v)
        part.writeBytes(ByteArray(250_000))

        val offset = SkinPackDownloader.resumeOffsetFor(part.length(), v.bytes)
        assertEquals(250_000L, offset)
        assertEquals("bytes=250000-", SkinPackDownloader.resumeHeader(offset))

        dir.deleteRecursively()
    }
}
