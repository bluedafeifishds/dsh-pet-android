package com.bigfish.dshpet.skin

import com.bigfish.dshpet.AssetCatalog
import com.bigfish.dshpet.SourceBox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/**
 * `dsh289`（185）B 方案：`body`（体型分母）与 `anchor`（物理占位框）拆开的判据。
 *
 * 安全边界靠这批用例钉死：**只有"声明框面积 < 外壳 × 0.5"的包才会让 anchor 变成 crop**；
 * 正常包与内置形象（`AssetCatalog.anchor` 默认 = `body`）必须与老行为逐位相同。
 */
class SkinAnchorTest {

    private val declaredLikeBaie = SourceBox(299.6, 241.8, 400.4, 796.2)   // 100.8×554.4
    private val cropLikeBaie = SourceBox(299.6, 241.8, 711.92, 1449.36)    // 412.32×1207.56

    /** 1. 白厄式：声明框只占外壳 11.2% ⇒ anchor 取外壳；**body 仍是 declared**（没被换）。 */
    @Test
    fun `a tiny declared box makes anchor fall back to the crop, body untouched`() {
        val anchor = SkinCatalog.anchorBoxFor(declaredLikeBaie, cropLikeBaie)
        assertEquals("anchor 必须是实测外壳", cropLikeBaie, anchor)
        // 同时断言 body 口径没被这条判据改动：装配出来的 catalog 里 body 仍是 declared。
        val catalog = catalogWith(body = declaredLikeBaie, anchor = anchor)
        assertEquals("body 仍然只当体型分母（declared）", declaredLikeBaie, catalog.body)
        assertEquals("anchor 才是物理占位框", cropLikeBaie, catalog.anchor)
    }

    /** 2. 正常包：声明框占外壳 95% ⇒ anchor == declared（= 老行为）。 */
    @Test
    fun `a trusted declared box keeps anchor identical to the old body`() {
        val crop = SourceBox(0.0, 0.0, 100.0, 100.0)
        // 面积 = 95% × 外壳（0.95 的边长比例下面积 ≈ 90.25%，仍 > 50%，与"可信"同侧）
        val declared = SourceBox(2.5, 2.5, 99.5, 99.5)
        val anchor = SkinCatalog.anchorBoxFor(declared, crop)
        assertEquals("正常包必须保持 declared == anchor（老行为）", declared, anchor)
    }

    /** 3. 没有声明框 ⇒ anchor == crop == body。 */
    @Test
    fun `no declared box falls back to the crop`() {
        val anchor = SkinCatalog.anchorBoxFor(null, cropLikeBaie)
        assertEquals(cropLikeBaie, anchor)
    }

    /** 4. 边界：面积比正好 0.5 ⇒ 取 declared（判据是严格小于）。 */
    @Test
    fun `exactly half the area is still trusted`() {
        val crop = SourceBox(0.0, 0.0, 100.0, 100.0)
        // 面积恰好 = 外壳 × 0.5
        val declared = SourceBox(0.0, 0.0, 100.0, 50.0)
        assertEquals("等于阈值时必须取 declared（严格小于才回退）", declared,
            SkinCatalog.anchorBoxFor(declared, crop))
    }

    /** 5. 内置路径：`AssetCatalog` 不传 anchor ⇒ anchor 默认就是 body（零迁移）。 */
    @Test
    fun `builtin catalog defaults its anchor to body`() {
        val catalog = AssetCatalog(
            canvasWidth = 640,
            canvasHeight = 360,
            body = SourceBox(10.0, 20.0, 110.0, 220.0),
            unionCrop = SourceBox(0.0, 0.0, 640.0, 360.0),
            clips = emptyList(),
            phrases = emptyList(),
        )
        assertSame("不传 anchor 时必须与 body 是同一实例（逐位相同）", catalog.body, catalog.anchor)
    }

    private fun catalogWith(body: SourceBox, anchor: SourceBox) = AssetCatalog(
        canvasWidth = 1024,
        canvasHeight = 1536,
        body = body,
        unionCrop = SourceBox(0.0, 30.68, 1024.0, 1535.04),
        clips = emptyList(),
        phrases = emptyList(),
        anchor = anchor,
    )

    // ---- dsh290（186）：anchor 改吃逐维中位数 --------------------------------------

    /** 白厄 15 段的真实框（2026-12-02 探针实测，与执行方 `alphaBoxRefined` 逐行吻合）。 */
    private val baieBoxes: List<SourceBox> = listOf(
        SourceBox(120.0, 506.0, 904.0, 1440.0),   // ascended_attack
        SourceBox(120.0, 476.0, 904.0, 1376.0),   // ascended_counter
        SourceBox(120.0, 477.0, 904.0, 1380.0),   // ascended_idle
        SourceBox(83.0, 486.0, 941.0, 1386.0),    // ascended_skill1
        SourceBox(120.0, 46.0, 907.0, 1376.0),    // ascended_skill2（顶边被特效甩到 y=46）
        SourceBox(316.0, 506.0, 708.0, 1440.0),   // click
        SourceBox(316.0, 514.0, 708.0, 1440.0),   // daze
        SourceBox(316.0, 506.0, 756.0, 1440.0),   // feed
        SourceBox(316.0, 503.0, 708.0, 1440.0),   // idle
        SourceBox(316.0, 506.0, 708.0, 1440.0),   // idle_blink
        SourceBox(322.0, 434.0, 702.0, 1440.0),   // jump
        SourceBox(322.0, 470.0, 702.0, 1440.0),   // run
        SourceBox(316.0, 506.0, 708.0, 1440.0),   // ult_enter
        SourceBox(0.0, 418.0, 1024.0, 1522.0),    // ult_exit（真整屏特效）
        SourceBox(322.0, 488.0, 702.0, 1440.0),   // walk
    )

    /**
     * 1（本批灵魂之一）：**一段整屏特效不能把中位数拉走**。
     *
     * 14 段 392 宽的普通动作 + 1 段 `(0,418)-(1024,1522)` 的整屏特效 ⇒ 中位数仍是 392 宽。
     * 并集会变成 1024 宽（这是 185 悬空 64px / 贴墙偏 205px 的根因，必须被这条钉死）。
     */
    @Test
    fun `one full screen clip does not drag the median away`() {
        val boxes = ArrayList<SourceBox>()
        // 14 个互不相同的 392 宽框（top 各差 1px，避免被去重合并）
        for (i in 0 until 14) boxes += SourceBox(316.0, 503.0 + i, 708.0, 1440.0)
        boxes += SourceBox(0.0, 418.0, 1024.0, 1522.0)

        val median = SkinCatalog.medianBoxOf(boxes)
        requireNotNull(median)
        assertEquals("宽度必须仍是典型身体的 392", 392.0, median.width, 1e-9)
        assertEquals("左边界取典型值", 316.0, median.left, 1e-9)
        assertEquals("右边界取典型值", 708.0, median.right, 1e-9)
        assertEquals("底边界几乎所有段一致", 1440.0, median.bottom, 1e-9)
    }

    /**
     * 2（本批灵魂之二）：**白厄整体走一遍 ⇒ anchor 是「典型身体」的中位数，不是全画布并集**。
     *
     * `dsh291`（187）更正：**每个动作一票，不按框去重**。15 段里 `click` / `idle_blink` /
     * `ult_enter` 的框虽然完全相同 `(316,506,708,1440)`，但它们是**三个不同动作恰好长得一样**，
     * 去重会把它们压成一个样本（186 就是这么做的）⇒ 样本 15→13、中位 index 7→6、
     * `right 708→756`、`top 488→486`，后果是**贴左墙 3.0px / 贴右墙 36.6px 的不对称**。
     *
     * 顺手量化 185 的两个可见瑕疵（拿并集时）：
     * - 贴左墙：内容离屏幕左边 `316 × 0.6852 ≈ 205px`；拿中位数 ⇒ 偏差归零；
     * - 悬空：并集底 1535 vs 内容底 1440 ⇒ `95 × 0.6852 ≈ 65px`；拿中位数 ⇒ 归零。
     */
    @Test
    fun `baie style pack anchors on the median body not the union shell`() {
        val median = requireNotNull(SkinCatalog.medianBoxOf(baieBoxes))
        assertEquals("中位数框 = 典型身体（15 个动作各一票）",
            SourceBox(316.0, 488.0, 708.0, 1440.0), median)
        assertEquals("宽度 392，远小于并集的 1024", 392.0, median.width, 1e-9)
        assertEquals("高度 952", 952.0, median.height, 1e-9)
        assertEquals("左边 = 内容左（贴墙偏差归零的根据）", 316.0, median.left, 1e-9)
        assertEquals("右边 = 正常站姿的右沿（左右对称的根据）", 708.0, median.right, 1e-9)
        assertEquals("底边 = 内容底（悬空归零的根据）", 1440.0, median.bottom, 1e-9)

        // 声明框只占中位数 15.0% ⇒ 物理占位取中位数（不是 declared，也不是并集）。
        val anchor = SkinCatalog.anchorBoxFor(declaredLikeBaie, median)
        assertEquals("anchor 必须等于中位数框", median, anchor)
        // 并集外壳仍是"装下所有动作"的那个值，一行没动（窗口不能裁帧）。
        assertEquals("并集外壳仍是单段 clip 那档 412 宽", 412.32, cropLikeBaie.width, 1e-9)
    }

    /**
     * 3（`dsh291` 反转 186 的用例）：**同一个框出现 5 次就算 5 个样本**，不做按框去重。
     *
     * `[a ×5, b, c]` 排序后 left = `0,0,0,0,0,10,20` ⇒ 中位 `0`；
     * 去重成 `[a,b,c]` 才会是 `10`。这条钉住"每个动作一票"。
     */
    @Test
    fun `a repeated box counts as separate samples as each action gets one vote`() {
        val a = SourceBox(0.0, 0.0, 100.0, 100.0)
        val b = SourceBox(10.0, 10.0, 110.0, 110.0)
        val c = SourceBox(20.0, 20.0, 120.0, 120.0)
        val median = requireNotNull(SkinCatalog.medianBoxOf(listOf(a, a, a, a, a, b, c)))
        assertEquals("5 个 a 必须按 5 个样本参与排序", 0.0, median.left, 1e-9)
        assertEquals(0.0, median.top, 1e-9)
        assertEquals("右边界 a 的 100 占多数", 100.0, median.right, 1e-9)
    }

    /** 4. 样本 < 3 ⇒ null（调用处退回并集）。0/1/2 个都测。 */
    @Test
    fun `fewer than three boxes yields null`() {
        assertEquals("空集合", null, SkinCatalog.medianBoxOf(emptyList()))
        assertEquals("单个框", null, SkinCatalog.medianBoxOf(listOf(SourceBox(0.0, 0.0, 10.0, 10.0))))
        assertEquals("两个框", null, SkinCatalog.medianBoxOf(
            listOf(SourceBox(0.0, 0.0, 10.0, 10.0), SourceBox(1.0, 1.0, 11.0, 11.0))
        ))
        // 三个框哪怕是同一个（同一姿势的三段动作）也必须给值：它们算 3 个样本。
        assertEquals("三个相同的框 = 三个样本，不是 null",
            SourceBox(120.0, 506.0, 904.0, 1440.0),
            SkinCatalog.medianBoxOf(listOf(baieBoxes[0], baieBoxes[0], baieBoxes[0])))
        // 对照：3 个不同框也必须给值，否则这条用例会掩盖"永远返回 null"的实现错误。
        requireNotNull(SkinCatalog.medianBoxOf(baieBoxes.take(3)))
    }

    /**
     * 5（`dsh291` 新增）：**三个不同动作框完全相同 ⇒ 仍是 3 个样本**，不被压成一个。
     *
     * 真实场景：白厄的 `click` / `idle_blink` / `ult_enter` 都是正面站姿，框逐位相同。
     * 另外记一条结构性事实：六个必需组的兜底副本**根本进不了** [medianBoxOf] 的输入 ——
     * `boxes` 是 `Map<clipId, SourceBox>`，key 天生唯一（真机 `boxed=15/15` = 15 个真实动作），
     * 所以"副本加权"这个问题在这里不存在，不需要用 dedup 去防。
     */
    @Test
    fun `identical boxes from different actions are still separate votes`() {
        val standing = SourceBox(316.0, 506.0, 708.0, 1440.0)
        val arms = SourceBox(120.0, 506.0, 904.0, 1440.0)     // 挥手：120..904
        val skill = SourceBox(120.0, 46.0, 907.0, 1376.0)     // 技能：顶到 y=46
        // 3 个站姿 + 1 挥手 + 1 技能：left 排序 120,120,316,316,316 ⇒ 中位 316（站姿占多数）。
        val median = requireNotNull(SkinCatalog.medianBoxOf(listOf(standing, standing, standing, arms, skill)))
        assertEquals("三个站姿各算一票 ⇒ left 取站姿", 316.0, median.left, 1e-9)
        assertEquals("right 也取站姿", 708.0, median.right, 1e-9)
        assertEquals("top 排序 46,506,506,506,506 ⇒ 506", 506.0, median.top, 1e-9)
    }

    /** 6. 正常包不能退：declared ≈ 中位数 ⇒ anchor 仍是 declared（与 185 及以前逐位相同）。 */
    @Test
    fun `a normal pack still keeps anchor on the declared box`() {
        val boxes = listOf(
            SourceBox(10.0, 12.0, 110.0, 212.0),
            SourceBox(9.0, 11.0, 111.0, 213.0),
            SourceBox(11.0, 13.0, 109.0, 211.0),
        )
        val median = requireNotNull(SkinCatalog.medianBoxOf(boxes))
        val declared = SourceBox(10.0, 12.0, 110.0, 212.0)
        assertEquals("正常包 anchor 必须仍是 declared", declared,
            SkinCatalog.anchorBoxFor(declared, median))
    }
}
