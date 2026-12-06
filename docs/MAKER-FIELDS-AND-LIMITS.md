# 制作三件套 · 字段与上限清单（逐字对照代码）

## 1. 用途与读法

这份清单是另外三份制作文档（**形象与动作包 / 插件 / 音色包**）的公共底座：字段名、文件名、常量值、超限行为一律以代码为准，本文件每一条都附 `代码位置: 文件:行号` 供逐条核对。
所有代码路径相对 `repo\android\app\src\main\java\com\bigfish\dshpet`；资源目录为 `repo\android\app\src\main\res`。
包里没写的字段一律按报文里的默认值走；代码里没有的东西本文件写「代码中没有」，不做补全。

## 2. 形象包（`SkinManifest`）

### 2.1 字段全表（`SkinManifest.kt`）

`data class SkinManifest` 定义在 `SkinManifest.kt:57-88`，解析在 `SkinManifest.kt:181-285`。

| JSON 键 | Kotlin 字段 / 类型 | 必填 | 默认值 | 语义（一句话） | 代码位置 |
|---|---|---|---|---|---|
| `id` | `id: String` | **必填** | 无（缺了就是空串，随即被判非法） | 包标识，安装后**直接当目录名**，必须过 `isSafeId` | `SkinManifest.kt:58`、解析 `:206-207`、校验 `:338-349` |
| `name` | `name: String` | 可选 | 缺省 = `id` | 列表/详情里显示的名字 | `SkinManifest.kt:59`、`:214` |
| `version` | `version: String` | **必填** | 无 | 版本号，最多 32 字符（不能为空），且不能含控制字符 | `SkinManifest.kt:60`、`:209-212` |
| `schema` | `schema: Int` | 可选 | `1` | 包格式版本，**只认 1**；别名 `schema_version`、`api_version` | `SkinManifest.kt:61`、`:190-196` |
| `body_box` | `bodyBox: SkinBox`（四个整数） | **必填** | 无 | 身体源像素矩形 `[x1,y1,x2,y2]`，锚点由它推导 | `SkinManifest.kt:62`、`:237-238`、`:289-311` |
| `head_box` | `headBox: SkinBox`（四个整数） | **必填** | 无 | 头部源像素矩形 | `SkinManifest.kt:63`、`:239-240` |
| `canvas` | `canvas: SkinCanvas?`（两个整数） | 可选 | `null` | 源像素画布 `[w,h]`，两个值都必须是正整数 | `SkinManifest.kt:65`、`:217-227` |
| `type` | `type: String` | 可选 | `"skin"` | 包类型，只接受 `skin` | `SkinManifest.kt:66`、`:198-199` |
| `facing` | `facing: String` | 可选 | `"right"` | 声明朝向 `left` / `right`；**不认识的值回落 `right`，不拒包**。⚠️ **不改渲染朝向**：只被写进登记簿（`SkinInstaller.kt:570`、`SkinRegistry.kt:31`），真正朝向由 `PetEngine.facingRight` 按速度方向决定 ⇒ 做包时写它没有可见效果 | `SkinManifest.kt:67`、`:242-246` |
| `no_clone` | `noClone: Boolean` | 可选 | `false` | **代码里没有行为**：只解析（`:272`）并写回（`:130`），全仓无读取点 ⇒ 写 `true` 也不会禁止分身 | `SkinManifest.kt:68`、`:272`、`:130` |
| `integrity` | `integrity: String?` | 可选 | `null` | 包里声明的值**全代码无读取点**（只解析 `:248-249`、写回 `:132`）。同 id 同 version 的**判重**用的是**安装器对 zip 自己算的 SHA-256**（`SkinInstaller.kt:131` `sha256(zip)`、`:185` `sameContent`）⇒ 作者写这个字段不影响判重，改内容要**升 version** | `SkinManifest.kt:70`、`:248-249`；`SkinInstaller.kt:131`、`:185` |
| `forms` | `formCount: Int` | 可选 | `0` | 多形态数组**只记项数、不解释，且不写回**（`toJson` 不含它）⇒ 等于完全不保留 | `SkinManifest.kt:72`、`:274` |
| `voiceId` | `voiceId: String?` | 可选 | `null` | 包作者推荐的音色 id；别名 `default_tts`，空白串视为没声明 | `SkinManifest.kt:80`、`:277-278` |
| `phrases` | `phrases: Map<PhraseState, List<String>>` | 可选 | 空表 | 按状态的包自带台词，上限见第 3 节 | `SkinManifest.kt:85`、`:253-257` |
| `kind` | 不入 data class | 可选 | 无 | 若出现必须等于 `content`，否则 `TYPE_MISMATCH` | `SkinManifest.kt:201-203` |
| —— | `phraseWarnings: List<String>` | 非 JSON 字段 | 空表 | 解析 `phrases` 时的警告（未知状态名），由安装方 `Log.w` | `SkinManifest.kt:87` |

补充事实（都影响做包）：

- **`baseWidth` / `baseHeight` / `originX` / `originY` 不是可写字段**：包里写了也忽略，只作为 `canvas` 缺失时的兜底来源；真正渲染用的 `effectiveCanvas` 由 `canvas` → `baseWidth/baseHeight` → 两个 box 的并集依次兜底。`SkinManifest.kt:91-107`、`:123-126`、`:230-234`。
- **`body_box` 允许任意书写顺序**：读入时排序（真实包里出现过 `[358, 592, 308, 288]`），只有「归一化后宽或高为零」才判非法。`SkinManifest.kt:33-41`、`:302-303`。
- **box 还要过两道**：不能有负坐标；声明了 canvas 时 `right/bottom` 不能超出画布。`SkinManifest.kt:304-309`。
- **未知键会被静默丢弃**：安装时 `SkinInstaller` 用 `manifest.toJson()` 重写包内 `manifest.json`（`SkinInstaller.kt:543-544`），而 `toJson` 只写它认识的键（`SkinManifest.kt:110-139`）⇒ 任何本类不认识的键在安装那一刻消失，无日志、无提示。`SkinManifest.kt:170-180`。
- `voiceId` / `forms` / `kind` **不写回**安装后的 manifest；`voiceId` 另存进登记簿 `SkinEntry`（`SkinRegistry.kt:36`、`:51`、`SkinInstaller.kt:574`），`forms` 与 `kind` 无任何落点。
- 分卷包（`part.json`）可通过 `fallbackId` / `fallbackVersion` / `fallbackCanvas` 兜底身份与画布。`SkinManifest.kt:154-168`、`:269`。

### 2.2 身份校验常量（`SkinManifest` 伴生对象）

| 常量名 | 值 | 含义 | 代码位置 |
|---|---|---|---|
| `TYPE_SKIN` | `"skin"` | 唯一接受的 `type` | `SkinManifest.kt:142` |
| `KIND_CONTENT` | `"content"` | 唯一接受的 `kind` | `SkinManifest.kt:143` |
| `FACING_LEFT` / `FACING_RIGHT` | `"left"` / `"right"` | 朝向取值 | `SkinManifest.kt:144-145` |
| `SUPPORTED_SCHEMA` | `1` | 只认这一个 `schema` | `SkinManifest.kt:148` |
| `MAX_ID_LENGTH` | `64` | `id` 长度上限（字符） | `SkinManifest.kt:150`、判定 `:339` |
| `MAX_VERSION_LENGTH` | `32` | `version` 长度上限（字符） | `SkinManifest.kt:151`、判定 `:210` |

⚠️ `version` 的字符校验只拒 `code < 0x20`（`SkinManifest.kt:210`），**`0x7F`(DEL) 会通过**；只有 `id` 那条同时拒了 `0x7F`（`:342`）。

`isSafeId` 的完整规则（`id` 会变成目录名，所以按「安全相对路径段」卡）：非空、`≤ 64`、不等于 `.`/`..`、不以 `.` 开头、不含 `/` `\`、不含控制字符（ASCII 控制码与 DEL）、第二个字符不能是 `:`、不等于内置目录名 `ConfigPaths.BUILTIN_DIR`。`SkinManifest.kt:338-349`。

### 2.3 `SkinZip.Limits` 的硬上限（`SkinZip.kt:32-47`）

| 常量名 | 代码里的值 | 折算 | 单位 | 判定位置 | 超限行为 |
|---|---|---|---|---|---|
| `maxZipBytes` | `512L * 1024 * 1024` | 536870912 = **512MB** | 字节 | `SkinZip.kt:79-81` | **拒收**：`SkinError.ENTRY_TOO_LARGE`，文案 `包体 ${mb(zipBytes)} 超过 ${mb(limits.maxZipBytes)}` |
| `maxEntries` | `32 * 1024` | **32768** | 条（**目录条目也计数**） | `SkinZip.kt:111-113` | **拒收**：`SkinError.TOO_MANY_ENTRIES`，文案 `超过 ${limits.maxEntries} 个条目` |
| `maxEntryBytes` | `32L * 1024 * 1024` | 33554432 = **32MB** | 字节 | `SkinZip.kt:126-131`（总检 `inspect`）+ `:213-218`（落盘 `copyEntry` 边写边数） | **拒收**：`SkinError.ENTRY_TOO_LARGE` |
| `maxExpandedBytes` | `400L * 1024 * 1024` | 419430400 = **400MB** | 字节（解压后累计） | `SkinZip.kt:132-138` | **拒收**：`SkinError.EXPANDED_TOO_LARGE`，文案 `解压后已超 ${mb(limits.maxExpandedBytes)}` |
| `maxRatio` | `120` | 120 | 倍 | `SkinZip.kt:153-161`（**仅当解压总量 > `ratioFloorBytes` 时才判**） | **拒收**：`SkinError.EXPANDED_TOO_LARGE`，文案 `压缩比 ${ratio}x 超过 ${limits.maxRatio}x（疑似 Zip Bomb）` |
| `ratioFloorBytes` | `16L * 1024 * 1024` | 16777216 = **16MB** | 字节 | `SkinZip.kt:153` | 不是上限，是「开始算压缩比」的门槛 |
| `maxManifestBytes` | `256L * 1024` | 262144 = **256KB** | 字节 | `SkinZip.kt:175-177` + `:259-281`（`readEntryCapped` 边读边数） | **拒收**：`SkinError.ENTRY_TOO_LARGE` |

要点：

- 四个被点名的数（512MB / 32768 / 32MB / 400MB）**名字、数值、单位全部核实一致**，且**四个都是「拒收」，没有一个是截断**。
- `maxEntries` 的判定是 `entries.size >= limits.maxEntries` ⇒ 恰好 32768 条放行，再多一条即被拒；统计口径**含目录条目**（`SkinZip.kt:111` 在前、`:145` 把目录也加入 `entries`）。
- `mb()` 的除数写死 `1024 * 1024`（`SkinZip.kt:295`）⇒ 文案里的「512MB」实际是 512 **MiB**（536870912 字节），「400MB」是 400 MiB（419430400 字节），「256KB」是 262144 字节。
- ⚠️ 因为是整除，**256KB 的 manifest 上限在提示里会显示成 `0MB`**：`manifest.json 是 0MB，上限 0MB`。用户看不出到底超了多少，排查时不要被这句误导。
- 另外三个「做包时会撞上」的上限**不在 `SkinZip.Limits` 里**，容易被漏（真源在别处）：
  | 常量 | 值 | 管什么 | 代码位置 |
  |---|---|---|---|
  | `SKIN_CACHE_LIMIT_BYTES` | `1 GiB` | 从系统文件选择器搬运一份包到缓存的上限（**早于** 512MB 那道闸，先用完就报空间不足） | 搜 `SKIN_CACHE_LIMIT_BYTES` 的定义处 |
  | `SpaceBudget.UNPACK_RATIO` | `1.5` | 解压前按「包体 × 1.5」预估所需空间，装之前先做磁盘预检 | `SpaceBudget` 定义处 |
  | `AssetLayout.MAX_PATH_LENGTH` / `MAX_SEGMENT_LENGTH` | `200` / `96` | 包内相对路径总长 / 单段长度 | `AssetLayout` 定义处 |
- 所有闸都在**不解压**的 `inspect()` 里先跑一遍（`SkinZip.kt:75-165`，只读 central directory）。

### 2.4 超限行为总览：拒收 还是 截断

| 检查对象 | 行为 | 代码位置 |
|---|---|---|
| ZIP 包体 / 条目数 / 单条大小 / 解压总量 / 压缩比 / manifest 大小 | **拒收整包**（`SkinResult.Fail`） | `SkinZip.kt:79`、`:111`、`:126`、`:133`、`:155`、`:175` |
| `phrases` 超上限 | **拒收整包** | `SkinPhrases.kt:106-128` → `SkinManifest.kt:255-257` |
| `phrases` 里的未知状态名 | 只警告（写进 `phraseWarnings`），不拒包 | `SkinPhrases.kt:94-97` |
| 扩展名白名单 `webp/png/jpg/jpeg/json/txt`；黑名单 `bin/onnx/apk/dex/so/jar/zip`、音频/字体/网页/脚本等 | 白名单外或不认识 → **拒收整包**；命中黑名单 → **拒收整包** | `SkinZip.kt:117-124`、`:304`、`:311-316` |

⚠️ **白名单允许的 `png/jpg/jpeg` 实际上不能当帧用**：帧枚举只取 `.webp`（`SkinCatalog.kt:460`、`SkinIntegrity.kt:68`）⇒ 用 PNG 当帧的包会「装得上、但切过去是空白/没动作」。做帧请一律用 `.webp`。
| 同名条目出现两次 | **拒收整包**（`ENTRY_DUPLICATE`） | `SkinZip.kt:108-110` |

## 3. 台词上限（`SkinPhrases` + `PhraseBook`）

### 3.1 四个常量

| 常量名 | 代码里的值 | 折算 | 单位 | 判定位置 | 超限行为 |
|---|---|---|---|---|---|
| `MAX_LINES_PER_STATE` | `40` | **40 条/状态** | 条 | `SkinPhrases.kt:113-117` | **拒收整包** |
| `MAX_LINE_LENGTH` | `com.bigfish.dshpet.PhraseBook.MAX_LENGTH` → `120` | **120 字符/条** | 字符（`String.length`，UTF-16 码元，`trim()` 之后） | `SkinPhrases.kt:106-110`；常量真源 `PhraseBook.kt:14` | **拒收整包** |
| `MAX_LINES_TOTAL` | `200` | **200 条合计** | 条（所有状态累加） | `SkinPhrases.kt:123-125` | **拒收整包** |
| `MAX_TOTAL_BYTES` | `16 * 1024` | 16384 = **16KB** | 字节（UTF-8） | `SkinPhrases.kt:126-128` | **拒收整包** |

常量定义：`SkinPhrases.kt:44-47`（`MAX_LINES_PER_STATE = 40`、`MAX_LINES_TOTAL = 200`、`MAX_LINE_LENGTH = PhraseBook.MAX_LENGTH`、`MAX_TOTAL_BYTES = 16 * 1024`）。

### 3.2 判定顺序与超限行为

1. `phrases` 不是对象 → 失败，文案原文 `phrases 必须是对象（{"idle": ["…"]}）`。`SkinPhrases.kt:85-86`。
2. 每个状态的值必须是字符串数组 → 否则失败，文案原文 `phrases.$key 必须是字符串数组`。`:98-99`。
3. 数组里每一项必须是字符串 → 否则失败，文案原文 `phrases.$key[$index] 不是字符串`。`:102-103`。
4. 每条先 `trim()`，**空串直接跳过**；然后判单条长度（`> 120` 即失败），文案原文 `phrases.$key[$index] 长 ${trimmed.length} 字，超过上限 $MAX_LINE_LENGTH`。`SkinPhrases.kt:104-110`。
5. 同状态内**先去重再计数**（`trimmed !in cleaned`），`> 40` 即失败，文案原文 `phrases.$key 有 ${cleaned.size} 条，超过每个状态 $MAX_LINES_PER_STATE 条的上限`。`:111-117`。
6. 全部状态算完后判合计条数（`> 200` 失败，文案 `台词共 $totalLines 条，超过全包 $MAX_LINES_TOTAL 条的上限`，`:119`、`:123-125`）和合计字节（`> 16384` 失败，文案 `台词共 $totalBytes 字节，超过全包 $MAX_TOTAL_BYTES 字节的上限`，`:120`、`:126-128`）。

**超限行为**：以上任何一条都是 `SkinPhrases.Result.Fail`，被 `SkinManifest.fromObject` 包成 `SkinResult.Fail(SkinError.MANIFEST_INVALID, "phrases：<原因>")` ⇒ **整包拒收，不是截断、不是丢弃**。`SkinPhrases.kt:40`（KDoc 明写）、`SkinManifest.kt:253-257`。唯一的「不拒包」是**未知状态名**：只加一条警告。`SkinPhrases.kt:94-97`。

### 3.3 能写台词的状态键（`PhraseState`）

`SkinPhrases.ALLOWED = PhraseState.settingsOrder`（`SkinPhrases.kt:50`），实际就是 `PhraseState.kt:72-73` 列出的这一串，共 **10** 个：

`idle` / `walk` / `eat` / `angry` / `ramble` / `menu` / `weather` / `companion` / `drag` / `click`

键名真源：`PhraseState.kt:22-67`（`IDLE`, `WALK`, `EAT`, `ANGRY`, `RAMBLE`, `MENU`, `WEATHER`, `APP`, `UNLOCK`, `COMPANION`, `CLICK`, `DRAG`）。`app` 与 `unlock` 不在 `settingsOrder` 里 ⇒ 写这两个键会被判「这个状态下不能写台词」并忽略。`SkinPhrases.kt:152-157`。

常见写错名（只提示、**不做别名映射**）：`anger`→`angry`、`move`→`walk`、`family`→`companion`、`eat1`→`eat`、`angry1`→`angry`。`SkinPhrases.kt:57-63`。

## 4. 插件包（`PluginManifest`）

### 4.1 `schema`：严格等值

| 项 | 事实 | 代码位置 |
|---|---|---|
| 宿主认识的版本 | `SCHEMA = 1`（常量） | `PluginManifest.kt:68` |
| 读法 | `root.intField("schema", 0)` —— **缺省用兜底值，必被拒** | `PluginManifest.kt:83`、`Json.kt:226-227` |
| 判定 | `if (schema != SCHEMA)` ⇒ `PluginError.BAD_SCHEMA` | `PluginManifest.kt:84-89` |
| 文案原文 | `插件格式版本不支持：它写的是 $schema，当前应用只认 $SCHEMA` | `PluginManifest.kt:87` |
| 严格程度 | 没有别名、没有字符串兼容（`intField` 只吃 JSON 数字，写字符串 `"1"` 会拿到缺省值而被拒） | `Json.kt:226-227` |

注意与形象包相反：形象包缺 `schema` 视为 `1` 直接通过（`SkinManifest.kt:190-193`），插件缺 `schema` 视为缺省值直接拒收。

### 4.2 `permissions`：语法与 `NETWORK:host`

- 字段是字符串数组，读入用 `root.stringList("permissions")`；**数组里非字符串或纯空白的项被静默丢弃**（不是报错）。`PluginManifest.kt:154`、`:163`、`:209-212`。
- 每一项都要过 `Permission.canonicalId(raw)`（唯一真源），归一化规则：
  - 简单权限：`of(rawId)` = 用 `rawId.trim().uppercase()` 与枚举 `id` 精确相等匹配，命中返回**大写 id**；
  - 网络权限：`NetworkPermission.hostOf(raw)` 命中则返回 `NETWORK:` + `host.trim().lowercase()`；
  - 都不命中 → 返回 `null`。`Permission.kt:69`、`:92-96`、`:118`、`:121-126`。
- `null` ⇒ **拒收整包**，`PluginError.UNKNOWN_PERMISSION`，文案原文 `这个插件要的权限当前版本没有定义：$raw`。`PluginManifest.kt:164-168`。
- 去重保序：`if (id !in perms) perms += id`。`PluginManifest.kt:169`。
- 宿主定义的简单权限只有六个：`NETWORK`、`SPEECH`、`SOUND`、`ANIMATION`、`NOTIFY`、`FILES`。`Permission.kt:37-64`。
- 单独写 `NETWORK`（不带 host）**也会被接受**并存成 `NETWORK`，但它只表示「网络这一类」，**不代表任何域名已被授权**——判断能不能访问某个域名一律走 `NETWORK:<host>`。`Permission.kt:31-37`、`:69`、`:92-93`。

`NETWORK:<host>` 的完整规则（`Permission.kt:114-140`）：

| 规则 | 值 / 实现 | 代码位置 |
|---|---|---|
| 前缀 | `PREFIX = "NETWORK:"`，匹配时 `ignoreCase = true` | `Permission.kt:115`、`:123` |
| 长度 | 非空、`≤ 253` 字符 | `Permission.kt:133` |
| 允许字符 | 代码是 `it.isLetterOrDigit() \|\| '.' \|\| '-' \|\| '_'`（KDoc 写的是 `a-z0-9.-_`） | `Permission.kt:134`、注释 `:111` |
| 必须含点 | `if (!host.contains('.')) return false` | `Permission.kt:136` |
| 首尾 | 不能以 `.` 或 `-` 开头/结尾 | `Permission.kt:137` |
| 分段 | 每段非空且 `≤ 63` 字符 | `Permission.kt:138` |
| 不支持 | 通配符 `*`；`/`、`:`、`@` 一律因字符集被拒 | 注释 `:111-112` |
| 落库形式 | `idOf(host) = "NETWORK:" + host.trim().lowercase()` | `Permission.kt:118` |

### 4.3 `reasons`：权限用途说明

| 规则 | 事实 | 代码位置 |
|---|---|---|
| 形状 | JSON 对象（`权限 id → 字符串`），可选 | `PluginManifest.kt:33`、`:153` |
| 收谁 | **只收「本包确实申请了、且能被规范化」的权限 id**；给未申请的权限写理由会被丢掉 | `PluginManifest.kt:152-160` |
| key 形式 | 必须写**规范化后的 id**（`READ_BALANCE` 这类大写简单权限，或 `NETWORK:<小写域名>`）——代码用规范化 id 去对象里**精确取键**，写成别的形式就取不到 | `PluginManifest.kt:157-158` |
| 值处理 | `trim()`；空的忽略；超过 **200** 字符 **截断**（`take(200)`，不拒收） | `PluginManifest.kt:158-159` |
| 不写会怎样 | 不算错、不拒装；详情页显示「作者没有说明用途」 | `PluginManifest.kt:29-33`（KDoc） |

### 4.4 `settings`：四种类型与字段

四种类型（JSON 里写小写，`SettingType`）：`text` / `secret` / `switch` / `choice`。`PluginSettingsSpec.kt:14-24`。

`SettingSpec` 的字段（JSON 键与 Kotlin 字段同名，`toJson` 写回这七项）：`key`、`type`、`label`、`hint`、`default`、`options`、`required`。`PluginSettingsSpec.kt:40-66`。

| 字段 | 类型 | 必填 | 限制 / 语义 | 代码位置 |
|---|---|---|---|---|
| `key` | String | **必填** | 正则 `^[a-z][A-Za-z0-9_]{0,31}$`，**≤ 32 字符**，插件内唯一 | 定义 `:42`、常量 `:91`、正则 `:115`、判定 `:138-142` |
| `type` | 字符串（小写） | **必填** | 只认 `text` / `secret` / `switch` / `choice` | `:43`、判定 `:144-149` |
| `label` | String | **必填** | 非空且 **≤ 40 字符** | `:45`、判定 `:151-155` |
| `hint` | String? | 可选 | 副行说明，**≤ 120 字符**，空串视同没写 | `:47`、判定 `:157-160` |
| `default` | String? | 可选 | **一律字符串**（开关写 `"true"`/`"false"`）；**≤ 256 字符**；`switch` 只收 `"true"`/`"false"`；`choice` 必须 ∈ `options` | `:49`、判定 `:176-190` |
| `options` | List<String> | 仅 `choice` | 候选数 **2..12**，单个候选 **≤ 40 字符**，不许重复；非 `choice` 写了就报错 | `:51`、判定 `:162-174` |
| `required` | Boolean | 可选 | 缺省 `false`；只影响界面提示「还没填」，**不拦插件启用** | `:53`、`:199`、`:224` |

上限常量（`PluginSettingsSpec.kt:85-112`，注释明写「界面、解析、保存三处都读这里的常量」）：

| 常量名 | 值 | 含义 | 判定位置 |
|---|---|---|---|
| `MAX_ITEMS` | `12` | 每个插件最多 **12** 个设置项 | `:128-130` |
| `MAX_KEY_LEN` | `32` | `key` 长度上限（字符） | `:91`、`:139-141` |
| `MAX_LABEL_LEN` | `40` | 标题上限（字符） | `:153-155` |
| `MAX_HINT_LEN` | `120` | 副行说明上限（字符） | `:158-160` |
| `MAX_OPTIONS` | `12` | `choice` 候选数上限；下限是硬编码的 `2` | `:165-167`、下限 `:164` |
| `MAX_OPTION_LEN` | `40` | 单个候选值上限（字符） | `:168-170` |
| `MAX_DEFAULT_LEN` | `256` | 作者写的默认值上限（字符） | `:178-180` |
| `MAX_VALUE_LEN` | `2048` | **用户填**的单个值上限（字符），超了拒绝、不截断 | `:215-217` |
| `MAX_FILE_BYTES` | `32 * 1024` = 32768（32KB） | 单个插件的设置**文件**大小上限（字节） | 定义 `:112`；读取超限 → 返回空表 `PluginSettingsStore.kt:56`；写入超限 → 拒绝，文案 `设置太大：单个插件最多 ${PluginSettingsSpec.MAX_FILE_BYTES / 1024} KB` `PluginSettingsStore.kt:81-82` |

`settings` 校验失败是 **`PluginError.BAD_SETTINGS`，整包拒收**（不静默跳过），错误前缀原文 `插件的设置项写得不对：`。`PluginManifest.kt:173-176`、`PluginSettingsSpec.kt:228-229`。

### 4.5 其余字段约束

| 字段 | 约束 | 代码位置 |
|---|---|---|
| `id` | 长度 **3..96**，首字符必须是字母，只允许字母/数字/`.`/`_`/`-`；不合法 → `BAD_ID` | `PluginManifest.kt:91-97`、`:198-200` |
| `name` | 必填、trim 后非空 | `:99-100` |
| `version` | 必填、trim 后非空；**代码中没有长度上限**（与形象包的 32 字符不同） | `:102-103` |
| `versionCode` | 必须是正整数（不写就等于没声明，按非法处理），升级判断只认它 | `:105-111` |
| `minHostVersion` | 必须是正整数；若调用方传入了宿主版本码，且要求值大于它 → `HOST_TOO_OLD` | `:121-133` |
| `entryClass` | 长度 **3..200**，必须含 `.`，不含 `/`、空格、`$`，每段非空且只含字母数字下划线 | `:113-119`、`:203-206` |
| `capabilities` | 至少要有一个，且每项必须是宿主认识的能力；否则 `NO_CAPABILITY` / `UNKNOWN_CAPABILITY` | `:135-147` |
| `author` / `description` | 可选，缺省空串 | `:185-186` |

### 4.6 「12/32/40/120/2..12/2048/32KB」逐个归属

| 你给的数字 | 归属 | 判定依据 | 代码位置 |
|---|---|---|---|
| `12` | `MAX_ITEMS`：每个插件最多 12 个设置项 | 判定是 `array.items.size > MAX_ITEMS`，文案里直接引用 `$MAX_ITEMS` | `PluginSettingsSpec.kt:88`、`:128-130` |
| `32` | `MAX_KEY_LEN`：`key` 长度上限 32 字符 | 正则 `{0,31}` + 首字符 1 个 ⇒ 总长上限正好 32；超限文案引用 `$MAX_KEY_LEN` | `PluginSettingsSpec.kt:91`、`:115`、`:139-141` |
| `40` | **两个常量同值**：`MAX_LABEL_LEN`（标题 40 字符）与 `MAX_OPTION_LEN`（单个候选 40 字符） | 两处判定都直接引用各自常量；单看「40」无法区分，按语义才区分 | `:94`、`:153-155`；`:103`、`:168-170` |
| `120` | `MAX_HINT_LEN`：`hint` 副行说明 120 字符 | 超限文案引用 `$MAX_HINT_LEN` | `:97`、`:158-160` |
| `2..12` | `choice` 的候选个数：下限硬编码 `2`，上限 `MAX_OPTIONS = 12` | 下限文案「至少要 2 个候选值」；上限用 `MAX_OPTIONS` | `:164`、`:165-167`、`:100` |
| `2048` | `MAX_VALUE_LEN`：**用户填**的单个设置值 2048 字符 | 判定在 `checkValue`，文案引用 `$MAX_VALUE_LEN` | `:109`、`:215-217` |
| `32KB` | `MAX_FILE_BYTES = 32 * 1024 = 32768` 字节：单个插件设置**文件**大小 | 与 2048 不同层：2048 是单个值的字符数，32768 是整个设置文件的字节数 | `:112`、`PluginSettingsStore.kt:56`、`:81-82` |

## 5. 音色包结构（`TtsModelStore` / `VitsZhEngine`）

### 5.1 目录布局

`TtsModelStore.DIR = "tts_models"`，根目录是 `filesDir/tts_models`（`TtsModelStore.kt:39`、`:135`）。一个子目录 = 一个已装模型，目录名即模型 id。`TtsModelStore.kt:137-149`。

```
filesDir/
├── tts_models/                        ← TtsModelStore.DIR（TtsModelStore.kt:39）
│   └── <modelId>/                     ← 一个目录一个模型；目录名就是 voiceId
│       ├── manifest.json              ← 四图包必需（MANIFEST）
│       ├── dfy_t2s_encoder.onnx       ← 四图之一
│       ├── dfy_t2s_fsdec.onnx         ← 四图之一
│       ├── dfy_t2s_sdec.onnx          ← 四图之一
│       ├── dfy_vits.onnx              ← 四图之一
│       ├── cpu_enc.bin                ← 三段权重（WEIGHT_FILES）
│       ├── gpt_shared.bin
│       ├── vits_weights.bin
│       │   └─ 或旧的单个 shared_weights.bin（SHARED，两者取其一）
│       ├── ssl.onnx                   ← 四图包：落盘判据不含它，合成判据含它
│       └── reference.wav              ← 同上
└── builtin_voice/                     ← VitsZhEngine 内置音色释放目录（DIR）
    ├── model.onnx
    ├── lexicon.txt
    ├── tokens.txt
    └── version.txt                    ← 释放版本戳，内容是 ASSET_VERSION
```

### 5.2 `TtsModelStore.check()` 实际识别的三种布局（按判定顺序）

| 顺序 | 触发条件 | 必需文件 | 缺失时 `missing` 列什么 | 代码位置 |
|---|---|---|---|---|
| ① **VITS 音色包** | 目录里有 `model.onnx` | `model.onnx` + `lexicon.txt` + `tokens.txt` | 只列 `lexicon.txt` / `tokens.txt`（`model.onnx` 是触发条件，不可能缺） | `TtsModelStore.kt:154-161` |
| ② **单体包** | 目录里有 `vocals_e20_s400_v2Pro.onnx`（同时有三图则按混合模式算） | `vocals_e20_s400_v2Pro.onnx` + `reference.wav` | `reference.wav`；若同时有三图，额外要求 `cpu_enc.bin` / `gpt_shared.bin` / `ssl.onnx` | `TtsModelStore.kt:162-175` |
| ③ **四图通用包** | 以上都不成立 | `manifest.json` + 四张 onnx + 权重（三段 `WEIGHT_FILES` 或旧 `shared_weights.bin`） | 缺谁列谁，权重缺时列 `cpu_enc.bin / gpt_shared.bin / vits_weights.bin` 整串 | `TtsModelStore.kt:176-183` |

**重要区分（两者判据不同）**：`TtsModelStore.check()` 的四图分支**不要求** `ssl.onnx` 和 `reference.wav`（`TtsModelStore.kt:176-183`），而合成管线的 `TtsPipeline.missingFiles()` 四图分支**要求** `ssl.onnx`、`reference.wav`、`manifest.json`（`TtsPipeline.kt:242-248`）⇒ 会出现「列表显示已就绪、合成时缺 ssl.onnx」。

`TtsPipeline` 侧的三套落盘判据（`TtsPipeline.kt:224-249`）：单体 = 单图 + `reference.wav`；混合 = GPT 三图 + `cpu_enc.bin`/`gpt_shared.bin` + 单图 + `ssl.onnx` + `reference.wav`；四图 = 四图 + 权重 + `ssl.onnx` + `reference.wav` + `manifest.json`。参考音频的转写 `reference.txt` 可选（缺了不报错，只是退回归档行为）。`TtsPipeline.kt:146-154`、`:716-723`。

### 5.3 代码里真实存在的文件名常量

| 常量 | 值 | 代码位置 |
|---|---|---|
| `TtsModelStore.DIR` | `"tts_models"` | `TtsModelStore.kt:39` |
| `TtsModelStore.REQUIRED_GRAPHS` | `dfy_t2s_encoder.onnx`、`dfy_t2s_fsdec.onnx`、`dfy_t2s_sdec.onnx`、`dfy_vits.onnx` | `TtsModelStore.kt:42-47` |
| `TtsModelStore.MANIFEST` | `"manifest.json"` | `TtsModelStore.kt:49` |
| `TtsModelStore.SHARED` | `"shared_weights.bin"` | `TtsModelStore.kt:50` |
| `TtsModelStore.WEIGHT_FILES` | `cpu_enc.bin`、`gpt_shared.bin`、`vits_weights.bin` | `TtsModelStore.kt:59` |
| `TtsModelStore.SINGLE_GRAPH` | `"vocals_e20_s400_v2Pro.onnx"` | `TtsModelStore.kt:84` |
| `TtsModelStore.VITS_MODEL` | `"model.onnx"` | `TtsModelStore.kt:92` |
| `TtsModelStore.VITS_LEXICON` | `"lexicon.txt"` | `TtsModelStore.kt:93` |
| `TtsModelStore.VITS_TOKENS` | `"tokens.txt"` | `TtsModelStore.kt:94` |
| `TtsModelStore.ASSET_DIR` | `"tts_models"`（assets 里的内置包目录） | `TtsModelStore.kt:218` |
| `TtsPipeline.REFERENCE` | `"reference.wav"` | `TtsPipeline.kt:144` |
| `TtsPipeline.REFERENCE_TEXT` | `"reference.txt"` | `TtsPipeline.kt:154` |
| `TtsPipeline.SSL` | `"ssl.onnx"` | `TtsPipeline.kt:195` |
| `TtsPipeline.BERT` / `BERT_VOCAB` | `"bert.onnx"` / `"bert_vocab.json"`（可选） | `TtsPipeline.kt:198-199` |
| `TtsPipeline.SV` | `"sv.onnx"`（可选，说话人嵌入） | `TtsPipeline.kt:208` |
| `VitsZhEngine.DIR` | `"builtin_voice"`（私有常量） | `VitsZhEngine.kt:254` |

导入时**只有这些扩展名会被落盘**：`.onnx` / `.bin` / `.json` / `.txt` / `.wav`。`TtsModelStore.kt:74-76`、`TtsImportGuard.kt:55-60`。

### 5.4 `VitsZhEngine` 实际读的文件

`tryInit` 里硬编码三个文件名（**不是**读常量，是字面量）：`tokens.txt`、`lexicon.txt`、`model.onnx`。`VitsZhEngine.kt:339-351`。

- 外部包路径：`getFrom(context, dir)` 直接用调用方给的目录（即 `filesDir/tts_models/<id>`）。
- 内置路径：`releaseAssets()` 把 APK 的 `assets/vits/` 整个复制到 `filesDir/builtin_voice/`，并写 `version.txt` 当版本戳（`ASSET_VERSION`）。`VitsZhEngine.kt:281`、`:357-384`、`:257`。
- 「已释放且够新」的判据（`VitsZhEngine.kt:359-365`）：`version.txt` 内容 == `ASSET_VERSION`，且 `model.onnx` 长度 > `1_000_000`、`lexicon.txt` 长度 > `100_000`、`tokens.txt` 长度 > `100`。
- 采样率写死 `8_000`；输出 WAV（单声道）。`VitsZhEngine.kt:42`、`:72-73`、`:212-232`。

### 5.5 缺失时的错误文案（原文抄录）

| 场景 | 文案原文 | 代码位置 |
|---|---|---|
| zip 导入后找不到模型根 | `压缩包里找不到语音模型（manifest.json 或 model.onnx）` | `TtsModelStore.kt:432` |
| 内置包解压后找不到模型根 | `内置包里找不到语音模型（manifest.json 或 model.onnx）` | `TtsModelStore.kt:256` |
| 装完仍不完整（导入失败原因） | `模型不完整：` + `missing.joinToString("、")` | `TtsModelStore.kt:513` |
| 列表项「缺文件」（**代码里有、界面用不到**） | `TtsModelStore.TtsModel.describe()` 的 `else` 分支是 `缺文件：` + `missing.joinToString("、")`；但 `TtsModelSection` 在 `!complete` 时渲染的是**固定文案** `文件不完整，请重新导入`（`TtsModelSection.kt:230-235`），`describe()` 从未进 UI ⇒ 用户看不到「缺哪个文件」，只能看 logcat / `:tts` status | `TtsModelStore.kt:120-125`；UI `TtsModelSection.kt:230-235`、`res/values/strings.xml:483` |
| 增补包找不到可并的单体模型 | `还没有大肥鱼单体模型：请先点「解压并启用」内置音色` | `TtsModelStore.kt:336` |
| 磁盘空间预检不过 | `空间不足：需要 ${need / 1024 / 1024}MB，可用 ${free / 1024 / 1024}MB` | `TtsModelStore.kt:412-414` |
| 单条目超限（zip / 目录树） | `条目过大：${entry.name}` / `条目过大：$name` | `TtsModelStore.kt:293`、`:477` |
| 整包超限（zip / 目录树） | `整包过大：超过 ${MAX_TOTAL_BYTES / 1024 / 1024}MB`（实际显示「整包过大：超过 2048MB」） | `TtsModelStore.kt:294`、`:478` |
| 就绪文案（正面） | `已就绪·VITS 音色包（${bytes / 1024 / 1024} MB）` / `已就绪·单体包（… MB）` / `已就绪（… MB）` | `TtsModelStore.kt:120-125` |
| 管线未就绪 | `pipeline 未就绪：` + `lastError` 或 `缺 ` + `missingFiles().joinToString("、")` | `TtsPipeline.kt:251-255` |
| 引擎层：内置音色初始化失败 | **引擎层没有用户可见文案**：`tryInit` 失败返回 `null`，只 `Log.w`（`lexicon/tokens empty after release`、`init threw: …`） | `VitsZhEngine.kt:337-354` |
| UI 层（用户实际看到的原文） | `文件不完整，请重新导入` / `导入失败：%1$s` / `未安装（现在用的是极简内置音色）` / `当前兜底：内置中文音色（8kHz，随 APK 自带，删掉外部包也能说话）` | `res/values/strings.xml:483`、`:493`、`:497`、`:498`（英文对照在 `res/values-en/strings.xml`） |

### 5.6 音色包导入管线的其他上限

| 常量 | 值 | 单位 | 行为 | 代码位置 |
|---|---|---|---|---|
| `TtsModelStore.MAX_ENTRY_BYTES` | `600L * 1024 * 1024` = 629145600 = **600MB** | 字节（单条目） | 抛异常 → 导入失败、staging 删掉 | `TtsModelStore.kt:68`、`:293`、`:477` |
| `TtsModelStore.MAX_TOTAL_BYTES` | `2048L * 1024 * 1024` = 2147483648 = **2048MB**（2GB） | 字节（整包累计） | 同上 | `TtsModelStore.kt:71`、`:294`、`:478` |
| `TtsImportGuard.MIN_FREE_BYTES` | `1600L * 1024 * 1024` = 1677721600 = **1600MB** | 字节（可用空间下限） | 空间不足直接拒绝导入 | `TtsImportGuard.kt:18`、`:33-37` |
| `TtsImportGuard.FALLBACK_PACKAGE_BYTES` | `1000L * 1024 * 1024` = 1048576000 = **1000MB** | 字节（拿不到包大小时的估值） | 用于空间预检与进度估算 | `TtsImportGuard.kt:21`、`:34`、`:67` |
| `INFLATE_FACTOR_NUM / DEN` | `16 / 10` = 1.6 | 倍（解压膨胀系数） | 需求空间 = max(包 × 1.6, 1600MB) | `TtsImportGuard.kt:24-25`、`:35-36` |
| `TtsImportGuard.PER_ENTRY_LIMIT` | `600L * 1024 * 1024` = 600MB | 字节 | 定义存在，但**代码中没有任何调用点**（实际生效的是 `TtsModelStore.MAX_ENTRY_BYTES`） | `TtsImportGuard.kt:15` |
| `findModelRoot` 深度 | `maxDepth(3)` | 层 | 模型根必须在这个深度内（外层套目录可以） | `TtsModelStore.kt:524-532` |
| `displayNameOf` 的名字正则 | `"name"\s*:\s*"([^"]{1,60})"` | 字符（1..60） | 匹配不到就回落目录名 | `TtsModelStore.kt:197-207` |

## 6. 交叉核对表

### 6.1 全部数字（本文档正文出现的阿拉伯数字都在此表）

口径说明：

- 「MB」= 代码里的 `1024 * 1024` 字节（即 MiB），「KB」= `1024` 字节；单位列逐项标清 字节 / MB / 条 / 字符 / 倍 / 层 / Hz。
- 下表覆盖本文档正文里所有**上限 / 阈值 / 计数**类数字。
- 下列五类数字不单列：`文件:行号` 里的行号、章节序号、文件名与编码格式名里的数字（`dfy_t2s_encoder.onnx`、`UTF-8`、`UTF-16`）、字符串格式化占位符（`%1$s` / `%1$d`）、抄自代码的表达式与正则片段（`{0,31}`、`16 * 1024`、`[358, 592, 308, 288]`、`0x20` / `0x7F`）。

| 数字 | 含义（哪个字段的哪个上限） | 单位 | 代码位置（定义 / 判定） | 超限行为 |
|---|---|---|---|---|
| `1` | 形象包 `SUPPORTED_SCHEMA` | — | `SkinManifest.kt:148` / `:194` | 拒收（`SCHEMA_UNSUPPORTED`） |
| `64` | 形象包 `id` 长度上限 `MAX_ID_LENGTH` | 字符 | `SkinManifest.kt:150` / `:339` | 拒收 |
| `32` | 形象包 `version` 长度上限 `MAX_VERSION_LENGTH` | 字符 | `SkinManifest.kt:151` / `:210` | 拒收 |
| `512MB` | `SkinZip.Limits.maxZipBytes` = 536870912 | 字节 | `SkinZip.kt:34` / `:79` | 拒收 |
| `200MB` | `SkinZip.kt:31` KDoc 里写的**历史值**（现存代码中没有这个常量，实际是 512MB） | 字节 | `SkinZip.kt:31`（注释，非判定） | 仅注释口径，代码不生效 |
| `32768` | `SkinZip.Limits.maxEntries` = `32 * 1024`（含目录条目） | 条 | `SkinZip.kt:40` / `:111` | 拒收 |
| `32MB` | `SkinZip.Limits.maxEntryBytes` = 33554432 | 字节 | `SkinZip.kt:41` / `:126`、`:213` | 拒收 |
| `400MB` | `SkinZip.Limits.maxExpandedBytes` = 419430400 | 字节 | `SkinZip.kt:42` / `:133` | 拒收 |
| `120` | `SkinZip.Limits.maxRatio`（压缩比上限） | 倍 | `SkinZip.kt:44` / `:155` | 拒收（仅在解压 > 16MB 时判） |
| `16MB` | `SkinZip.Limits.ratioFloorBytes` = 16777216 | 字节 | `SkinZip.kt:45` / `:153` | 门槛，不是上限 |
| `256KB` | `SkinZip.Limits.maxManifestBytes` = 262144 | 字节 | `SkinZip.kt:46` / `:175`、`:275` | 拒收 |
| `40` | `SkinPhrases.MAX_LINES_PER_STATE`（每条状态） | 条 | `SkinPhrases.kt:44` / `:113` | 整包拒收 |
| `120` | `SkinPhrases.MAX_LINE_LENGTH` = `PhraseBook.MAX_LENGTH` | 字符 | `SkinPhrases.kt:46`、`PhraseBook.kt:14` / `SkinPhrases.kt:106` | 整包拒收 |
| `200` | `SkinPhrases.MAX_LINES_TOTAL`（全包合计） | 条 | `SkinPhrases.kt:45` / `:123` | 整包拒收 |
| `16384` | `SkinPhrases.MAX_TOTAL_BYTES` = `16 * 1024`（16KB） | 字节（UTF-8） | `SkinPhrases.kt:47` / `:126` | 整包拒收 |
| `10` | 可写台词的状态数（`PhraseState.settingsOrder` 项数） | 个 | `PhraseState.kt:72-73`、`SkinPhrases.kt:50` | 别的键只警告 |
| `1` | 插件 `SCHEMA` | — | `PluginManifest.kt:68` / `:84` | 拒收（`BAD_SCHEMA`） |
| `3..96` | 插件 `id` 长度 | 字符 | `PluginManifest.kt:199` | 拒收（`BAD_ID`） |
| `3..200` | 插件 `entryClass` 长度 | 字符 | `PluginManifest.kt:204` | 拒收（`BAD_ENTRY`） |
| `200` | `reasons` 值截断 `reason.take(200)` | 字符 | `PluginManifest.kt:159` | **截断**（不拒收） |
| `253` | `NETWORK:<host>` 的 host 长度上限 | 字符 | `Permission.kt:133` | host 非法 ⇒ 整个权限不认识 ⇒ 拒收 |
| `63` | host 单个分段长度上限 | 字符 | `Permission.kt:138` | 同上 |
| `12` | `PluginSettingsSpec.MAX_ITEMS`（每插件设置项数） | 个 | `PluginSettingsSpec.kt:88` / `:128` | 整包拒收（`BAD_SETTINGS`） |
| `32` | `PluginSettingsSpec.MAX_KEY_LEN`（`key` 长度，正则 `{0,31}`） | 字符 | `PluginSettingsSpec.kt:91`、`:115` / `:139` | 整包拒收 |
| `40` | `PluginSettingsSpec.MAX_LABEL_LEN`（`label` 标题） | 字符 | `PluginSettingsSpec.kt:94` / `:153` | 整包拒收 |
| `120` | `PluginSettingsSpec.MAX_HINT_LEN`（`hint` 说明） | 字符 | `PluginSettingsSpec.kt:97` / `:158` | 整包拒收 |
| `2..12` | `choice` 候选个数（下限 2、上限 `MAX_OPTIONS`） | 个 | `PluginSettingsSpec.kt:164`、`:100` / `:164-167` | 整包拒收 |
| `40` | `PluginSettingsSpec.MAX_OPTION_LEN`（单个候选值） | 字符 | `PluginSettingsSpec.kt:103` / `:168` | 整包拒收 |
| `256` | `PluginSettingsSpec.MAX_DEFAULT_LEN`（作者默认值） | 字符 | `PluginSettingsSpec.kt:106` / `:178` | 整包拒收 |
| `2048` | `PluginSettingsSpec.MAX_VALUE_LEN`（用户填的值） | 字符 | `PluginSettingsSpec.kt:109` / `:215` | 拒绝保存（不截断） |
| `32768` | `PluginSettingsSpec.MAX_FILE_BYTES` = `32 * 1024`（32KB，设置文件） | 字节 | `PluginSettingsSpec.kt:112`、`PluginSettingsStore.kt:56`、`:81` | 读：返回空表；写：拒绝 |
| `600MB` | `TtsModelStore.MAX_ENTRY_BYTES` = 629145600 | 字节（单条目） | `TtsModelStore.kt:68` / `:293`、`:477` | 导入失败 |
| `2048MB` | `TtsModelStore.MAX_TOTAL_BYTES` = 2147483648（2GB，整包累计） | 字节 | `TtsModelStore.kt:71` / `:294`、`:478` | 导入失败 |
| `1600MB` | `TtsImportGuard.MIN_FREE_BYTES` = 1677721600 | 字节（可用空间下限） | `TtsImportGuard.kt:18` / `:36` | 拒绝导入 |
| `1000MB` | `TtsImportGuard.FALLBACK_PACKAGE_BYTES` = 1048576000 | 字节（估值） | `TtsImportGuard.kt:21` / `:34`、`:67` | 用于估算，不拒绝 |
| `16 / 10`（1.6） | 解压膨胀系数 `INFLATE_FACTOR_NUM / INFLATE_FACTOR_DEN` | 倍 | `TtsImportGuard.kt:24-25` / `:35` | 需求空间 = max(包 × 1.6, 1600MB) |
| `3` | `findModelRoot` 的 `maxDepth(3)` | 层 | `TtsModelStore.kt:528` | 更深的目录不算模型根 |
| `1..60` | `TtsModelStore` 取显示名的正则 `{1,60}` | 字符 | `TtsModelStore.kt:202` | 匹配不到 ⇒ 回落目录名 |
| `1000000` | 内置音色「已释放」判据：`model.onnx` 长度 | 字节 | `VitsZhEngine.kt:362` | 不满足 ⇒ 删目录重铺 |
| `100000` | 同上：`lexicon.txt` 长度 | 字节 | `VitsZhEngine.kt:363` | 同上 |
| `100` | 同上：`tokens.txt` 长度 | 字节 | `VitsZhEngine.kt:364` | 同上 |
| `8000` | `VitsZhEngine` 采样率（8kHz） | Hz | `VitsZhEngine.kt:42` | 固定值，不可配置 |
| `1024` | 所有 MB/KB 文案的进制与除数（`mb()` 用 `1024 * 1024`；`TtsModelStore` 用 `/ 1024 / 1024`；`PluginSettingsStore` 用 `/ 1024`） | 倍 | `SkinZip.kt:295`、`TtsModelStore.kt:294`、`PluginSettingsStore.kt:82` | 决定「MB」实为 MiB |

### 6.2 与给定数字串对不上的地方（逐条核实结果）

1. **四个形象包上限全部对得上，但注释过期**：`512MB / 32768 / 32MB / 400MB` 四个数值、名字、单位、行为（四者皆「拒收」）与代码一致；但 `SkinZip.kt:31` 的 KDoc 仍写「默认值按形象包 ≤200MB」，与实际的 `maxZipBytes = 512MB`（dsh167 改的）不符 —— **200MB 是历史值，代码里已不存在**。
2. **512MB 与 400MB 组合后，512MB 几乎不可达**：包体上限 512MB、解压总量上限 400MB（`SkinZip.kt:34`、`:42`）。一个真正 512MB 的 zip 只有在内容几乎不可压缩、解压后仍小于 400MB 时才能通过；对普通 webp 帧包，实际生效的是 400MB 解压上限。做包时按 400MB 算才有意义。
3. **台词的四个数全对**（40 / 120 / 200 / 16384），但「字符」与「字节」是两个单位：120 是 `String.length`（UTF-16 码元，`SkinPhrases.kt:106`），16384 是 `toByteArray(UTF_8).size`（`:120`）—— 同一段中文台词，按字符算和按字节算结论不同。
4. **插件那串数字里的 `40` 是两处同值**：`MAX_LABEL_LEN = 40`（标题）与 `MAX_OPTION_LEN = 40`（候选值）。单写一个「40」无法定位字段。
5. **那串数字漏了三项**：`MAX_DEFAULT_LEN = 256`（作者默认值上限，`PluginSettingsSpec.kt:106`）、`reasons` 的 `take(200)` 截断（`PluginManifest.kt:159`）、`id` 3..96 与 `entryClass` 3..200（`PluginManifest.kt:199`、`:204`）。这三个都会让包被拒或被截，但不在「12/32/40/120/2..12/2048/32KB」里。
6. **`32` 与 `32KB` 不是一回事**：`32` 是 `key` 的字符长度上限；`32KB` 是 `MAX_FILE_BYTES = 32768` 字节的设置文件上限。二者层级不同（单字段 vs 整文件）。
7. **`200` 在代码里有三处、三种单位**：台词合计 **200 条**（`SkinPhrases.kt:45`）、`reasons` 值 **200 字符**截断（`PluginManifest.kt:159`）、`entryClass` **200 字符**上限（`PluginManifest.kt:204`）。
8. **`120` 在代码里也有三处**：形象包压缩比 **120 倍**（`SkinZip.kt:44`）、台词 **120 字符**（`SkinPhrases.kt:46`）、插件 `hint` **120 字符**（`PluginSettingsSpec.kt:97`）。
9. **`512MB / 32MB / 400MB / 256KB` 都是 `1024` 进制**（MiB），但文案统一印成「MB」/「KB」（`SkinZip.kt:295`）。严格说：512MB 在代码里等于 536870912 字节、即 512 MiB，不是按十进制（千进制）算出来的数。
10. **两套包的 `schema` 缺省行为相反**：形象包缺省视为 `1`（通过，`SkinManifest.kt:190-193`）；插件缺省落到 `intField` 的兜底值（拒收，`PluginManifest.kt:83-89`），且插件的 `intField` 只吃 JSON 数字（写字符串 `"1"` 也会被拒，`Json.kt:226-227`）。
11. **两套包的 `version` 规则不同**：形象包卡 32 字符（`SkinManifest.kt:210`）；插件 `version` **没有任何长度上限**（`PluginManifest.kt:102-103`）。
12. **`NETWORK:<host>` 的注释与实现不一致**：KDoc 写「只含 `a-z0-9.-_`」（`Permission.kt:111`），实现用 `it.isLetterOrDigit()`（Unicode 语义，`Permission.kt:134`）⇒ 非 ASCII 字母会通过校验；而 `*`、`/`、`:`、`@` 确实因不在字符集内被拒。
13. **音色包「必需文件」有两套判据**：`TtsModelStore.check()` 的四图分支只要 manifest + 四图 + 权重（`TtsModelStore.kt:176-183`），`TtsPipeline.missingFiles()` 还要求 `ssl.onnx` + `reference.wav`（`TtsPipeline.kt:242-248`）⇒ 「已就绪」不等于「能出声」。
14. **`TtsModelStore.kt:20-29` 的目录树注释把 `shared_weights.bin` 写成必需**，实现接受三段权重替代（`TtsModelStore.kt:180-181`）—— 注释与实现不一致。
15. **`TtsImportGuard.PER_ENTRY_LIMIT`（600MB）是死常量**：全代码只有定义（`TtsImportGuard.kt:15`），没有任何调用点；真正生效的是 `TtsModelStore.MAX_ENTRY_BYTES`（同为 600MB，`TtsModelStore.kt:68`）。两个同值常量并存，容易被误认为两个不同阈值。
16. **`maxEntries = 32768` 的语义是「允许 32768 条、再多一条即拒」**（判定用 `>=`，`SkinZip.kt:111`），且**目录条目也占名额**（`SkinZip.kt:145` 把目录也加入 `entries`）—— 做包时按「文件 + 目录」一起数。

---

## 7. 口径修正记录（2026-12-03，写三份制作文档时反查出来的）

本清单第一版有 **9 条**要改，写那三份文档时按代码复核后已就地改正（改在正文，不另开一份）。其中 **1–5 是「字段存在 ≠ 字段有效」**，**6–9 是同一轮顺带查出来的其它坑**（不是同一类问题，别当成一组）：

| # | 原写法 | 实际 |
|---|---|---|
| 1 | `integrity` = 区分「同版本不同内容」 | 包里声明的值**无读取点**；判重比的是安装器算的 zip SHA-256（`SkinInstaller.kt:131`、`:185`） |
| 2 | `no_clone` = 禁止分身 | 只解析 + 写回，**无读取点** ⇒ 无行为 |
| 3 | `facing` = 朝向 | 只进登记簿，渲染朝向由速度方向决定（`PetEngine.facingRight`） |
| 4 | `forms` = 只记数组项数 | 连写回都没有 ⇒ 等于完全不保留 |
| 5 | 白名单含 `png/jpg/jpeg` | 帧枚举只认 `.webp`（`SkinCatalog.kt:460`）⇒ PNG 帧「装得上、切不过去」 |
| 6 | — | 三个会撞上的上限不在 `SkinZip.Limits` 里：`SKIN_CACHE_LIMIT_BYTES` 1GiB、`SpaceBudget.UNPACK_RATIO` 1.5、`AssetLayout.MAX_PATH_LENGTH` 200 / `MAX_SEGMENT_LENGTH` 96 |
| 7 | — | `mb()` 整除 ⇒ 256KB manifest 超限提示显示「`0MB`」，会误导排查 |
| 8 | `version` 拒控制字符 | 只拒 `code < 0x20`，`0x7F`(DEL) 通过（只有 `id` 拒了 `0x7F`） |
| 9 | TTS 列表项文案 = 「缺文件：…」 | `describe()` 的 `缺文件：` 分支**从未进 UI**；界面固定显示「文件不完整，请重新导入」（`TtsModelSection.kt:230-235`） |

另外两条**同一轮查出、但属于别的批**的问题（记在这里，别在改文档时顺手修）：

| # | 事实 | 为什么要记 |
|---|---|---|
| 10 | **多 dex 有两条静默失败路径**：只放 `libs/classes2.dex` 时，`PluginHost` 只扫安装目录顶层（`PluginHost.kt:119-124`）⇒ 报 `LOAD_FAILED`「插件包里没有代码（缺 classes.dex）」；**根目录有 `classes.dex` + `libs/classes2.dex` 时只加载第一个，第二个静默丢失** ⇒ 运行时 `NoClassDefFoundError` 且日志干净。而 `PluginArchive` 的 KDoc 与旧 SPEC 都承诺支持 `libs/classes2.dex`（`PluginHost.kt:141` 的注释自己写着「spec 承诺了，实现必须跟上，否则文档骗人」） | 第二种形态更坏；决定是**加载侧改递归**（并入发布前准备批），**不是**把文档改成"不支持多 dex" |
| 11 | **`onLoad` 期间通道恒 `Denied`** 是 199 及以前的行为（`PluginHost.enable()` 先 `onLoad` 后置 enabled）。三份插件文档里的相关警告都带了「199 版及以前」的限定 | 修 `enable()` 顺序的那批必须**同步改文档里的这几处**，否则警告会反过来把作者挡在门外 |

以后改这三份制作文档或改代码时，若发现本清单与代码再不一致，按本节格式追加一条，不要静默改数字。

---

## 8. 相关文档

- 形象与动作包：[`MAKER-CHARACTER-PACK.md`](MAKER-CHARACTER-PACK.md)（人版）/ [`MAKER-CHARACTER-PACK.AI.md`](MAKER-CHARACTER-PACK.AI.md)（AI 版）
- 插件：[`MAKER-PLUGIN.md`](MAKER-PLUGIN.md)（人版）/ [`MAKER-PLUGIN.AI.md`](MAKER-PLUGIN.AI.md)（AI 版）；可运行的现成工程在 `samples/balance-plugin/`
- 音色包：[`MAKER-VOICE-PACK.md`](MAKER-VOICE-PACK.md)（人版）/ [`MAKER-VOICE-PACK.AI.md`](MAKER-VOICE-PACK.AI.md)（AI 版）
- 桌面端（PySide6）的 TTS provider 接入是**另一套实现**：[`ADDING-A-TTS-PROVIDER.md`](ADDING-A-TTS-PROVIDER.md)，不要把两边的概念混用
- 文档入口索引：[`INDEX.md`](INDEX.md)
