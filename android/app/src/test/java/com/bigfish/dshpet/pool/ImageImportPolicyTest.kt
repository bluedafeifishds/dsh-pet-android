package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * UB-05：导入结束后的"改不改配置 / 删不删旧文件"决策表。
 *
 * 每一条都对应一个真实的数据丢失形状（删除红线）：
 * - 读失败被当成空目录；
 * - 全部失败退化成删空；
 * - 部分失败仍按"新列表"prune。
 */
class ImageImportPolicyTest {

    private fun decide(
        scanOk: Boolean = true,
        scanned: Int = 10,
        imported: Int = 10,
        skippedOther: Int = 0,
        budgetExhausted: Boolean = false,
    ) = ImageImportPolicy.decide(scanOk, scanned, imported, skippedOther, budgetExhausted)

    @Test
    fun readFailureAbortsAndKeepsEverything() {
        assertEquals(ImageImportPolicy.Decision.ABORT_READ_FAILED, decide(scanOk = false))
    }

    @Test
    fun allFailedAbortsAndKeepsEverything() {
        assertEquals(
            "有图可导、一张没成功、且有 IO/预算类失败 ⇒ 不许改配置/不许 prune",
            ImageImportPolicy.Decision.ABORT_ALL_FAILED,
            decide(imported = 0, skippedOther = 3),
        )
        assertEquals(
            "预算中途用尽也是同类",
            ImageImportPolicy.Decision.ABORT_ALL_FAILED,
            decide(imported = 0, skippedOther = 3, budgetExhausted = true),
        )
    }

    @Test
    fun genuineEmptyFolderUpdatesRefsButKeepsOldFiles() {
        assertEquals(
            ImageImportPolicy.Decision.APPLY_KEEP_FILES,
            decide(scanned = 0, imported = 0),
        )
    }

    @Test
    fun partialFailureNeverPrunesOldFiles() {
        assertEquals(
            ImageImportPolicy.Decision.APPLY_KEEP_FILES,
            decide(imported = 7, skippedOther = 3),
        )
        assertEquals(
            ImageImportPolicy.Decision.APPLY_KEEP_FILES,
            decide(imported = 7, budgetExhausted = true),
        )
    }

    @Test
    fun allPolicyRejectedStillOnlyUpdatesRefs() {
        // 全部是"过大/帧太多"这类策略拒收：能更新引用，但不能因为 imported=0 就把旧文件删空。
        assertEquals(
            ImageImportPolicy.Decision.APPLY_KEEP_FILES,
            decide(imported = 0, skippedOther = 0),
        )
    }

    @Test
    fun onlyFullSuccessPrunes() {
        assertEquals(
            ImageImportPolicy.Decision.APPLY_AND_PRUNE,
            decide(imported = 10, skippedOther = 0),
        )
    }
}
