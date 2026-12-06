package com.bigfish.dshpet.pool

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * dsh244 彩蛋素材清单。
 *
 * 素材本身**不进 git**（`assets/` 被忽略），所以这里只钉"清单自洽"：
 * 条数、唯一性、扩展名、URI 形状 —— 这些错了要么点不到、要么点开空白。
 */
class EggAssetsTest {

    @Test
    fun builtinEggListIsTwentyFourUniqueImages() {
        assertEquals("内置彩蛋 24 张（用户 2026-12-06 素材）", 24, EggAssets.NAMES.size)
        assertEquals(
            "不能有重复：会话内不重复的判据依赖清单唯一性",
            24,
            EggAssets.NAMES.toSet().size,
        )
        EggAssets.NAMES.forEach { name ->
            assertTrue(
                "只收静态图（jpg/png）：$name",
                name.endsWith(".jpg") || name.endsWith(".png"),
            )
        }
        // 用户点名的那张必须在（他特意提过 `ojingjing.jpg`）。
        assertTrue("ojingjing.jpg 应在清单里", "ojingjing.jpg" in EggAssets.NAMES)
    }

    @Test
    fun uriPointsAtTheAssetDirectoryCoilCanOpen() {
        assertEquals(
            "Coil 走 file:///android_asset/ 读 APK 内素材",
            "file:///android_asset/egg/keai.png",
            EggAssets.uriOf("keai.png"),
        )
        assertEquals("egg", EggAssets.ASSET_DIR)
    }
}
