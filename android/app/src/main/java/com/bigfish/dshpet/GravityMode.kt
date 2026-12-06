package com.bigfish.dshpet

/**
 * 全局重力的三种模式（FR-03，2026-12-02 用户拍板三选一）。
 *
 * 历史背景：`gravityEnabled` 那个 Switch 曾经是**双重假开关** ——
 * ①引擎侧零消费（全仓只有定义与 UI）——**这才是它坏掉的真因**；②键不在 `WATCHED_KEYS` 里，
 * 改了连 `reloadOptions()` 都不触发（补一句 dsh339 事实：那个集合今天整体恒放行，见
 * `PetPreferences.WATCHED_KEYS` 的注释，所以别再把"进集合"当成生效机制）。
 * 本类取代它，并且由 [dirOf] 真正接到物理上。
 *
 * `key` 是持久化契约：写进 `files/settings/pet.json` 的 `gravityMode` 字段，改名要写迁移。
 */
enum class GravityMode(val key: String) {
    /** 陀螺仪方向（默认，= 升级前行为）：手机怎么倾斜，它就往哪边滑。 */
    TILT("tilt"),

    /** 固定向下：不跟手机倾斜，始终往下掉。 */
    DOWN("down"),

    /** 关闭重力：飘在空中匀速漂移，撞边像台球弹开。 */
    OFF("off"),
    ;

    companion object {
        /** 手改坏了文件不该让 App 起不来：认不出的 key 一律退回陀螺仪方向。 */
        fun fromKey(key: String?): GravityMode = entries.firstOrNull { it.key == key } ?: TILT

        /**
         * 从「新键 + 旧开关」解出模式 —— 迁移只在这里做一次（纯函数，可 JVM 单测）。
         *
         * 规则：**新键优先**；只有新键缺失时才看旧 `gravityEnabled`
         * （`true` / 缺失 → [TILT] = 升级前行为不变；`false` → [OFF]）。
         * **幂等**：一旦写下新键，旧键无论怎样都不再影响结果（所以"已存在 gravityMode 时旧键不许覆盖"）。
         */
        fun resolve(newKey: String?, legacyEnabled: Boolean?): GravityMode =
            newKey?.let { fromKey(it) } ?: if (legacyEnabled != false) TILT else OFF
    }
}

/**
 * 纯函数：把「模式 + 传感器读数」折成**世界的重力方向**（零 Android 依赖，可 JVM 单测）。
 *
 * 这是全项目**唯一**的重力方向决策点 —— 服务在 `doFrame` 里只调它一次，然后逐只写
 * `handle.engine.tiltX = worldTiltX` / `handle.engine.tiltY = worldTiltY`
 * （`PetEngine` 上就这两个字段，**没有** `setTilt(...)` 之类的方法；"整块世界共用同一个重力向量"
 * 就是靠这里算一次、再逐只写同一组值实现的）。
 *
 * ⚠️ `OFF` 传 `(0.0, 0.0)` 就够，**不要去动 `RicePhysics`**：
 * `step` 里的重力项是 `pull * tx * dt` / `pull * ty * dt`，两个 0 即归零；
 * 而 `hypot(0,0)=0` 不会触发方向归一化，`takeIf { it.isFinite() }` 也放行 0.0。
 * 另一条死路：**不能靠 `gravity = 0` 关重力** —— `RicePhysics` 把 `gravity` 夹在
 * `GRAVITY_MIN..GRAVITY_MAX = .25..4.0`，0 会被抬成 0.25。
 */
fun dirOf(mode: GravityMode, tiltX: Double, tiltY: Double): Pair<Double, Double> = when (mode) {
    GravityMode.TILT -> tiltX to tiltY
    GravityMode.DOWN -> 0.0 to 1.0
    GravityMode.OFF -> 0.0 to 0.0
}

/**
 * 白饭的重力方向（**必须与桌宠分开**）。
 *
 * 碗走的是另一条路（服务级 `tiltX/tiltY` 直传 `RicePhysics`，不过 `PetEngine` 字段），
 * 而 `FeedingModule` 的"能不能吃"靠 `rice.settled`，`settled` 又来自
 * `RicePhysics.atRest(y >= bottom - 1)` —— **碗一旦失重就永远不会 settled，宠物永远吃不到饭**。
 *
 * 所以：重力三选一针对的是**桌宠本身**，不是食物。两种非常规模式都按"食物始终受向下重力"处理。
 */
fun foodDirOf(mode: GravityMode, tiltX: Double, tiltY: Double): Pair<Double, Double> =
    when (mode) {
        GravityMode.TILT -> tiltX to tiltY
        GravityMode.DOWN, GravityMode.OFF -> 0.0 to 1.0
    }
