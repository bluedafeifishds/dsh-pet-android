package com.bigfish.dshpet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
/**
 * "形象是进程级单例"这个现状在 `PetOverlayService` 里的边界（`dsh269` 第 1 步）：
 * 每形象一份的 loader 登记表 + 换形象只洗该洗的那批。
 *
 * 只测**纯逻辑**（不碰 Android）：loader 用 `String` 冒充，足以钉死
 * "同形象共用"与"5 形象 = 120MB"两条，以及"换形象时谁跟着换"。
 */
class SkinRuntimeRegistryTest {

    private val mb = 1024L * 1024L

    @Test
    fun sameSkinSharesOneLoaderInstance() {
        var created = 0
        val registry = SkinRuntimeRegistry<String>(24 * mb)
        val first = registry.getOrCreate("self.baie.q") { created++; "loader-q" }
        val second = registry.getOrCreate("self.baie.q") { created++; "loader-q2" }
        assertSame("同形象两只必须共用一个 loader", first, second)
        assertEquals(1, created)
        assertEquals(1, registry.skinCount())
    }

    @Test
    fun differentSkinsGetDifferentLoaders() {
        val registry = SkinRuntimeRegistry<String>(24 * mb)
        val a = registry.getOrCreate("a") { "loader-a" }
        val b = registry.getOrCreate("b") { "loader-b" }
        val builtin = registry.getOrCreate(null) { "loader-builtin" }
        assertNotSame(a, b)
        assertNotSame(a, builtin)
        assertEquals(3, registry.skinCount())
    }

    @Test
    fun fiveSkinsBudgetIs120MB() {
        val registry = SkinRuntimeRegistry<String>(24 * mb)
        registry.getOrCreate(null) { "builtin" }
        for (i in 1..4) registry.getOrCreate("skin$i") { "loader$i" }
        assertEquals(5, registry.skinCount())
        assertEquals("用户拍板：5 形象 = 120MB 绝对上限", 120 * mb, registry.budgetBytes())
    }

    @Test
    fun sixthSkinIsRefusedInsteadOfOverBudget() {
        val registry = SkinRuntimeRegistry<String>(24 * mb)
        registry.getOrCreate(null) { "builtin" }
        for (i in 1..4) registry.getOrCreate("skin$i") { "loader$i" }
        val refused = try {
            registry.getOrCreate("skin5") { "over budget" }
            false
        } catch (e: IllegalArgumentException) {
            true
        }
        assertTrue("第 6 个形象必须拒绝，而不是超预算", refused)
        assertEquals("拒绝后不许偷偷占位", 5, registry.skinCount())
        assertEquals(120 * mb, registry.budgetBytes())
    }

    /**
     * 上限打满后，**正常路径**（`getOrCreateCapped`）不许抛异常：
     * 复用内置形象的 loader，形象数与预算都不涨。
     *
     * 未来「无限分身」一开，第 6 个不同形象会真的走到这里；抛出去就是崩在"生一只"上。
     */
    @Test
    fun cappedLookupFallsBackInsteadOfThrowing() {
        val registry = SkinRuntimeRegistry<String>(24 * mb)
        registry.getOrCreate(null) { "builtin" }
        for (i in 1..4) registry.getOrCreate("skin$i") { "loader$i" }
        val reused = registry.getOrCreateCapped("skin5", fallbackSkinId = null) { "never-created" }
        assertEquals("必须复用内置那一个", "builtin", reused)
        assertEquals("不许偷偷占位", 5, registry.skinCount())
        assertEquals(120 * mb, registry.budgetBytes())
    }

    @Test
    fun removingASkinFreesItsBudget() {
        val registry = SkinRuntimeRegistry<String>(24 * mb)
        registry.getOrCreate("a") { "loader-a" }
        registry.getOrCreate("b") { "loader-b" }
        var closed: String? = null
        assertTrue(registry.remove("b") { closed = it })
        assertEquals("loader-b", closed)
        assertEquals(24 * mb, registry.budgetBytes())
        assertFalse(registry.remove("b") { closed = it })
    }

    @Test
    fun clearClosesEverything() {
        val registry = SkinRuntimeRegistry<String>(24 * mb)
        registry.getOrCreate(null) { "builtin" }
        registry.getOrCreate("a") { "loader-a" }
        val closed = ArrayList<String>()
        registry.clear { closed += it }
        assertEquals(listOf("builtin", "loader-a"), closed)
        assertEquals(0, registry.skinCount())
        assertEquals(0, registry.budgetBytes())
    }

    // ---- 换形象时"谁跟着换" ----------------------------------------------------

    @Test
    fun motherAlwaysFollows() {
        assertTrue(SkinScope.follows(petId = 0, explicitlyChosen = true))
        assertTrue(SkinScope.follows(petId = 0, explicitlyChosen = false))
    }

    @Test
    fun companionFollowsOnlyWhenTheUserNeverChoseItsSkin() {
        // dsh286：判据从"当前 skinId 是否等于正在离开的形象"改成"用户有没有显式选过"。
        // 没选过 ⇒ 跟随（含从内置继承来的那种）。
        assertTrue(SkinScope.follows(petId = 1, explicitlyChosen = false))
        assertTrue(SkinScope.follows(petId = 2, explicitlyChosen = false))
        // 显式选过（不管是第三方还是显式选内置）⇒ 不许动它。
        assertFalse(SkinScope.follows(petId = 1, explicitlyChosen = true))
    }
}
