package com.bigfish.dshpet.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh137：语音功能包导入守卫的单测。
 *
 * 覆盖用户点名的四条：单条目上限、空间预检（1.5~2GB）、流式解压前提（条目名安全）、
 * 进度条计算。这些是纯函数，真机 944.4MB 包的解压本身由 adb 流程验证。
 */
class TtsImportGuardTest {

    // ---- ① 空间预检 ----

    @Test
    fun `required free bytes for the real 944MB package is the 1_6GB floor`() {
        val pkg = 944L * 1024 * 1024
        val need = TtsImportGuard.requiredFreeBytes(pkg)
        // 944 * 1.6 = 1510.4MB，但下限 1.6GB 更大 → 取 1.6GB（仍落在用户要的 1.5~2GB 内）
        assertEquals(TtsImportGuard.MIN_FREE_BYTES, need)
        assertTrue("必须落在用户要的 1.5~2GB 区间", need in (1500L * 1024 * 1024)..(2100L * 1024 * 1024))
    }

    @Test
    fun `very large package is governed by the inflation factor not the floor`() {
        // 1.5GB 的包 × 1.6 = 2.4GB > 1.6GB 下限 → 应该按膨胀后算
        val pkg = 1536L * 1024 * 1024
        assertTrue("期望 > 2.3GB", TtsImportGuard.requiredFreeBytes(pkg) > 2300L * 1024 * 1024)
    }

    @Test
    fun `small addon package still requires the 1_6GB floor`() {
        // 只补一个 5MB addon：下限 1.6GB 应该压过 5*1.6=8MB
        assertEquals(TtsImportGuard.MIN_FREE_BYTES, TtsImportGuard.requiredFreeBytes(5L * 1024 * 1024))
    }

    @Test
    fun `unknown package size falls back to one GB and stays inside the window`() {
        val need = TtsImportGuard.requiredFreeBytes(null)
        assertEquals(TtsImportGuard.MIN_FREE_BYTES, need)
    }

    @Test
    fun `exactly enough space passes, one byte less is rejected`() {
        val need = TtsImportGuard.requiredFreeBytes(944L * 1024 * 1024)
        assertTrue(TtsImportGuard.hasEnoughSpace(need, need))
        assertFalse(TtsImportGuard.hasEnoughSpace(need - 1, need))
    }

    @Test
    fun `zero or negative declared size is treated as unknown`() {
        assertEquals(TtsImportGuard.MIN_FREE_BYTES, TtsImportGuard.requiredFreeBytes(0))
        assertEquals(TtsImportGuard.MIN_FREE_BYTES, TtsImportGuard.requiredFreeBytes(-5))
    }

    // ---- ② 单条目上限 ----

    @Test
    fun `per entry limit covers every shipped asset`() {
        val vits = 262_607_117L      // 大肥鱼单体
        val bert = 300_754_351L      // int8 bert
        val ssl = 377_689_807L       // ssl.onnx
        assertTrue(vits < TtsImportGuard.PER_ENTRY_LIMIT)
        assertTrue(bert < TtsImportGuard.PER_ENTRY_LIMIT)
        assertTrue(ssl < TtsImportGuard.PER_ENTRY_LIMIT)
    }

    // ---- ③ 条目名安全（zip-slip） ----

    @Test
    fun `zip slip and absolute paths are refused`() {
        assertFalse(TtsImportGuard.safeEntry("../evil.onnx"))
        assertFalse(TtsImportGuard.safeEntry("a/../../evil.onnx"))
        assertFalse(TtsImportGuard.safeEntry("/etc/passwd"))
        assertFalse(TtsImportGuard.safeEntry("\\windows\\x.onnx"))
        assertFalse(TtsImportGuard.safeEntry("C:evil.onnx"))
        assertFalse(TtsImportGuard.safeEntry(""))
    }

    @Test
    fun `normal entries from our own package are accepted`() {
        listOf(
            "manifest.json",
            "vocals_e20_s400_v2Pro.onnx",
            "dfy_t2s_sdec.onnx",
            "gpt_shared.bin",
            "bert_vocab.json",
            "reference.wav",
            "reference.txt",
        ).forEach { assertTrue(it, TtsImportGuard.safeEntry(it)) }
    }

    // ---- ④ 只搬模型文件 ----

    @Test
    fun `only model files survive install`() {
        assertTrue(TtsImportGuard.isModelFile("ssl.onnx"))
        assertTrue(TtsImportGuard.isModelFile("cpu_enc.bin"))
        assertTrue(TtsImportGuard.isModelFile("manifest.json"))
        assertTrue(TtsImportGuard.isModelFile("reference.wav"))
        assertTrue(TtsImportGuard.isModelFile("reference.txt"))
        assertFalse(TtsImportGuard.isModelFile("__MACOSX/._ssl.onnx"))
        assertFalse(TtsImportGuard.isModelFile("README.md"))
    }

    // ---- ⑤ 进度 ----

    @Test
    fun `progress follows bytes read and never reaches one early`() {
        val total = 944L * 1024 * 1024
        assertEquals(0f, TtsImportGuard.progress(0, total), 0.001f)
        assertEquals(0.5f, TtsImportGuard.progress(total / 2, total), 0.01f)
        // 读满也只给 0.99，1f 留给"真正落盘成功"那一刻
        assertEquals(0.99f, TtsImportGuard.progress(total, total), 0.001f)
        assertEquals(0.99f, TtsImportGuard.progress(total * 2, total), 0.001f)
    }

    @Test
    fun `progress with unknown total uses the fallback estimate`() {
        val p = TtsImportGuard.progress(TtsImportGuard.FALLBACK_PACKAGE_BYTES / 2, null)
        assertTrue("有估算进度，不是 0", p > 0.4f)
        assertTrue(p <= 0.99f)
    }
}