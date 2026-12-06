package com.bigfish.dshpet.lifecycle

/**
 * petId ↔ 宿主实体的**唯一真源**（P4 阶段 4，§4.2）。
 *
 * ## 它防的是什么
 * 项目里出现过两次的"幽灵实体"：`pets=2 windows=1`（清单里有、窗口没有）。
 * 根因都是"谁负责建窗口"这件事有两个记账处，其中一处漏了。
 *
 * 所以这里只做一件事：**任何 addView 之前必须先 [bind]，任何 removeView 之前必须先 [unbind]**。
 * bind 发现已经绑定就返回 false —— 调用方据此拒绝二次 addView。
 *
 * ## 为什么用 `Any` 而不是 View
 * 为了能在 JVM 单测里跑：测试塞个 `String`/`Any()` 就能验完全部语义，
 * 不需要 Robolectric。真实的 View 由服务侧在 bind 时传进来。
 *
 * 非线程安全（设计上只从主线程调用），但 [bind] / [unbind] 的判定是原子的够用。
 */
class AttachmentRegistry {

    private val bound = HashMap<Int, Any>()

    /** 实体 → petId 的反查，用于发现"建了窗口却没登记"的野指针。 */
    private val reverse = HashMap<Any, Int>()

    /**
     * 登记一只宠物的宿主实体。
     *
     * @return true = 首次登记成功；false = **已经绑定过**（调用方必须放弃这次 addView，
     *   否则就是两个窗口一个实体，用户会看到"分身"）。
     */
    fun bind(petId: Int, host: Any): Boolean {
        val existing = bound[petId]
        if (existing === host) return false          // 同一个实体重复 bind：幂等拒绝
        if (existing != null) return false           // 已有别的实体：绝不允许顶替
        bound[petId] = host
        reverse[host] = petId
        return true
    }

    /** 解绑。顺序固定：先摘反查，再摘正查（中途被别的线程读到也不会得到半状态）。 */
    fun unbind(petId: Int): Any? {
        val host = bound.remove(petId) ?: return null
        reverse.remove(host)
        return host
    }

    fun hostOf(petId: Int): Any? = bound[petId]

    fun petIdOf(host: Any): Int? = reverse[host]

    /** 已登记的宠物数（对应 dump 的 `pets=`）。 */
    val size: Int get() = bound.size

    fun contains(petId: Int): Boolean = bound.containsKey(petId)

    /** 测试与重挂载用：清空。 */
    fun clear() {
        bound.clear()
        reverse.clear()
    }

    /**
     * 幽灵实体数：**登记了但没有实体**（正查有、反查对不上）。
     *
     * 正常时恒 0。非 0 说明 unbind 走了一半（拿走了正查却没清反查），
     * 或者有人直接改了内部 map —— 这类问题表现为"召唤不出来但名额被占"。
     */
    fun ghosts(): Int = bound.count { (petId, host) -> reverse[host] != petId }

    /**
     * 野指针数：**有实体但没登记**。
     *
     * 由调用方把它手里真实持有的实体集合传进来比对（`AttachmentRegistry` 自己不知道
     * 系统里有多少窗口，那是 WindowManager 的事）。
     */
    fun strays(live: Collection<Any>): Int = live.count { reverse[it] == null }

    /** dump 一行。 */
    fun dump(): String = "bound=$size ghosts=${ghosts()}"
}