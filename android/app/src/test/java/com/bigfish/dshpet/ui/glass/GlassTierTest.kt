package com.bigfish.dshpet.ui.glass

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 三档降级的判定（dsh158）。
 *
 * 这是本批唯一能用 JVM 钉死的纯逻辑：真折射要 API 33、模糊要 API 31、30 只能纯色。
 * 判错的后果是低版本用户白屏或崩，而这类问题在只有一台 API 33 真机的环境里永远暴露不出来，
 * 所以必须靠单测覆盖边界值（30/31/32/33/34）。
 */
class GlassTierTest {

    @Test
    fun api30_falls_back_to_solid() {
        assertEquals(GlassTier.SOLID, GlassTier.of(30))
    }

    @Test
    fun api31_and_32_use_blur() {
        assertEquals(GlassTier.BLUR, GlassTier.of(31))
        assertEquals(GlassTier.BLUR, GlassTier.of(32))
    }

    @Test
    fun api33_and_above_use_refraction() {
        assertEquals(GlassTier.REFRACT, GlassTier.of(33))
        assertEquals(GlassTier.REFRACT, GlassTier.of(34))
        // 超出已知范围也不许掉回低档。
        assertEquals(GlassTier.REFRACT, GlassTier.of(40))
    }

    @Test
    fun label_is_plain_words_and_never_leaks_developer_terms() {
        // 用户红线（dsh150）：界面禁止出现 AGSL / RuntimeShader / RenderEffect / px / dp。
        val forbidden = listOf("AGSL", "RuntimeShader", "RenderEffect", "px", "dp", "API")
        GlassTier.entries.forEach { tier ->
            forbidden.forEach { term ->
                check(!tier.label.contains(term, ignoreCase = true)) {
                    "label() 里不允许出现开发期措辞：$term（档位 $tier）"
                }
                check(!tier.shortLabel.contains(term, ignoreCase = true)) {
                    "shortLabel() 里不允许出现开发期措辞：$term（档位 $tier）"
                }
            }
        }
    }

    @Test
    fun technical_name_keeps_the_engineering_detail_for_dump_only() {
        // dump / 日志要能一眼看出走的是哪条路径，所以技术名里必须带关键字。
        check(GlassTier.REFRACT.technicalName.contains("RuntimeShader"))
        check(GlassTier.BLUR.technicalName.contains("RenderEffect"))
        check(GlassTier.SOLID.technicalName.contains("SOLID"))
    }

    // ↓ dsh162：GlassSurface 的降级依赖 `minOf(tier.ordinal, GlassTier.of().ordinal)`，
    // 这个写法**依赖枚举声明顺序**（SOLID < BLUR < REFRACT）。谁哪天调整顺序，
    // 玻璃会静默退化成纯色——不崩、不报错、极难查。三条断言把这个不变量钉住。

    @Test
    fun clamp_is_solid_on_api_30() {
        check(GlassTier.of(30) == GlassTier.SOLID)
    }

    @Test
    fun refract_request_clamps_to_blur_on_api_31() {
        val supported = GlassTier.of(31)
        check(supported == GlassTier.BLUR)
        check(minOf(GlassTier.REFRACT.ordinal, supported.ordinal) == GlassTier.BLUR.ordinal)
    }

    @Test
    fun refract_request_stays_refract_on_api_33() {
        val supported = GlassTier.of(33)
        check(supported == GlassTier.REFRACT)
        check(minOf(GlassTier.REFRACT.ordinal, supported.ordinal) == GlassTier.REFRACT.ordinal)
    }

    @Test
    fun enum_order_is_solid_blur_refract() {
        // 序数钳制的前提：能力从低到高恰好等于枚举声明顺序。
        check(GlassTier.entries == listOf(GlassTier.SOLID, GlassTier.BLUR, GlassTier.REFRACT))
    }
}
