package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 合并算法的**结构不变量**（dsh231）。
 *
 * 这里只测 [`MergedBuiltinCatalog.combine`] —— 它是**纯函数**（不碰 Context / 文件 / Bitmap），
 * 所以这些断言能在 JVM 上跑，不需要真机、不需要 1.4 GB 素材包。
 *
 * 为什么值得钉：合并的错在真机上表现为"某个动作找不到帧"、"整只鱼大小漂掉"、
 * "列表里少了一条动作" —— 全是靠肉眼发现的。而下面这四条是**数学性质**，一旦成立就不会随
 * 素材包版本变化（所以断言"包含关系"而不是"等于某个尺寸"）。
 */
class MergedBuiltinCatalogTest {

    private fun box(l: Double, t: Double, r: Double, b: Double) = SourceBox(l, t, r, b)

    private fun clip(
        id: String,
        group: String,
        name: String,
        files: List<String> = emptyList(),
        frames: Int = 3,
        fps: Double = 24.0,
        crop: SourceBox = box(100.0, 50.0, 500.0, 330.0),
        path: String = "",
        keyEvery: Int = 0,
        synthetic: Boolean = false,
    ) = ClipSpec(
        id = id,
        group = group,
        fps = fps,
        frames = frames,
        path = path,
        crop = crop,
        files = files,
        keyEvery = keyEvery,
        name = name,
        synthetic = synthetic,
    )

    private fun catalog(body: SourceBox, clips: List<ClipSpec>) = AssetCatalog(
        canvasWidth = 640,
        canvasHeight = 360,
        body = body,
        unionCrop = WindowGeometry.union(clips),
        clips = clips,
        phrases = listOf("台词"),
    )

    /** 内置：idle / click（两个）+ eat；素材包：一段同义 click、一段异组同名的 click、一段新增 random。 */
    private fun builtin() = catalog(
        body = box(212.0, 60.0, 428.0, 330.0),
        clips = listOf(
            clip("idle_aaaaaaaaaaaa", "idle", "待机呼吸休闲", path = "clips/idle_aaaaaaaaaaaa"),
            clip("click_bbbbbbbbbbbb", "click", "点击回应-害羞惊讶", path = "clips/click_bbbbbbbbbbbb"),
            clip("anger_ccccccccccc", "anger", "点击回应-傲娇生气", path = "clips/anger_ccccccccccc"),
            clip("eat_dddddddddddd", "eat", "吃白饭", path = "clips/eat_dddddddddddd"),
        ),
    )

    private fun pack() = listOf(
        // 同组同名 ⇒ 应被吸收：id/group/name 用内置的，帧用素材包的
        clip(
            "shenshen#idle", "idle", "待机呼吸休闲",
            files = listOf("frames/idle/0001.webp", "frames/idle/0002.webp", "frames/idle/0003.webp"),
            frames = 3,
            fps = 24.0,
            crop = box(159.0, 33.0, 461.0, 357.0),
            keyEvery = 12,
        ),
        clip(
            "shenshen#click", "click", "点击回应-害羞惊讶",
            files = listOf("frames/click/0001.webp"),
            frames = 1,
            crop = box(160.0, 40.0, 460.0, 350.0),
        ),
        // 异组同名（内置在 anger、素材包在 click）⇒ **不算重复**，两条都要在
        clip(
            "shenshen#anger", "click", "点击回应-傲娇生气",
            files = listOf("frames/anger/0001.webp"),
            frames = 1,
            crop = box(200.0, 60.0, 440.0, 340.0),
        ),
        // 纯新增（素材包独有）
        clip(
            "shenshen#random", "random", "下五子棋",
            files = listOf("frames/random/0001.webp"),
            frames = 1,
            crop = box(20.0, 10.0, 620.0, 350.0), // ← 故意比内置外壳大，用来验证 unionCrop
        ),
    )

    /** ① 尺子不许漂：`body` 必须原样取内置的（"两个都 100% 却一大一小"那个 bug 的根）。 */
    @Test
    fun bodyAlwaysComesFromBuiltin() {
        val base = builtin()
        val combined = MergedBuiltinCatalog.combine(base, pack())
        assertEquals("body 必须等于内置 body（缩放基准）", base.body, combined.catalog.body)
        assertNotEquals(
            "body 不许取并集（并集会比内置大，于是整只鱼变小）",
            combined.catalog.unionCrop,
            combined.catalog.body,
        )
    }

    /**
     * ② 外壳必须装得下**每一个** clip 的 crop（全覆盖，不抽样）。
     *
     * 这条比"unionCrop 等于某个尺寸"有用得多：尺寸随素材包版本变，包含关系不会。
     */
    @Test
    fun unionCropContainsEveryClipCrop() {
        val combined = MergedBuiltinCatalog.combine(builtin(), pack())
        val union = combined.catalog.unionCrop
        assertEquals("合并结果是 4(内置) + 4(包) - 3(按名吸收) = 5 段", 5, combined.catalog.clips.size)
        for (c in combined.catalog.clips) {
            assertTrue(
                "并集必须包含 ${c.id} 的 crop：union=$union crop=${c.crop}",
                union.left <= c.crop.left &&
                    union.top <= c.crop.top &&
                    union.right >= c.crop.right &&
                    union.bottom >= c.crop.bottom,
            )
        }
        // 素材包那段 20..620 的宽动作必须把外壳撑到 620。
        assertEquals(20.0, union.left, 0.001)
        assertEquals(620.0, union.right, 0.001)
    }

    /**
     * ③ 去重键是 **`name`**：
     * - 同组同名 ⇒ 吸收，**id/group/name 保留内置、帧用素材包**；
     * - **异组同名也吸收**（「傲娇生气」内置 `anger` / 素材包 `click`，真机上曾因此出现两个「吃白饭」）
     *   —— 因为 `group` 是引擎状态组、不是用户分类（`tagsOf` 先看 `ActionMenu.topOf(name)`）。
     */
    @Test
    fun dedupeKeyIsNameOnly() {
        val combined = MergedBuiltinCatalog.combine(builtin(), pack())
        val clips = combined.catalog.clips
        assertEquals(3, combined.dup)
        assertEquals(1, combined.packOnly) // 只有「下五子棋」是纯新增
        assertEquals(1, combined.builtinOnly) // eat 吃白饭（素材包没有同名动作）
        assertEquals(4 + 4 - 3, clips.size)

        val absorbedIdle = clips.single { it.id == "idle_aaaaaaaaaaaa" }
        assertEquals("同义动作保留内置 id", "idle_aaaaaaaaaaaa", absorbedIdle.id)
        assertEquals("但帧要换成素材包的", 3, absorbedIdle.files.size)
        assertTrue("frames 要指向素材包目录", absorbedIdle.files.first().startsWith("frames/"))
        assertEquals("keyEvery 也要跟着素材包", 12, absorbedIdle.keyEvery)
        assertEquals("crop 跟着素材包（更紧的框）", 159.0, absorbedIdle.crop.left, 0.001)

        // 异组同名：只留内置那一条（id/group 都是内置的），素材包那条不再单独出现。
        val anger = clips.filter { it.name == "点击回应-傲娇生气" }
        assertEquals("异组同名也要合并，否则用户会看到两个同名动作", 1, anger.size)
        assertEquals("anger_ccccccccccc", anger.single().id)
        assertEquals("保留内置 group（引擎状态组）", "anger", anger.single().group)
        assertTrue("素材包那条的 id 不应再出现", clips.none { it.id == "shenshen#anger" })
    }

    /**
     * ④ id 允许重复，但**只允许"必需组兜底"那种重复**。
     *
     * ⚠️ 这一条不能写成"id 必须唯一"：`SkinCatalog` 对六个引擎必需组有兜底 ——
     * 包里缺某组时**复制一段现有动作、只改 group、id 不变**，为的是同一份帧只解一遍。
     * 所以这里钉的是：**同 id 的多段，group 互不相同，且帧规格（files/frames/fps）完全相同**。
     * 将来谁把兜底改成"复制出新 id"，或者"同 id 换了帧"，这条会当场炸 —— 前者会变慢（重复解码），
     * 后者会让两段动作互相读对方的帧。
     */
    @Test
    fun duplicateIdsOnlyForRequiredGroupFallback() {
        // 模拟 SkinCatalog 的必需组兜底：复制 idle，改 group=eat，id 不变，**并标记 synthetic**。
        // 标记是关键：副本的身份来自数据字段，不来自"它排在最后一个"。
        val packWithFallback = pack() + clip(
            "shenshen#idle", "eat", "待机呼吸休闲",
            files = listOf("frames/idle/0001.webp", "frames/idle/0002.webp", "frames/idle/0003.webp"),
            frames = 3,
            fps = 24.0,
            crop = box(159.0, 33.0, 461.0, 357.0),
            keyEvery = 12,
            synthetic = true,
        )
        val combined = MergedBuiltinCatalog.combine(builtin(), packWithFallback)
        val byId = combined.catalog.clips.groupBy { it.id }
        for ((id, group) in byId) {
            if (group.size <= 1) continue
            assertEquals("同 id 的多段必须 group 互不相同（id=$id）", group.size, group.map { it.group }.toSet().size)
            val first = group.first()
            for (other in group.drop(1)) {
                assertEquals("同 id 必须同帧数（id=$id）", first.frames, other.frames)
                assertEquals("同 id 必须同帧率（id=$id）", first.fps, other.fps, 0.0001)
                assertEquals("同 id 必须同帧清单（id=$id）", first.files, other.files)
            }
        }

        // ★ 这条是 2026-11-21 真机 bug 的回归钉：源条（素材包 idle）**必须**被内置按名吸收，
        //   兜底副本**必须**保留 ⇒ 名字叫「待机呼吸休闲」的应该是 **2 条**，不是 3 条。
        //   （旧实现用 `idCount > 1 ⇒ 排除出同名表`，把源条也排掉，真机上出现了 3 条。）
        val sameName = combined.catalog.clips.filter { it.name == "待机呼吸休闲" }
        assertEquals("同义源条被吸收 + 副本保留 = 2 条", 2, sameName.size)
        assertEquals(setOf("idle", "eat"), sameName.map { it.group }.toSet())
        assertTrue("副本必须是 synthetic 那条", sameName.single { it.group == "eat" }.synthetic)
        assertTrue("被吸收的源条沿用内置 id", sameName.any { it.id == "idle_aaaaaaaaaaaa" && it.group == "idle" })
        assertEquals("兜底副本不计入 dup（它不是同义吸收）", 3, combined.dup)

        // ② id 的多重集口径：合并后 = 内置全保留 + 素材包里**没被按名吸收**的那些
        //    + **必需组兜底副本**（synthetic，永远保留）。
        //    （被吸收的素材包段，id 按 B 规则让位给内置 id —— 所以这一条不能写成"= 内置 ∪ 素材包"，
        //     那样反而把"同义动作保留内置 id"这个约定判成错。）
        val builtinNames = builtin().clips.map { it.name }.toSet()
        val survivingPack = packWithFallback.filter { c -> c.synthetic || c.name !in builtinNames }
        val expected = (builtin().clips + survivingPack).map { it.id }.groupingBy { it }.eachCount()
        assertEquals("合并不许凭空增删 id（多重集相等）", expected, byId.mapValues { it.value.size })
    }

    /**
     * ⑤ 算法版本常量必须显眼、且改动它会留下痕迹。
     *
     * 这条断言的本意**不是**"这个数很神圣"，而是：
     * - 它在测试里出现，就多了一个"这里有个必须动的常量"的显式提示（改 `combine()` 的人会看到）；
     * - 谁要是把 `CACHE_ALGO` 改回去/删掉，测试当场红。
     *
     * ⚠️ 改了 `combine()` 的语义 ⇒ **先把这个数 +1，再把这个断言里的期望值同步 +1**。
     */
    @Test
    fun cacheAlgoIsPinnedSoChangingCombineForcesABump() {
        assertEquals(4, MergedBuiltinCatalog.CACHE_ALGO)
    }
}
