package com.bigfish.dshpet.skin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P3.2 第一步：manifest 校验层（纯函数，不碰 Android / 不碰文件系统）。
 *
 * 这里钉的是**用户拍板的三条硬规矩**：
 * 1. `body_box` / `head_box` 缺一即拒，码必须是 `DSKIN_BOX_MISSING`；
 * 2. 官方手册优先：canvas 可选、facing 默认 right、baseWidth/origin 由 box 推导；
 * 3. 坏包**绝不抛异常**，一律返回 `Fail`（异常逃到 UI 就是崩溃）。
 */
class SkinManifestTest {

    private fun json(
        id: String = "\"self.test.skin\"",
        version: String = "\"1.0.0\"",
        body: String? = "[10, 20, 110, 220]",
        head: String? = "[30, 20, 90, 80]",
        canvas: String? = "[240, 320]",
        type: String? = "\"skin\"",
        kind: String? = "\"content\"",
        schema: String? = null,
        extra: String = "",
    ): String {
        val fields = mutableListOf<String>()
        fields += "\"id\": $id"
        fields += "\"name\": \"测试形象\""
        fields += "\"version\": $version"
        type?.let { fields += "\"type\": $it" }
        kind?.let { fields += "\"kind\": $it" }
        schema?.let { fields += "\"schema\": $it" }
        body?.let { fields += "\"body_box\": $it" }
        head?.let { fields += "\"head_box\": $it" }
        canvas?.let { fields += "\"canvas\": $it" }
        if (extra.isNotEmpty()) fields += extra
        return "{${fields.joinToString(",")}}"
    }

    private fun errorOf(text: String): SkinError {
        val result = SkinManifest.fromJson(text)
        assertTrue("期望 Fail，实际 $result", result is SkinResult.Fail)
        return (result as SkinResult.Fail).issue.error
    }

    private fun okOf(text: String): SkinManifest {
        val result = SkinManifest.fromJson(text)
        assertTrue("期望 Ok，实际 $result", result is SkinResult.Ok)
        return (result as SkinResult.Ok).value
    }

    // ---- 正常路径 -----------------------------------------------------------

    @Test
    fun aCompleteManifestParsesAndDerivesTheP2Fields() {
        val manifest = okOf(json())
        assertEquals("self.test.skin", manifest.id)
        assertEquals("测试形象", manifest.name)
        assertEquals("1.0.0", manifest.version)
        assertEquals(1, manifest.schema)
        // P2 的 baseWidth/baseHeight/originX/originY：包里没有，全靠 body_box 推导。
        assertEquals(100, manifest.baseWidth)
        assertEquals(200, manifest.baseHeight)
        assertEquals(60, manifest.originX)   // left + width/2 = 10 + 50
        assertEquals(220, manifest.originY)  // body_box 下边
        assertEquals(SkinManifest.FACING_RIGHT, manifest.facing)
        // canvas 声明了就照抄；没声明（见下文）才走兜底。
        assertEquals(SkinCanvas(240, 320), manifest.canvas)
        assertEquals(SkinCanvas(240, 320), manifest.effectiveCanvas)
    }

    @Test
    fun aReversedBoxIsNormalisedInsteadOfRejected() {
        // 真实包（白厄 0.1.0）的 head_box 就是 [358,592,308,288]：右下角写在前面。
        val manifest = okOf(json(head = "[90, 80, 30, 20]"))
        assertEquals(30, manifest.headBox.left)
        assertEquals(20, manifest.headBox.top)
        assertEquals(90, manifest.headBox.right)
        assertEquals(80, manifest.headBox.bottom)
    }

    @Test
    fun canvasIsOptionalAndFallsBackToTheBaseFields() {
        val manifest = okOf(json(canvas = null, extra = "\"baseWidth\": 1024, \"baseHeight\": 1536"))
        // canvas 字段不写，baseWidth/baseHeight 兜底成画布
        assertEquals(SkinCanvas(1024, 1536), manifest.effectiveCanvas)
    }

    @Test
    fun withoutAnyCanvasTheBoxesDefineTheCanvas() {
        val manifest = okOf(json(canvas = null))
        assertEquals(SkinCanvas(110, 220), manifest.effectiveCanvas)
    }

    @Test
    fun apiVersionAsStringIsAcceptedJustLikeTheRealPack() {
        // 白厄包的 manifest 写的是 "api_version": "1"（字符串），必须认。
        val manifest = okOf(json(schema = null, extra = "\"api_version\": \"1\""))
        assertEquals(1, manifest.schema)
    }

    @Test
    fun facingDefaultsToRightAndOnlyLeftIsSpecial() {
        assertEquals(SkinManifest.FACING_RIGHT, okOf(json()).facing)
        assertEquals(SkinManifest.FACING_LEFT, okOf(json(extra = "\"facing\": \"left\"")).facing)
        // 不认识的值按默认处理，不因为一个可选字段拒掉整个包。
        assertEquals(SkinManifest.FACING_RIGHT, okOf(json(extra = "\"facing\": \"up\"")).facing)
    }

    @Test
    fun integrityIsReadFromBothFlatAndNestedShapes() {
        assertEquals("abc", okOf(json(extra = "\"integrity\": \"abc\"")).integrity)
        assertEquals(
            "def",
            okOf(json(extra = "\"integrity\": {\"sha256\": \"def\"}")).integrity,
        )
    }

    @Test
    fun nameFallsBackToTheIdAndFormsAreCounted() {
        val manifest = okOf(
            json(extra = "\"forms\": [{\"id\": \"a\"}, {\"id\": \"b\"}]"),
        )
        assertEquals(2, manifest.formCount)
        val withoutName = okOf("""{"id":"x.y","version":"1","body_box":[0,0,10,10],"head_box":[0,0,5,5]}""")
        assertEquals("x.y", withoutName.name)
    }

    // ---- 两条必填 box（用户红线）--------------------------------------------

    @Test
    fun aMissingBodyBoxIsRejectedWithTheNamedCode() {
        assertEquals(SkinError.BOX_MISSING, errorOf(json(body = null)))
    }

    @Test
    fun aMissingHeadBoxIsRejectedWithTheNamedCode() {
        assertEquals(SkinError.BOX_MISSING, errorOf(json(head = null)))
    }

    @Test
    fun aNonArrayBoxIsAlsoTreatedAsMissing() {
        // 写成字符串等于没写：语义上"没有可用的 box"。
        assertEquals(SkinError.BOX_MISSING, errorOf(json(body = "\"10,20,110,220\"")))
        assertEquals(SkinError.BOX_MISSING, errorOf(json(head = "null")))
    }

    @Test
    fun theErrorCodeStringIsExactlyWhatTheUserAskedFor() {
        val result = SkinManifest.fromJson(json(head = null)) as SkinResult.Fail
        assertEquals("DSKIN_BOX_MISSING", result.issue.code)
        assertTrue("提示里要能看出是哪个 box", result.issue.message.contains("head_box"))
    }

    // ---- 几何非法 -----------------------------------------------------------

    @Test
    fun aBoxWithThreeValuesIsInvalid() {
        assertEquals(SkinError.BOX_INVALID, errorOf(json(body = "[10, 20, 110]")))
    }

    @Test
    fun aDegenerateBoxIsInvalid() {
        assertEquals(SkinError.BOX_INVALID, errorOf(json(body = "[10, 20, 10, 220]")))
        assertEquals(SkinError.BOX_INVALID, errorOf(json(head = "[30, 80, 90, 80]")))
    }

    @Test
    fun aBoxOutsideTheCanvasIsInvalid() {
        assertEquals(SkinError.BOX_INVALID, errorOf(json(body = "[10, 20, 400, 220]")))
    }

    @Test
    fun aBoxWithNegativeOriginIsInvalid() {
        assertEquals(SkinError.BOX_INVALID, errorOf(json(body = "[-10, 20, 110, 220]")))
    }

    @Test
    fun fractionalCoordinatesAreRejectedNotRounded() {
        assertEquals(SkinError.BOX_INVALID, errorOf(json(body = "[10.5, 20, 110, 220]")))
    }

    @Test
    fun aMalformedCanvasIsInvalid() {
        assertEquals(SkinError.CANVAS_INVALID, errorOf(json(canvas = "[240]")))
        assertEquals(SkinError.CANVAS_INVALID, errorOf(json(canvas = "[0, 320]")))
        assertEquals(SkinError.CANVAS_INVALID, errorOf(json(canvas = "\"big\"")))
    }

    // ---- 身份 / 类型 / 版本 --------------------------------------------------

    @Test
    fun brokenJsonIsAFailureNotAnException() {
        assertEquals(SkinError.MANIFEST_INVALID, errorOf("{"))
        assertEquals(SkinError.MANIFEST_INVALID, errorOf("[]"))
        assertEquals(SkinError.MANIFEST_INVALID, errorOf(""))
    }

    @Test
    fun aNonSkinTypeIsRejected() {
        assertEquals(SkinError.TYPE_MISMATCH, errorOf(json(type = "\"dress\"")))
        assertEquals(SkinError.TYPE_MISMATCH, errorOf(json(kind = "\"plugin\"")))
    }

    @Test
    fun anUnsupportedSchemaIsRejected() {
        assertEquals(SkinError.SCHEMA_UNSUPPORTED, errorOf(json(schema = "2")))
        assertEquals(SkinError.SCHEMA_UNSUPPORTED, errorOf(json(schema = null, extra = "\"api_version\": \"2\"")))
    }

    @Test
    fun aMissingOrUnsafeIdIsRejected() {
        assertEquals(SkinError.MANIFEST_INVALID, errorOf(json(id = "\"\"")))
        assertEquals(SkinError.MANIFEST_INVALID, errorOf(json(id = "\"../escape\"")))
        assertEquals(SkinError.MANIFEST_INVALID, errorOf(json(id = "\".hidden\"")))
    }

    @Test
    fun aMissingVersionIsRejected() {
        assertEquals(SkinError.MANIFEST_INVALID, errorOf(json(version = "\"\"")))
    }

    // ---- 写回 ---------------------------------------------------------------

    @Test
    fun toJsonCarriesBothBoxesAndTheDerivedFields() {
        val written = okOf(json()).toJson()
        val text = com.bigfish.dshpet.pool.Json.write(written)
        // 推导值必须落盘：下游（几何/吸附/装扮锚点）都读它们，不该各自再算一遍。
        assertTrue(text, text.contains("\"baseWidth\":100"))
        assertTrue(text, text.contains("\"originY\":220"))
        assertTrue(text, text.contains("\"body_box\":[10,20,110,220]"))
        // canvas 缺省时写回的是 effectiveCanvas，下游拿到的永远是具体数值。
        assertTrue(text, text.contains("\"canvas\":[240,320]"))
        // 写回的 manifest 必须能被自己重新读出来（往返一致）。
        val again = SkinManifest.fromJson(text) as SkinResult.Ok
        assertEquals(okOf(json()).bodyBox, again.value.bodyBox)
        assertEquals(okOf(json()).headBox, again.value.headBox)
    }
}
