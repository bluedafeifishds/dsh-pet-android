package com.bigfish.dshpet

/**
 * 「前台应用感知」的用户选择：哪些包名在前台时把桌宠藏起来。
 *
 * ## 为什么是分号而不是 JSON
 *
 * `settings/pet.json` 的后端是"扁平键值 + 原子写"，项目里**没有 JSON 数组先例**：
 * [CompanionCodec] 用 `"x,y;x,y"`、`CompanionSkins` 用 `"1=skin;2=skin"`，
 * 都是单个 String 键塞进一条自定义分隔符编码。这里沿用同一套写法，理由是：
 *
 * - 一个 String 键就能存完，不需要给偏好后端加数组类型，也不新开文件；
 * - 纯文本、可读、可手改、可 `grep`，出问题时用户自己打开 `pet.json` 就能看懂；
 * - 解析不依赖任何 JSON 库，坏一条只丢那条（对照 `CompanionSkins.decode`：
 *   「坏一条不许毁全部」）；
 * - 分隔符无歧义 —— 合法包名的字符表只有字母、数字、下划线和点，
 *   **永远不会出现 `;`**，所以不需要转义层。
 *
 * ## 为什么要排序
 *
 * [encode] 先 `sorted()` 再拼接，同一个集合**只有一种字节表示**。否则
 * `Set` 的迭代顺序（HashSet/LinkedHashSet 各不相同）会让"集合没变"的一次落盘
 * 写出不同字符串：存档 diff 变脏、`read` 与 `write` 之间误判成改动。
 * 排序也让 [decode] 的上限截断是确定性的（不依赖输入顺序）。
 *
 * ## 上限为什么是 32
 *
 * 判据是"够用 + 有界"：用户勾选是给"会玩的应用"用的，一个人真正希望
 * 藏桌宠的应用通常是个位数，32 留了充足余量；同时它保证这条偏好键的长度
 * 有上界（32 × ~64 字符），不会因为误勾几百个应用把 `pet.json` 撑大，
 * 也不会让前台事件里的集合判断变得昂贵。
 *
 * 纯函数、零 Android 依赖、不抛异常：所有输入（含 `null` 与垃圾串）都返回
 * 一个集合，永不抛出。
 */
object WatchedAppsCodec {

    /** 最多记多少个应用。见类注释「上限为什么是 32」。 */
    const val MAX_APPS = 32

    /**
     * 条目分隔符。合法包名里不可能出现 `;`，所以不需要转义。
     * 与 `CompanionCodec` 的 `';'` 同一取舍。
     */
    private const val SEPARATOR = ";"

    /**
     * 包名合法性：至少两段、点分隔，每段必须**字母开头**、后续只允许
     * 字母/数字/下划线。
     *
     * - 允许 `_`：真实应用名里确实有（`com.example.my_game`），拒掉会让用户
     *   勾不上那个应用，且表现成"选了也没用"的静默失败；
     * - 要求至少一个点：单段名字不是包名（多半是脏数据或被截断的串）；
     * - 首段必须字母开头：数字开头的不是合法 Java/Android 包名。
     */
    private val PACKAGE_NAME = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    /**
     * 包名长度上界（Android 包名实际远短于此，这里只用来挡垃圾/超长串，
     * 避免一条畸形输入把偏好键撑爆）。
     */
    private const val MAX_PACKAGE_LENGTH = 255

    /**
     * 把用户选择编码成一个偏好字符串。
     *
     * 顺序固定为：**过滤非法 → 去重 → 排序 → 取前 [MAX_APPS] → 用 `;` 连接**。
     * 空集返回 `""`（不是 `null`，调用方不必处理两种"空"）。
     */
    fun encode(packages: Set<String>): String = packages
        .filter { isLegalPackage(it) }
        .distinct()
        .sorted()
        .take(MAX_APPS)
        .joinToString(SEPARATOR)

    /**
     * 解存档。**宽容**：`null`/空白 ⇒ 空集；坏条目（空串、非法、超长）逐条丢弃，
     * 不会因为一条垃圾就让整份选择作废。
     *
     * 超过 [MAX_APPS] 个合法项时**先排序再取前 32**（而不是"取输入里靠前的 32 个"），
     * 这样同一份超长存档无论写成什么顺序，解出来的都是同一个集合。
     * 返回的 `Set` 保留排序后的迭代顺序（`LinkedHashSet`），方便调用方直接展示。
     */
    fun decode(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(SEPARATOR)
            .map { it.trim() }
            .filter { isLegalPackage(it) }
            .distinct()
            .sorted()
            .take(MAX_APPS)
            .toSet()
    }

    /** 这个字符串能不能当包名用（见 [PACKAGE_NAME] 的取舍说明）。 */
    fun isLegalPackage(name: String): Boolean =
        name.length <= MAX_PACKAGE_LENGTH && PACKAGE_NAME.matches(name)
}
