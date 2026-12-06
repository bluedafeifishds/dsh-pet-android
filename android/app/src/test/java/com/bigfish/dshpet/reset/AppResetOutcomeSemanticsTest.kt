package com.bigfish.dshpet.reset

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 235「勾 2 项却说清除了 3 项」的**数据层语义**（纯 Kotlin，不碰 Android/Compose）。
 *
 * - `selectedCount` = 用户勾选的类目数（界面上的行数），**不是**真实删除路径数；
 * - `removedCount` = 真正删成功的 target 数（`characters` 会连带删 `config/<皮肤>`，所以可以更多）；
 * - 两个数的差额就是界面「已清除 %1$d 项（含连带 %2$d 项）」里的 %2$d。
 *
 * 界面是否**用对**这两个数（以及它只处理 `removed > selected` 的方向、全选时可能反过来）
 * 由 `AppResetDoneStateTest` 的源码扫描钉住。
 */
class AppResetOutcomeSemanticsTest {

    private fun ok(key: String, bytes: Long = 8L) = ResetItemResult(
        key = key,
        label = 0,
        bytes = bytes,
        status = ResetStatus.OK,
    )

    private fun failed(key: String) = ResetItemResult(
        key = key,
        label = 0,
        bytes = 0L,
        status = ResetStatus.FAILED,
        failure = ResetFailure.UNKNOWN,
    )

    /**
     * 用户真机抓到的那一幕：勾 2 行，结果「已清除 3 项」。
     *
     * 三个 OK 项里有一个是连带项（例如 `characters` 连带出的 `config/<皮肤>`），
     * 所以 `removedCount(3) - selectedCount(2) == 1`，界面应显示「含连带 1 项」。
     */
    @Test
    fun twoSelectedAndThreeRemovedMeansOneLinkedItem() {
        val outcome = ResetOutcome(
            items = listOf(ok("characters"), ok("config"), ok("action_pack")),
            releasedBytes = 124L * 1024,
            wasRunning = true,
            aborted = false,
            selectedCount = 2,
        )

        assertEquals("removedCount 数的是真实 target 数（含连带）", 3, outcome.removedCount)
        assertEquals(2, outcome.selectedCount)
        assertEquals("差额就是连带项数 = 界面 reset_done_with_chain 的 %2\$d", 1, outcome.removedCount - outcome.selectedCount)
        assertTrue(outcome.failed.isEmpty())
    }

    /** 失败项不许算进「已清除」：否则又会出现一个对不上的数。 */
    @Test
    fun removedCountCountsOnlyOkItems() {
        val outcome = ResetOutcome(
            items = listOf(ok("characters"), failed("config")),
            releasedBytes = 0L,
            wasRunning = false,
            aborted = false,
            selectedCount = 2,
        )

        assertEquals("只有 OK 才算删掉", 1, outcome.removedCount)
        assertEquals(1, outcome.failed.size)
        assertEquals("config", outcome.failed.single().key)
    }

    /**
     * 默认值必须是 0，而且 `0` 恰好让界面的 `selectedCount > 0 && removed > selected`
     * 判断落空——这是「拆除失败中止」「编排抛异常」这两个老调用点不填该字段时的安全网。
     */
    @Test
    fun selectedCountDefaultsToZeroSoOldCallSitesDoNotFakeALinkedCount() {
        val outcome = ResetOutcome(
            items = emptyList(),
            releasedBytes = 0L,
            wasRunning = false,
            aborted = true,
        )

        assertEquals(0, outcome.selectedCount)
        assertTrue(
            "默认 0 时不允许进「含连带」分支（否则会显示『含连带 0 项』）",
            !(outcome.selectedCount > 0 && outcome.removedCount > outcome.selectedCount),
        )
    }
}
