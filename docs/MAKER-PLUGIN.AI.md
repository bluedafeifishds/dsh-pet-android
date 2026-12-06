# MAKER-PLUGIN.AI —— 插件制作（AI 逐字版）

给 AI 直接读并产出**可编译插件**用。人读版见 [MAKER-PLUGIN.md](MAKER-PLUGIN.md)，字段与上限公共底座见 [MAKER-FIELDS-AND-LIMITS.md](MAKER-FIELDS-AND-LIMITS.md)。

规则：**本文件里所有类名、字段名、常量、文案都是从当前代码逐字抄的**（宿主 `versionCode = 199` / `versionName = 0.18.12`，`minSdk 30` / `targetSdk 35`）。
生成插件时**不要发明** `PluginContext` 成员、不要改接口签名、不要引第三方库；`manifest.json` 里不要多写宿主不认识的键（会被忽略，但会让作者误以为生效了）。

标注约定：`[实测]` = 用宿主真实 `PluginManifest.parse` 跑过；`[代码]` = 逐行读过实现、未运行。

---

## 1. 包结构（必须）

```
<name>.zip
├── manifest.json     ← 必须在 zip 根；子目录里的不认
└── classes.dex       ← 必须在 zip 根（多 dex 就平铺：classes.dex / classes2.dex）
```

- `[代码]` **多 dex 必须平铺在 zip 根**：加载侧只扫安装目录**顶层**的 `*.dex`（`PluginHost.kt:119-124`）。放 `libs/classes2.dex` 能过导入检查（`PluginArchive.inspect` 认任意路径的 `.dex`），但不会被加载 —— 症状是"装上了，一调就 `NoClassDefFoundError`"。
- `[代码]` 条目名规则：非空、≤200 字符、不以 `/` 开头、不含 `:` 与 `\u0000`、不含空段/`.`/`..` 段（`PluginArchive.isSafeEntryName`，`PluginArchive.kt:194-200`）；否则整包拒收 `UNSAFE_PATH`。
- `[代码]` 上限：整包 8MB、条目数 ≤512、单个 dex ≤8MB、单个其它文件 ≤2MB、`manifest.json` ≤64KB（`PluginArchive.Limits`，`PluginArchive.kt:37-42`）。超限一律**拒收**。
- `[代码]` 扩展名随便（`.zip` 就行），导入是 SAF 选文件（`application/zip` / `application/octet-stream` / `*/*`）。

---

## 2. `manifest.json` 字段表（逐字）

| JSON 键 | 类型 | 必填 | 约束（逐字） | 实现位置 |
|---|---|---|---|---|
| `schema` | number | **是** | 只能 `1`；**只吃 JSON 数字**，写字符串 `"1"` 会取到缺省 0 而被拒 | `PluginManifest.kt:68`、`:83-89` |
| `id` | string | **是** | 长度 3..96；首字符必须是字母；只允许 `isLetterOrDigit() \|\| '.' \|\| '_' \|\| '-'` | `:91-97`、`:198-200` |
| `name` | string | **是** | `trim()` 后非空 | `:99-100` |
| `version` | string | **是** | `trim()` 后非空；**没有长度上限**（与形象包的 32 不同） | `:102-103` |
| `versionCode` | number | **是** | 正整数（`<= 0` 视为没声明）；升级/降级/同版本只认它 | `:105-111` |
| `entryClass` | string | **是** | 长度 3..200；必须含 `.`；不含 `/`、空格、`$`；每段非空且只含字母/数字/`_` | `:113-119`、`:203-206` |
| `minHostVersion` | number | **是** | 正整数；`> 宿主 versionCode` ⇒ `HOST_TOO_OLD`。**宿主 `versionCode`，不是 versionName** | `:121-133` |
| `capabilities` | string[] | **是**（至少 1 项） | 每项必须是 `BALANCE` 或 `FEED`（`trim().uppercase()` 后精确匹配）；非字符串项被**静默丢弃**；空数组 ⇒ `NO_CAPABILITY` | `:135-147`、`Capability.kt:26-37` |
| `permissions` | string[] | 否（可为 `[]`） | 每项必须能被 `Permission.canonicalId` 规范化，否则**整包拒收**；非字符串/纯空白项被**静默丢弃**；去重保序 | `:154-170`、`Permission.kt:92-96` |
| `reasons` | object | 否 | `权限id → 字符串`；**key 必须是规范化后的 id**（精确取键）；值 `trim()`、空忽略、**超 200 字符截断**；只收本包申请过的权限 | `:152-160` |
| `settings` | array | 否 | 每项见第 5 节；**写错整包拒收**（`BAD_SETTINGS`） | `:173-176`、`PluginSettingsSpec.kt` |
| `author` | string | 否 | `trim()`，缺省空串 | `:185` |
| `description` | string | 否 | `trim()`，缺省空串 | `:186` |

`[代码]` 未知顶层键**不报错、被忽略**（解析只读上面这些键；插件安装**不会**重写包里的 `manifest.json`，所以原文件还在，只是没人读）。
`[代码]` `toJson()` 写回的 13 个键与上表同名同序（`PluginManifest.kt:48-64`）。

**`minHostVersion` 与版本的对应（举例）**：

- 宿主 `versionName = "0.18.12"`、`versionCode = 199`；
- 写 `199` → 199 的宿主放行，198 的宿主报 `这个插件需要更新的应用版本：它要求 199，当前是 198` `[实测]`；
- 写 `198` → 198/199 都放行，但**调用 199 才有的五条通道**在 198 上不存在（用了就写 199，别贪低）；
- 写 `1812` → 永远装不上（把 versionName 当 versionCode 的典型错）。

---

## 3. `permissions` 语法表

### 3.1 六个简单权限（枚举 `Permission`，`Permission.kt:37-64`）

| `id`（落库值） | 授权页上的字（`values/strings_plugin.xml`） | 要的上级系统权限（`SystemPermission`） | 不授权就调用 |
|---|---|---|---|
| `SPEECH` | 说话与气泡 | `NONE` | `SpeakResult.Denied` |
| `SOUND` | 播放音效 | `NONE` | `PlayResult.Denied` |
| `ANIMATION` | 播放动作 | `NONE` | `PlayResult.Denied` |
| `NOTIFY` | 发送提醒 | `POST_NOTIFICATIONS`（API 33+；未授时授权页整行变成「（应用还未得到相应的权限，点击授权。）」） | `NotifyResult.Denied` |
| `FILES` | 自己的存储空间 | `NONE` | `read→null` / `write→false` / `list→[]` / `delete→false` |
| `NETWORK` | 网络访问 | `INTERNET`（恒为已授） | 见下：**裸 `NETWORK` 不代表任何域名被授权** |

### 3.2 `NETWORK:<host>` 逐字规则（`Permission.kt:100-140`）

| 规则 | 值 / 实现 |
|---|---|
| 前缀 | `PREFIX = "NETWORK:"`，匹配用 `startsWith(PREFIX, ignoreCase = true)` |
| 落库形式 | `idOf(host) = "NETWORK:" + host.trim().lowercase()` |
| host 非空 | `host.isEmpty()` ⇒ 非法 |
| 长度 | `> 253` ⇒ 非法 |
| 允许字符 | `it.isLetterOrDigit() \|\| it == '.' \|\| it == '-' \|\| it == '_'`（**注意是 Unicode 语义**，KDoc 写的是 `a-z0-9.-_`，实现更宽） |
| 必须含点 | `if (!host.contains('.')) return false`（⇒ `localhost` 非法） |
| 首尾 | 不能以 `.` 开头/结尾，不能以 `-` 开头/结尾 |
| 分段 | `host.split('.').all { it.isNotEmpty() && it.length <= 63 }` |
| 不支持 | 通配符 `*`；`/`、`:`、`@` 因字符集被拒（⇒ 带端口 `host:8080` 非法） |
| 局域网 / 明文 | `192.168.1.100` 合法；`http://` 可用（宿主 `usesCleartextTraffic="true"`） |

### 3.3 规范化与容错（都是 `[实测]`）

- `"  network:API.Example.COM  "` → 存成 `NETWORK:api.example.com`（`trim` + 小写）。
- `"SPEECH"` 与 `"speech"` 同时出现 → 只保留一条（`if (id !in perms) perms += id`）。
- 裸 `"NETWORK"` → **接受**，落库就是 `NETWORK`，但门面判域名时走 `NETWORK:<host>`，所以它不会让任何请求通过。
- `[123, "SPEECH", …]` → `123` 被**静默丢弃**，其余照收（不报错）。
- `NETWORK:*.example.com` / `NETWORK:localhost` / `NETWORK:api.example.com:8080` → 全部 `UNKNOWN_PERMISSION`，**整包拒收**，文案见第 6 节。
- `reasons` 里 key 写成 `"sound"`（小写）→ 取不到（代码用规范化 id 精确取键），**不报错、只是详情页显示「插件作者没有说明用途」**。

---

## 4. 生命周期与时间常数（照抄，不要依赖）

```
新实例 → onLoad(context) → （按需调扩展点方法）… → onUnload() → 丢弃实例
```

| 常数 | 值 | 位置 |
|---|---|---|
| `PluginTimeouts.LOAD_TIMEOUT_MS` | `2_000` | `PluginGate.kt:24` |
| `PluginTimeouts.UNLOAD_TIMEOUT_MS` | `400` | `PluginGate.kt:30` |
| `DEFAULT_CALL_TIMEOUT_MS` | `2_000` | `PluginGate.kt:21` |
| `NETWORK_CALL_TIMEOUT_MS` | `15_000`（session 里只要有任一 `NETWORK:<host>` 被授权就用这一档） | `PluginGate.kt:57`、`PluginHost.kt:177-184` |
| `MAX_CONSECUTIVE_FAILURES` | `3`（只统计 `currentBalance`/`nextFood` 的失败，通道返回 `Failed` **不**计数） | `PluginGate.kt:33`、`PluginHost.kt:573-585` |
| `MIN_PULL_INTERVAL_MS` | `300_000`（5 分钟，宿主决定频率，插件无权决定） | `PluginGate.kt:49` |
| `STALE_AFTER_MS` | `900_000` | `PluginGate.kt:36` |

### 4.1 `onLoad` 期间的通道调用（dsh339 起不再是 `Denied`）

`PluginHost.enable()` 的顺序是：造 context → **先把登记表标成已启用**（`registry.setEnabled(id, true)`）
→ 跑 `onLoad`（`callOnSession`，2 秒上限）→ 失败/超时**回滚**成未启用并丢掉 session。
（199 版及以前是"跑完 onLoad 才标已启用"，所以 onLoad 里任何通道都被拒成 `Denied(DISABLED)`；
dsh339 改成"提前标记 + 失败回滚"，本节原来那句"最重要的一条"就此作废。）

门面 `channelDeny()` 仍是查 `gate.check()`：`record.enabled == false` ⇒ `PluginDeny.DISABLED` ⇒ 通道返回
`Denied`，并打日志 `[<id>] <channel> denied reason=DISABLED`。**现在 onLoad 期间这条不会再命中**；
真正会命中的是被停用/没启用。权限判据照旧：没授权 ⇒ `PERMISSION_MISSING`。

同时 `PluginContext.files` 的 getter 在未授权/未启用时返回 `PluginFiles.Unavailable`（一切返回空/false）。

⇒ **仍然不要**在 `onLoad` 里做初始化探针（不要 speak/play/post/读写文件），但理由换成了两个更实际的：
① onLoad 只有 **2 秒**；② 它抛异常/超时会让这次「启用」失败并回滚，用户看到的是"启用失败"，
你的探针什么也证明不了。`onUnload` 同理不推荐：它只在"停用那一瞬"跑，用户点不到。

---

## 5. `settings`：四类型与字段上限

四种 `type`（JSON 写小写）：`text` / `secret` / `switch` / `choice`（`PluginSettingsSpec.kt:14-24`）。

| 字段 | 类型 | 必填 | 约束（逐字） | 位置 |
|---|---|---|---|---|
| `key` | string | **是** | 正则 `^[a-z][A-Za-z0-9_]{0,31}$`（≤32 字符），插件内唯一 | `:115`、`:139-142` |
| `type` | string | **是** | 只认四种之一 | `:144-149` |
| `label` | string | **是** | 非空、≤40 字符 | `:151-155` |
| `hint` | string | 否 | ≤120 字符；空串视同没写 | `:157-160` |
| `default` | string | 否 | **一律字符串**、≤256 字符；`switch` 只能 `"true"`/`"false"`；`choice` 必须 ∈ `options` | `:176-190` |
| `options` | string[] | 仅 `choice` | 2..12 个、每个 ≤40 字符、不许重复；非 `choice` 写了就报错 | `:162-174` |
| `required` | bool | 否 | 缺省 `false`；**只影响界面提示**，不拦启用 | `:199`、`:224` |

上限常量（`PluginSettingsSpec.kt:88-112`）：`MAX_ITEMS=12`、`MAX_KEY_LEN=32`、`MAX_LABEL_LEN=40`、`MAX_HINT_LEN=120`、`MAX_OPTIONS=12`、`MAX_OPTION_LEN=40`、`MAX_DEFAULT_LEN=256`、`MAX_VALUE_LEN=2048`（用户填的值，超限**拒绝保存**）、`MAX_FILE_BYTES=32*1024`（单个插件的设置文件）。

运行时读法（`PluginContext.setting(key)`）：

- 返回 `用户填的 ?: 作者声明的 default ?: null`；没声明的 key 恒 `null`；
- **只在启用时读一次**（`PluginHost.resolveSettings`，`:382-404`），值变化靠"停用 + 启用"重建 session（保存设置时 `PluginStore.saveSettings` 会自动做，`:191-208`）；
- 代价：插件里**不要**期待运行中收到设置变化通知。

---

## 6. 校验顺序与失败文案（照 `PluginManifest.parse` 真实顺序）

顺序就是代码顺序，**先命中的先返回**（`PluginManifest.kt:79-176`）：

| # | 条件 | `PluginError` | 文案原文 |
|---|---|---|---|
| 1 | 不是合法 JSON 对象 | `BAD_JSON` | `插件描述文件读不出来（不是合法 JSON）` |
| 2 | `schema != 1` | `BAD_SCHEMA` | `插件格式版本不支持：它写的是 $schema，当前应用只认 $SCHEMA` |
| 3 | `!isSafeId(id)` | `BAD_ID` | `插件标识不合法：只允许字母、数字、点和下划线，且不能为空（现在是「$id」）` |
| 4 | `name` 空 | `MISSING_FIELD` | `插件缺少显示名（name）` |
| 5 | `version` 空 | `MISSING_FIELD` | `插件缺少版本号（version）` |
| 6 | `versionCode <= 0` | `MISSING_FIELD` | `插件缺少整数版本号（versionCode）：升级判断只认它` |
| 7 | `!isSafeClassName(entryClass)` | `BAD_ENTRY` | `插件入口类名不合法（entryClass=「$entryClass」）` |
| 8 | `minHostVersion <= 0` | `MISSING_FIELD` | `插件没声明 minHostVersion（它要求的最低应用版本）` |
| 9 | `minHostVersion > 宿主 versionCode`（且宿主版本码 > 0） | `HOST_TOO_OLD` | `这个插件需要更新的应用版本：它要求 $minHostVersion，当前是 $hostVersionCode` |
| 10 | `capabilities` 里有不认识的 | `UNKNOWN_CAPABILITY` | `这个插件需要的能力当前版本不支持：$raw` |
| 11 | 规范化后 `capabilities` 为空 | `NO_CAPABILITY` | `插件没有声明任何能力（capabilities 是空的）` |
| 12 | `permissions` 里有规范化不了的 | `UNKNOWN_PERMISSION` | `这个插件要的权限当前版本没有定义：$raw` |
| 13 | `settings` 任一项不合规 | `BAD_SETTINGS` | `插件的设置项写得不对：<具体原因>` |

`settings` 的 `<具体原因>` 原文（`PluginSettingsSpec.kt:123-200`）：

- `settings 必须是一个数组`
- `设置项太多：最多 12 个，现在是 N 个`
- `第 N 个设置项 不是一个对象`
- `第 N 个设置项 的 key 不合法：只允许字母开头、字母数字下划线、最长 32 个字符（现在是「…」）`
- `第 N 个设置项 的 key 重复了：「…」`
- `第 N 个设置项（key）的 type 不认识：「…」，只支持 text / secret / switch / choice`
- `第 N 个设置项（key）缺少标题（label）`
- `第 N 个设置项（key）的标题太长：最多 40 个字符，现在 N 个`
- `第 N 个设置项（key）的说明太长：最多 120 个字符，现在 N 个`
- `第 N 个设置项（key）是 choice，至少要 2 个候选值`
- `第 N 个设置项（key）的候选值太多：最多 12 个，现在 N 个`
- `第 N 个设置项（key）的候选值太长：最多 40 个字符（「…」）`
- `第 N 个设置项（key）的候选值有重复`
- `第 N 个设置项（key）不是 choice，不该写 options`
- `第 N 个设置项（key）的默认值太长：最多 256 个字符，现在 N 个`
- `第 N 个设置项（key）是开关，默认值只能写 "true" 或 "false"（现在是「…」）`
- `第 N 个设置项（key）的默认值不在候选里：「…」`

`[实测]`（用宿主源码编译后直接调 `PluginManifest.parse`，`hostVersionCode = 199`）：

```
good                 → OK perms=[SPEECH, SOUND, ANIMATION, NOTIFY, FILES] settings=3 reasons=5
host=198             → HOST_TOO_OLD  这个插件需要更新的应用版本：它要求 199，当前是 198
schema "1"（字符串）  → BAD_SCHEMA    插件格式版本不支持：它写的是 0，当前应用只认 1
缺 minHostVersion     → MISSING_FIELD 插件没声明 minHostVersion（它要求的最低应用版本）
versionCode 0        → MISSING_FIELD 插件缺少整数版本号（versionCode）：升级判断只认它
id "1bad"            → BAD_ID        插件标识不合法：…（现在是「1bad」）
entry "com.x..Y"     → BAD_ENTRY     插件入口类名不合法（entryClass=「com.example..HealthPlugin」）
capabilities []      → NO_CAPABILITY 插件没有声明任何能力（capabilities 是空的）
NETWORK:*.example.com→ UNKNOWN_PERMISSION 这个插件要的权限当前版本没有定义：NETWORK:*.example.com
NETWORK:localhost    → UNKNOWN_PERMISSION …NETWORK:localhost
switch default "yes" → BAD_SETTINGS   插件的设置项写得不对：第 2 个设置项（runNotify）是开关，默认值只能写 "true" 或 "false"（现在是「yes」）
schema 2 + id 1bad   → BAD_SCHEMA     （证明 schema 在 id 之前判）
reason 260 字        → OK，存进去 200 字（截断，不拒收）
```

**安装层**（`PluginInstaller` + `PluginArchive`，先于/后于上面这些的组合）：

| 场景 | 结果 |
|---|---|
| 不是 zip / 打不开 | `BAD_JSON` `这不是一个能打开的压缩包（文件可能坏了）` |
| 整包 > 8MB | `TOO_BIG` `插件包太大（N KB，上限 8192 KB）` |
| 条目数 > 512 | `TOO_BIG` `插件包里的文件太多（N 个，上限 512 个）` |
| 单个 dex > 8MB | `TOO_BIG` `插件代码太大：<名>` |
| 单个非 dex > 2MB | `TOO_BIG` `插件包里的文件太大：<名>` |
| `manifest.json` > 64KB | `TOO_BIG` `插件描述文件异常大（N 字节）` |
| 条目名非法（`..`/绝对路径/冒号） | `UNSAFE_PATH` `插件包里有非法路径：<名>`；解包时还有 `插件包试图写到目录外面：<名>` |
| 根目录没有 `manifest.json` | `NO_MANIFEST` `插件包里没有 manifest.json（要在压缩包最外层）` |
| 没有 `.dex` | `NO_DEX` `插件包里没有代码（缺 classes.dex）：插件要用 d8 把 jar 转成 dex 再打包` |
| 同 `id` 同 `versionCode` | **不是错误**：`NeedConfirm`，弹窗文案 `<插件名> <version> 已经装过了` / `<插件名> <version> 内容不同（可能是作者重发了同一个版本号）` |
| 同 `id` 但 `versionCode` 更低 | `NeedConfirm`，文案 `X 要降级：1.0.1 → 1.0.0（更旧的版本可能有已知问题）` |
| 同 `id` 更高 | `NeedConfirm`，文案 `X：1.0.0 → 1.0.1` |
| 装完 | `enabled = false`（**升级/重装都不自动启用**），授权只保留"新包还要的"那几条 |

---

## 7. 可照抄示例（完整、已编译验证）

`[实测]` 下面这份 `manifest.json` + Java 源码已经跑通：把宿主 `plugin/api/*.kt` 与 `plugin/PluginManifest.kt`、`plugin/PluginSettingsSpec.kt`、`pool/Json.kt` 的**真实源码**编成 class → `javac --release 11` 编译本插件通过 → `d8 --min-api 30` 产出 `classes.dex` → `PluginManifest.parse(…, 199)` 返回 OK；第 6 节那批失败文案也是用它跑出来的。

### 7.1 `manifest.json`（整份可抄；`id` / `name` / `version` / `entryClass` / 权限列表是你要改的）

```json
{
  "schema": 1,
  "id": "com.example.health",
  "name": "健康检查（示例）",
  "version": "1.0.0",
  "versionCode": 1,
  "author": "示例作者",
  "description": "最小可运行插件：在插件详情里点「读一次余额」，它会把五条通道（说话、音效、动作、提醒、自己的目录）各调一次，把每条的结局写进日志，并把「被受理的条数」当成数字显示出来。这个数字不是余额，是自检通过数。",
  "minHostVersion": 199,
  "entryClass": "com.example.health.HealthPlugin",
  "capabilities": ["BALANCE"],
  "permissions": ["SPEECH", "SOUND", "ANIMATION", "NOTIFY", "FILES"],
  "reasons": {
    "SPEECH": "让桌宠把我写的一句话说出来（气泡 + 语音），用来验证说话通道",
    "SOUND": "播一下宿主自带的点击音效，用来验证音效通道",
    "ANIMATION": "请宿主播一个动作；当前形象没有这个动作时会照实报失败",
    "NOTIFY": "在通知栏留一条提醒；同一个 key 再发一次是替换，不是叠加",
    "FILES": "只在我自己的小目录里存一个文本文件，看不到应用里的其它文件"
  },
  "settings": [
    {
      "key": "greeting",
      "type": "text",
      "label": "打招呼的话",
      "hint": "点「读一次余额」时用它说话；留空则用默认那句",
      "default": "健康检查：五条通道都试一遍。"
    },
    {
      "key": "runNotify",
      "type": "switch",
      "label": "顺便发一条提醒",
      "hint": "关掉就不发通知，那一项也不计入通过数",
      "default": "true"
    },
    {
      "key": "demoSecret",
      "type": "secret",
      "label": "演示密钥",
      "hint": "只为演示密码框；本示例不会用它做任何事",
      "required": false
    }
  ]
}
```

### 7.2 `HealthPlugin.java`（整份可抄，共 120 行）

```java
package com.example.health;

import com.bigfish.dshpet.plugin.api.Balance;
import com.bigfish.dshpet.plugin.api.BalanceProvider;
import com.bigfish.dshpet.plugin.api.NotifyResult;
import com.bigfish.dshpet.plugin.api.PlayResult;
import com.bigfish.dshpet.plugin.api.Plugin;
import com.bigfish.dshpet.plugin.api.PluginContext;
import com.bigfish.dshpet.plugin.api.SpeakResult;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * 最小可运行插件：健康检查。
 *
 * <p>用户可触发的入口只有一条：插件详情卡片里的「读一次余额」按钮 → 宿主调
 * currentBalance() → 本方法里把五条通道各调一次。
 *
 * <p>为什么不在 onLoad 里做自检：onLoad 有 2 秒上限，且它抛异常/超时会回滚这次「启用」
 * （dsh339 起通道本身不再因为"还没标已启用"而 Denied）。
 * 为什么不在 onUnload 里做：那只在停用那一瞬生效，用户点不到，验收反直觉。
 *
 * <p>用 BALANCE 能力只是为了拿到那个按钮：数字 = 这次自检"被受理"的条数，
 * 不是任何账户余额。
 */
public final class HealthPlugin implements Plugin, BalanceProvider {

    private static final String NOTE_FILE = "last-run.txt";

    private PluginContext context;

    @Override
    public void onLoad(PluginContext context) {
        this.context = context;
        // 只记引用、只写日志：这里**不调**任何通道（见类注释）。
        context.log("health loaded; greeting=" + context.setting("greeting")
                + " runNotify=" + context.setting("runNotify"));
    }

    @Override
    public void onUnload() {
        if (context != null) {
            context.log("health unloaded");
        }
    }

    /** 用户点「读一次余额」时才会走到这里（宿主侧 5 分钟一次节流）。 */
    @Override
    public Balance currentBalance() {
        if (context == null) {
            return null;
        }
        String greeting = context.setting("greeting");
        if (greeting == null || greeting.trim().isEmpty()) {
            greeting = "健康检查：五条通道都试一遍。";
        }

        int pass = 0;
        int attempted = 0;

        // 1) SPEECH —— 要 SPEECH 权限；桌宠被"应用内隐藏/暂停"时拿 Muted（不是错误）。
        attempted++;
        SpeakResult speech = context.getSpeech().speak(greeting, 4000L);
        if (speech instanceof SpeakResult.Accepted) {
            pass++;
        }
        context.log("health speech -> " + describe(speech));

        // 2) SOUND —— 宿主内置音效只有 click 一个样本。
        attempted++;
        PlayResult sound = context.getSound().play("click");
        if (sound instanceof PlayResult.Ok) {
            pass++;
        }
        context.log("health sound(click) -> " + describe(sound));

        // 3) ANIMATION —— 动作名要在当前形象的动作表里存在，loop 只支持 false。
        attempted++;
        PlayResult animation = context.getAnimation().play("idle", false);
        if (animation instanceof PlayResult.Ok) {
            pass++;
        }
        context.log("health animation(idle) -> " + describe(animation));

        // 4) NOTIFY —— 同 key 再发是覆盖；用户可以在设置里关掉这一项。
        if (!"false".equals(context.setting("runNotify"))) {
            attempted++;
            NotifyResult notification = context.getNotify()
                    .post("health-demo", "健康检查", "这是一条来自插件的提醒");
            if (notification instanceof NotifyResult.Ok) {
                pass++;
            }
            context.log("health notify(health-demo) -> " + describe(notification));
        }

        // 5) FILES —— 插件自己的目录：单层文件名、单文件 1MB、合计 4MB。
        attempted++;
        byte[] payload = ("last run @ " + System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8);
        boolean written = context.getFiles().write(NOTE_FILE, payload);
        byte[] readBack = context.getFiles().read(NOTE_FILE);
        boolean same = readBack != null && Arrays.equals(payload, readBack);
        if (written && same) {
            pass++;
        }
        context.log("health files write=" + written + " readBackSame=" + same
                + " list=" + context.getFiles().list());

        // source 会被宿主截到 32 个字符（take(32)），所以只放一句短话；明细看 logcat。
        return new Balance(
                pass,
                "PASS",
                System.currentTimeMillis(),
                "自检 " + pass + "/" + attempted + " 项已受理，明细见日志");
    }

    /** 把 sealed 结局打成一句人话：Accepted / Ok / Denied / Muted / NeedsSystem / Failed(原因)。 */
    private static String describe(Object result) {
        String name = result.getClass().getSimpleName();
        if (result instanceof SpeakResult.Failed) {
            return name + "(" + ((SpeakResult.Failed) result).getReason() + ")";
        }
        if (result instanceof PlayResult.Failed) {
            return name + "(" + ((PlayResult.Failed) result).getReason() + ")";
        }
        if (result instanceof NotifyResult.Failed) {
            return name + "(" + ((NotifyResult.Failed) result).getReason() + ")";
        }
        return name;
    }
}
```

没有外部依赖（**故意**不引任何 JSON 库：插件越轻越好）。

### 7.3 哪几行是你该改的

| 行号 | 现在 | 改成 |
|---|---|---|
| 1 | `package com.example.health;` | 你的包名（要与 `entryClass` 前缀一致） |
| 27 | `public final class HealthPlugin implements Plugin, BalanceProvider {` | 你的类名；**必须 public、必须有无参构造、必须 `implements Plugin`** |
| 29 | `private static final String NOTE_FILE = "last-run.txt";` | 你想在插件目录里用的文件名（`^\w[\w.\-]{0,63}$`） |
| 69 | `context.getSpeech().speak(greeting, 4000L)` | 你的话术与停留时长（500..60000ms，文本超 200 字被截断） |
| 77 | `context.getSound().play("click")` | 目前**只能** `"click"`，别的名字会 `Failed("没有这个音效：「x」（当前只有 click）")` |
| 85 | `context.getAnimation().play("idle", false)` | 换成你形象里真实存在的动作名；`loop` 只能 `false` |
| 95 | `.post("health-demo", "健康检查", "这是一条来自插件的提醒")` | 你的 key/标题/正文（key ≤64、标题 ≤120、正文 ≤600） |
| 115-119 | `return new Balance(pass, "PASS", …, "自检 …")` | 你真正要显示的数值/单位/来源（`currency` ≤8 且会被 uppercase、`source` ≤32） |

对应的 `manifest.json`：`id`、`name`、`version`、`versionCode`、`entryClass`、`permissions`（用不到的权限**删掉**，别多要）、`reasons`（每条的 id 要跟着改）。

**入口为什么必须是 `currentBalance()`**：应用现在唯一"插件已经启用、用户点一下就会调到插件代码"的按钮是插件详情里的「读一次余额」（`ui/PluginPage.kt:309-339` → `PluginStore.readBalance` → `host.balance` → `provider.currentBalance()`）。
它只在 `record.enabled == true` 且 `capabilities` 含 `BALANCE` 时出现；宿主对它有 5 分钟节流（第二次点返回「刚刚才读过，约 N 分钟后可以再读」，**不会**调插件）。
其余两条会调到插件代码的路径是「启用」（`onLoad`）与「保存设置」（停用+启用 → `onLoad`）：
`dsh339` 起它们**不再是** `Denied`（先标启用再跑 onLoad），但两条都受 **2 秒上限**，且失败会回滚启用。
**自检仍然只能放 `currentBalance()`** —— 那里才是"用户点一下、五条通道如实回答"的验收路径。

---

## 8. 构建与打包（Windows，ASCII 注释）

```bat
@echo off
setlocal
set HERE=%~dp0
set JDK=D:\DSH-Test\toolchain\jdk17
rem d8 is a wrapper that needs JAVA_HOME; without it: "JAVA_HOME is not set"
set JAVA_HOME=%JDK%
set D8=D:\DSH-Test\android-sdk\build-tools\36.0.0\d8.bat
set API=D:\DSH-Test\repo\android\app\build\tmp\kotlin-classes\debug
set SRC=%HERE%src\com\example\health\HealthPlugin.java
set OUTZIP=com.example.health.zip

if not exist "%API%\com\bigfish\dshpet\plugin\api\BalanceProvider.class" (
  echo [FAIL] plugin API classes not found. Build the host app first.
  exit /b 1
)
rmdir /s /q "%HERE%out" 2>nul
mkdir "%HERE%out\classes" 2>nul
mkdir "%HERE%out\dex" 2>nul

"%JDK%\bin\javac.exe" -encoding UTF-8 --release 11 -cp "%API%" -d "%HERE%out\classes" "%SRC%" > "%HERE%out\javac.log" 2>&1
if errorlevel 1 (
  echo [FAIL] javac failed
  type "%HERE%out\javac.log"
  exit /b 1
)

"%JDK%\bin\jar.exe" cf "%HERE%out\plugin.jar" -C "%HERE%out\classes" . > "%HERE%out\jar.log" 2>&1
call "%D8%" --min-api 30 --lib "%API%" --classpath "%API%" --output "%HERE%out\dex" "%HERE%out\plugin.jar" > "%HERE%out\d8.log" 2>&1
if not exist "%HERE%out\dex\classes.dex" (
  echo [FAIL] d8 did not produce classes.dex
  type "%HERE%out\d8.log"
  exit /b 1
)

copy /y "%HERE%manifest.json" "%HERE%out\dex\manifest.json" >nul
"%JDK%\bin\jar.exe" cfM "%HERE%out\%OUTZIP%" -C "%HERE%out\dex" . > "%HERE%out\zip.log" 2>&1
if errorlevel 1 (
  echo [FAIL] zip failed
  exit /b 1
)
echo OK: %HERE%out\%OUTZIP%
endlocal
```

要点：`--release 11`、`--min-api 30`（漏了会按 API 1 处理，运行期崩）、`jar cfM`（不要 `META-INF`）。`d8` 需要 `JAVA_HOME` 指向 JDK（脚本里 `set JDK=` 之后还要 `set JAVA_HOME=%JDK%`，否则 d8 报 `JAVA_HOME is not set`）。

---

## 9. 结果类型表（每个通道的 sealed 类型 + Java 判断）

### 9.1 通道与权限

| `PluginContext` 成员（Kotlin） | Java 调用 | 权限 | sealed 类型 | 文件 |
|---|---|---|---|---|
| `speech` | `getSpeech()` | `SPEECH` | `SpeakResult` | `Channels.kt:25-72` |
| `sound` | `getSound()` | `SOUND` | `PlayResult` | `Channels.kt:81-120` |
| `animation` | `getAnimation()` | `ANIMATION` | `PlayResult` | `Channels.kt:90-120` |
| `notify` | `getNotify()` | `NOTIFY` | `NotifyResult` | `Channels.kt:130-153` |
| `files` | `getFiles()` | `FILES` | 无 sealed（布尔/字节/null） | `Channels.kt:168-187` |
| `net` | `getNet()` | `NETWORK:<host>` | `NetReply` | `Net.kt:39-51` |

### 9.2 `SpeakResult`（`speak(text, durationMs)`）

| 类名 | 语义 | Java 判断 |
|---|---|---|
| `SpeakResult.Accepted` | 宿主受理了（已排进主线程，**不是说完了**） | `r instanceof SpeakResult.Accepted` |
| `SpeakResult.Denied` | 用户没授 `SPEECH`，或插件被停用 | `r instanceof SpeakResult.Denied` |
| `SpeakResult.Muted` | 桌宠此刻不该出声（应用内隐藏 / 用户暂停）—— **不是错误** | `r instanceof SpeakResult.Muted` |
| `SpeakResult.Failed(reason)` | 文本为空（`"要说的文本是空的"`）等 | `r instanceof SpeakResult.Failed` → `((SpeakResult.Failed) r).getReason()` |
| `SpeakResult.Unavailable` | 没有可用的说话实现（服务没在跑） | `r instanceof SpeakResult.Unavailable` |

### 9.3 `PlayResult`（`sound.play(name)` / `animation.play(name, loop)`）

| 类名 | 语义 |
|---|---|
| `PlayResult.Ok` | 受理了（播放异步；真结果进日志） |
| `PlayResult.Denied` | 没授 `SOUND` / `ANIMATION`，或插件停用 |
| `PlayResult.Failed(reason)` | `reason` 是给用户看的短句，见下 |
| `PlayResult.Unavailable` | 服务没跑 / 素材目录没就绪 / 没有该模块 |

`Failed(reason)` 的真实来源（`PetOverlayService.kt:3221-3258`、`PluginHost.kt:259-282`）：

- 音效：`"没有这个音效：「x」（当前只有 click）"`（除 `click` 一律失败）、通道层空名 `"音效名是空的"`；
- 动作：`"暂不支持循环播放，只支持播一次"`（`loop=true`，频道层也会先拦一次）、`"当前形象里没有叫「x」的动作"`、`"桌宠还没启动"`、通道层空名 `"动作名是空的"`。

**`PlayResult` 没有 `Muted`**（音效/动作不受"隐藏期"静音）。

### 9.4 `NotifyResult`（`post(key, title, body)`）

| 类名 | 语义 |
|---|---|
| `NotifyResult.Ok` | 已发；**同 key 再发是覆盖，不是叠加**（`tag = plugin:<id>`、`id = key.hashCode()`） |
| `NotifyResult.Denied` | 没授 `NOTIFY`，或插件停用 |
| `NotifyResult.NeedsSystem` | Android 13+ 没给应用 `POST_NOTIFICATIONS`（界面会引导去授权，宿主不静默丢） |
| `NotifyResult.Unavailable` | 没有通知实现 |
| `NotifyResult.Failed(reason)` | `"通知的 key 是空的（同 key 会覆盖，不能省）"` / `"通知标题是空的"` / `"key 太长（最多 64 个字符）"` / `"标题太长（最多 120 个字符）"` / `"正文太长（最多 600 个字符）"` |

### 9.5 `PluginFiles`（无 sealed）

| 方法 | 正常 | 未授权 / 名字非法 / 超限 |
|---|---|---|
| `byte[] read(name)` | 文件内容 | `null`（>1MB 也 `null`） |
| `boolean write(name, bytes)` | `true` | `false`（>1MB、合计 >4MB、名字非法、落盘失败） |
| `List<String> list()` | 文件名列表（排序） | 空表 |
| `boolean delete(name)` | 删到 `true` | `false`（不存在也 false） |

名字正则 `^\w[\w.\-]{0,63}$`，`isNotEmpty() && != "." && != ".." && !contains('/') && !contains('\\')`（`PluginDataStore.kt:38-48`）。
**越界一律拒绝，不做"清洗"**：`../x` 不会被修成 `x`。

### 9.6 `NetReply`（`net.get(url)`）

| 类名 | 语义 |
|---|---|
| `NetReply.Ok(status, body)` | 2xx；`getStatus()` / `getBody()`；body >2MB ⇒ 不返回 Ok |
| `NetReply.Denied` | host 没授权，**一个字节都没发出去** |
| `NetReply.Failed(reason)` | `"这个网址不合法"` / `"连不上（超时）"` / `"域名解析不了"` / `"服务器返回 404"` / `"响应太大（超过 2 MB）"` / 异常类名 |
| `NetReply.Unavailable` | 宿主没有网络实现 |

### 9.7 Kotlin 属性 → Java 方法速查

`val speech/sound/animation/notify/files/net` → `getSpeech()/getSound()/getAnimation()/getNotify()/getFiles()/getNet()`；
`fun setting(k)` → `setting(k)`（**不是** `getSetting`）；`fun log(s)` → `log(s)`；
`SpeakResult.Failed.getReason()`、`PlayResult.Failed.getReason()`、`NotifyResult.Failed.getReason()`、`NetReply.Failed.getReason()`、`NetReply.Ok.getStatus()/.getBody()`。

---

## 10. 上限速查（拒收 vs 截断）

**包/清单/设置层：超限 = 拒收整包**（`PluginArchive`、`PluginManifest`、`PluginSettingsSpec`）。
**运行期少数装饰性字符串是有意截断**（写清，别当成 bug）：

| 对象 | 上限 | 行为 |
|---|---|---|
| zip / 条目数 / 单 dex / 单文件 / manifest | 8MB / 512 / 8MB / 2MB / 64KB | 拒收 |
| `settings` 项数 / key / label / hint / options / 单候选 / default | 12 / 32 / 40 / 120 / 2..12 / 40 / 256 | 拒收（`BAD_SETTINGS`） |
| 用户填的设置值 | 2048 字符 | 保存时**拒绝**，不截断 |
| 单插件设置文件 | 32768 字节 | 读：返回空表；写：拒绝 |
| `speak` 文本 | 200 字符 | **截断**（`take(200)`） |
| `speak` 时长 | 500..60000 ms | **夹取** |
| `reasons` 值 | 200 字符 | **截断** |
| `Balance.source` | 32 字符 | **截断** |
| `Balance.currency` | 1..8 字符 | 超限 **失败**（`"插件给的币种无效（「…」）"`），不是截断 |
| `Balance.amount` | 有限且 `abs ≤ 1e12` | 失败 `"插件给的余额不是一个有效数字（…）"` |
| 通知 key / 标题 / 正文 | 64 / 120 / 600 | **拒绝**（`Failed`），不截断 |
| 插件私有文件 | 单文件 1MB、合计 4MB | 返回 `false` / `null` |

---

## 11. 相关文档

- [MAKER-PLUGIN.md](MAKER-PLUGIN.md)：人版（前置、五步流程、20 条常见错误、与 UI 的对应关系）。
- [MAKER-FIELDS-AND-LIMITS.md](MAKER-FIELDS-AND-LIMITS.md)：形象包 / 插件包 / 音色包字段与上限总表（含 `文件:行号`）。
- 参考实现：`repo\samples\balance-plugin\`（真实联网 + 四类设置项；注意它 3.3.0 把通道自检挂在 `onUnload` 里是为了取证，**新插件不要照抄这一手**）。

---

## 12. 生成前自检 checklist（产出前逐条过）

1. `manifest.json`：`schema` 是数字 `1`；`id` 字母开头、3..96、只含字母数字点下划线；`name`/`version` 非空；`versionCode` 是正整数。
2. `entryClass` 等于 Java 的**全限定类名**（无 `$`、无 `/`、无空格），类 `public`、有无参构造、`implements com.bigfish.dshpet.plugin.api.Plugin`。
3. `minHostVersion = 199`（只要用了 199 的通道/设置项）；`capabilities` 至少一个合法值（`BALANCE`/`FEED`）。
4. `permissions` 每一项都合法：简单权限是六个大写 id 之一；网络权限写 `NETWORK:<含点的域名>`（无通配符、无端口、无 `localhost`）。**用不到的权限删掉**。
5. `reasons` 的 key 用规范化 id（`SPEECH`、`NETWORK:api.example.com`），每条 ≤200 字。
6. `settings` ≤12 项；`key` 匹配 `^[a-z][A-Za-z0-9_]{0,31}$` 且不重复；`switch` 的 `default` 只能是 `"true"`/`"false"`；`choice` 的 `default` 必须在 `options` 里。
7. Java 侧只用第 9.7 节列出的调用形状（`getSpeech()`、`setting()`），不引第三方库，不碰 `android.*`。
8. **`onLoad` 里没有任何能力调用**；用户可触发的动作（自检/演示）放在 `currentBalance()` 里。
9. 产物是 zip 根上的 `manifest.json` + `classes.dex`（多 dex 平铺在根）；`d8` 带 `--min-api 30`、`javac` 带 `--release 11`；没有 `META-INF/`。
10. 预期行为写成"结局"而不是"成功"：`Accepted/Ok` 是受理、`Denied` 是没授权/没启用、`Muted` 是隐藏期、`NeedsSystem` 是缺系统通知权限、`Failed(reason)` 要把 reason 原样给用户看。
