package com.bigfish.dshpet.lifecycle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 宿主登记表（P4 阶段 4）。
 *
 * 它防的是项目里出现过两次的"幽灵实体"（`pets=2 windows=1`）。
 * 所以重点用例是"**重复 bind 必须被拒绝**"——那是二次 addView 的唯一闸门。
 */
class AttachmentRegistryTest {

    @Test
    fun `first bind succeeds`() {
        val r = AttachmentRegistry()
        val host = Any()
        assertTrue(r.bind(0, host))
        assertEquals(1, r.size)
        assertTrue(r.contains(0))
        assertEquals(host, r.hostOf(0))
        assertEquals(0, r.petIdOf(host))
    }

    @Test
    fun `binding the same host twice is rejected`() {
        val r = AttachmentRegistry()
        val host = Any()
        assertTrue(r.bind(0, host))
        assertFalse("同一个实体重复 bind 必须拒绝（否则会 addView 两次）", r.bind(0, host))
        assertEquals(1, r.size)
    }

    @Test
    fun `binding a different host to the same pet is rejected`() {
        val r = AttachmentRegistry()
        assertTrue(r.bind(0, Any()))
        assertFalse("已有宿主时绝不允许顶替", r.bind(0, Any()))
        assertEquals(1, r.size)
    }

    @Test
    fun `unbind returns the host and frees the slot`() {
        val r = AttachmentRegistry()
        val host = Any()
        r.bind(0, host)
        assertEquals(host, r.unbind(0))
        assertEquals(0, r.size)
        assertNull(r.hostOf(0))
        assertNull("反查也要清干净", r.petIdOf(host))
        assertTrue("解绑后可以重新绑定", r.bind(0, Any()))
    }

    @Test
    fun `unbinding an unknown pet is a no-op`() {
        val r = AttachmentRegistry()
        assertNull(r.unbind(42))
        assertEquals(0, r.size)
    }

    @Test
    fun `multiple pets are independent`() {
        val r = AttachmentRegistry()
        assertTrue(r.bind(0, Any()))
        assertTrue(r.bind(1, Any()))
        assertEquals(2, r.size)
        r.unbind(0)
        assertEquals(1, r.size)
        assertTrue(r.contains(1))
    }

    @Test
    fun `ghosts are zero in normal operation`() {
        val r = AttachmentRegistry()
        r.bind(0, Any())
        r.bind(1, Any())
        assertEquals("正查反查一致时恒 0", 0, r.ghosts())
        r.unbind(0)
        assertEquals(0, r.ghosts())
    }

    @Test
    fun `strays are windows that were never registered`() {
        val r = AttachmentRegistry()
        val mine = Any()
        val orphan = Any()
        r.bind(0, mine)
        assertEquals("有实体但没登记就是野指针", 1, r.strays(listOf(mine, orphan)))
        assertEquals(0, r.strays(listOf(mine)))
    }

    @Test
    fun `clear wipes both directions`() {
        val r = AttachmentRegistry()
        val host = Any()
        r.bind(0, host)
        r.clear()
        assertEquals(0, r.size)
        assertNull(r.petIdOf(host))
        assertEquals("清空后旧实体会被算成野指针", 1, r.strays(listOf(host)))
    }

    @Test
    fun `dump line is stable`() {
        val r = AttachmentRegistry()
        r.bind(0, Any())
        assertEquals("bound=1 ghosts=0", r.dump())
    }
}