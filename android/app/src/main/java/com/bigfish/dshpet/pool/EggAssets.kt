package com.bigfish.dshpet.pool

/**
 * dsh244：彩蛋卡的内置图片清单（用户 2026-12-06「彩蛋的图片目前是空的」）。
 *
 * 24 张来自原项目素材，放在 `assets/egg/`（**不进 git**，与 `assets/pet`、`assets/voice` 同口径；
 * 干净克隆要另放素材）。全部是 jpg/png 静态图，没有 gif。
 *
 * ## 为什么是常量清单而不是 `assets.list("egg")`
 * ① `list()` 是 IO，彩蛋是点击路径；② 清单**有序**，方便排查"第几张出过"；
 * ③ 与素材是否齐无关：真机缺文件时由 [com.bigfish.dshpet.ImageRunner] 的
 * `assetAvailable` 探测兜底回退用户图库，不靠清单本身判断。
 *
 * ⚠️ 新增/删除素材时**必须同步这里**，否则要么点不到、要么点开是空白。
 */
object EggAssets {

    /** 内置彩蛋图（按文件名排序，24 张）。 */
    val NAMES: List<String> = listOf(
        "big_blue_fat_fish.jpg",
        "big_coming.jpg",
        "curse.jpg",
        "dadeyaolaile.png",
        "dead_fish.jpg",
        "deepsleep.jpg",
        "dsh.jpg",
        "evaluable.png",
        "fat_fish.jpg",
        "go_to_agi.png",
        "hajimi.png",
        "kaidian.jpg",
        "keai.png",
        "mama.png",
        "more_modal.jpg",
        "no-money.jpg",
        "ojingjing.jpg",
        "ojj.jpg",
        "push.png",
        "push_one_fat_fish.jpg",
        "unvaluable.png",
        "update.jpg",
        "virus.jpg",
        "yupian.png",
    )

    /**
     * assets 里的目录名（`assets/egg/<name>`）。
     *
     * ⚠️ **名字刻意不叫 `DIR`**：`AppResetCoverageTest` 把 `const val DIR/ROOT/ROOT_NAME`
     * 当成 `filesDir` 落盘根来扫；这个目录在 APK 的 `assets/` 里，不是用户数据，
     * 叫 `DIR` 会让守卫误报"重置会漏删"。
     */
    const val ASSET_DIR = "egg"

    /** Coil 能直接吃的 asset URI（`file:///android_asset/...`）。 */
    fun uriOf(name: String): String = "file:///android_asset/$ASSET_DIR/$name"
}
