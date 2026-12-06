# 第三方形象与动作包 · AI 版（生成规范）

**基线**：commit `e537607`（`e5376075ffe44bf07106fcb76a8f1e0e249c484f`，2026-12-03 20:44:54 +0800），
Android `versionName 0.18.12` / `versionCode 199`。
代码根 `android\app\src\main\java\com\bigfish\dshpet`，资源根 `android\app\src\main\res`。
本文件里每一条都来自代码；凡代码里没有的，第 8 节统一写「代码中没有」。

面向上手操作的版本（步骤、常见错误、改了会怎样）：[MAKER-CHARACTER-PACK.md](MAKER-CHARACTER-PACK.md)
数值与行号的公共底座：[MAKER-FIELDS-AND-LIMITS.md](MAKER-FIELDS-AND-LIMITS.md)

**本文覆盖**：`.dshskin.zip`（形象 + 动作 + 包自带台词）的**生产**侧。
**本文不覆盖**：官方分卷/增补卷（`part.json`）、插件包、音色包；它们各有别的清单格式。

---

## 1. 要生成的东西

一个 zip，扩展名惯例 `.dshskin.zip`（读取端不看扩展名，看内容），结构**只有这三种位置**：

```
<pack>.dshskin.zip
├── manifest.json            ← 根目录，必须有；身份 + 两个框 + 台词
├── videos/manifest.json     ← 动作表；文件名与路径硬编码
└── frames/<动作键>/f_0001.webp …  ← 帧；`frames/` 前缀硬编码
```

读取顺序（`SkinCatalog.kt:370-371`）：

1. `videos/manifest.json` 的 `actions{}` —— 有它就走它，**第三方包请只用这一条**（`SkinCatalog.kt:373-397`）；
2. 否则退回根 `manifest.json` 的 `clips[]`（`SkinCatalog.kt:403-432`）—— 这条路只有带 `part.json` 的分卷包才会走到，普通包写 `clips` 会在安装时被丢掉（见 §4 阶段 E6）。

**帧扫描只认 `.webp`**：`framesOf` 用 `it.endsWith(".webp", true)` 过滤（`SkinCatalog.kt:459-463`）。
`png` / `jpg` 在 zip 扩展名白名单里，但不会被当成帧 ⇒ 等于这段动作没有帧。

**帧排序**：按文件名里**第一段连续数字**升序（`SkinCatalog.kt:520-521`，`f_0001.webp`→1、`0242.webp`→242）；没有数字的排到最后。
帧数不写在任何地方，等于目录里的 `.webp` 个数。

---

## 2. `manifest.json` 字段表（逐字抄自 `SkinManifest.kt`）

「必填」= 缺了会整包拒收。「默认」= 包里不写时的取值。
JSON 类型不做宽容转换：`stringField` 只吃 JSON 字符串、`boolField` 只吃 JSON 布尔、box 只吃 JSON 数字（`1.5` 判非法）。
唯一的例外是 `schema`：它额外接受字符串数字（`SkinManifest.kt:326-331`）。

| 字段 | 类型 | 必填 | 默认 | 取值约束 | 语义 | 代码 |
|---|---|---|---|---|---|---|
| `id` | 字符串 | **必填** | 无 | `trim()` 后非空；长度 `≤ MAX_ID_LENGTH = 64`；≠ `.` / `..`；不以 `.` 开头；不含 `/` `\`；不含 `< 0x20` 的字符与 `0x7F`；第 2 个字符不能是 `:`；不等于 `__builtin__`（忽略大小写）；**不要用 `shenshen`** | 包标识，安装后**直接当目录名**；`shenshen` 是官方动作包 id，用了它会被列表过滤（`SkinList.kt:49-50`、`MergedBuiltinCatalog.kt:81`） | `:58`、`:206-207`、`:338-349` |
| `name` | 字符串 | 可选 | `id` | `trim()` 后为空按没写 | 列表/成功提示里的名字 | `:59`、`:214` |
| `version` | 字符串 | **必填** | 无 | `trim()` 后非空；长度 `≤ MAX_VERSION_LENGTH = 32`；不含 `< 0x20` 的字符 | 版本号。比较按段做数字比较（`0.10.0 > 0.1.0`），`+build` 后缀忽略（`SkinInstaller.kt:642-654`） | `:60`、`:209-212` |
| `schema` | 整数 | 可选 | `1` | 必须 `== SUPPORTED_SCHEMA = 1`；别名 `schema_version`、`api_version`（按此顺序取第一个存在的） | 包格式版本，只认 1 | `:61`、`:190-196`、`:148` |
| `body_box` | 4 个整数 | **必填** | 无 | 归一化后 `width > 0` 且 `height > 0`；`left ≥ 0` 且 `top ≥ 0`；声明了 canvas 时 `right ≤ canvas.w` 且 `bottom ≤ canvas.h`；顺序任意（读入时排序） | 身体源像素矩形 `[x1,y1,x2,y2]`。`baseWidth/baseHeight/originX/originY` 全部由它推导 | `:62`、`:237-238`、`:289-311` |
| `head_box` | 4 个整数 | **必填** | 无 | 同 `body_box` | 头部源像素矩形 | `:63`、`:239-240` |
| `canvas` | 2 个正整数 | 可选 | `null`（由两个 box 的并集推导：`max(right)` × `max(bottom)`） | 必须是数组、恰好 2 项、都是整数、都 `> 0` | 源像素画布 `[w,h]` | `:65`、`:217-227`、`:103-107` |
| `type` | 字符串 | 可选 | `"skin"` | 必须 `== "skin"` | 包类型 | `:66`、`:198-199` |
| `facing` | 字符串 | 可选 | `"right"` | 只有 `"left"` / `"right"`；**其它值回落 `"right"`，不拒包**；比较前 `lowercase()` | 朝向。**代码中没有渲染效果**（见 §8） | `:67`、`:242-246` |
| `no_clone` | 布尔 | 可选 | `false` | 只认 JSON `true`/`false`，其它类型回落 `false` | 禁止分身。**代码中没有消费者**（会被写回，但无人读） | `:68`、`:272` |
| `integrity` | 字符串 | 可选 | `null` | `trim()` 后为空视同没写；也接受嵌套写法 `{"sha256":"…"}` | 内容摘要。**不影响同版本判定**（判重用的是安装时对 zip 算的 SHA-256，`SkinInstaller.kt:131`、`:185`） | `:70`、`:248-249` |
| `forms` | 数组 | 可选 | `0` | 只数 `items.size`；非数组记 0 | 多形态。**项数不进已装 manifest**，代码中没有消费者 | `:72`、`:274` |
| `voiceId` | 字符串 | 可选 | `null` | `trim()` 后为空视同没写；别名 `default_tts` | 包作者推荐的音色 id。装的时候写进登记簿 `SkinEntry`（不是 manifest），优先级：用户手动绑定 > 本字段 > 全局默认 | `:80`、`:277-278`、`SkinInstaller.kt:574` |
| `phrases` | 对象 | 可选 | 空表 | 见 §2.1 | 包自带台词（按状态） | `:85`、`:253-257` |
| `kind` | 字符串 | 可选 | 无 | 出现则必须 `== "content"` | 与 `type` 互为补充的类型标记 | `:201-203` |

**不要写、写了也会被丢掉或忽略的键**：

| 键 | 实际情况 |
|---|---|
| `baseWidth` / `baseHeight` / `originX` / `originY` | 不是输入字段。仅在 `canvas` 缺失时作为画布兜底来源被读（`SkinManifest.kt:230-234`），其余情况忽略；安装时会按 box 推导后重写 |
| `clips` | `SkinManifest` 不解析它，安装时会被丢弃（只有 `part.json` 的 `clips` 会被写进已装 manifest，`SkinInstaller.kt:532-534`） |
| `actions` / `frames` / `category` / `dir` | 都是 `part.json` / 已装 manifest 的字段，不是本包 `manifest.json` 的字段 |
| 任何自造键 | **安装时静默消失**：`SkinManifest.toJson` 只写它认识的键（`SkinManifest.kt:110-139`），安装层用它重写包内 manifest（`SkinInstaller.kt:543-544`），无日志、无提示 |

### 2.1 `phrases` 的约束（`SkinPhrases.kt`）

- 顶层必须是对象，否则 `phrases 必须是对象（{"idle": ["…"]}）`。
- 键必须 ∈ 可写台词的 10 个状态（`PhraseState.kt:72-73`）：`idle` `walk` `eat` `angry` `ramble` `menu` `weather` `companion` `drag` `click`。
  - `app` / `unlock` 是台词状态，但**不在可写集合**里 ⇒ 警告「这个状态下不能写台词」，该组忽略。
  - 其它名字 ⇒ 警告「不是台词状态名」，该组忽略。`COMMON_TYPOS` 只用于生成"你是不是想写 X"的提示，**不做别名映射**：`anger`→`angry`、`move`→`walk`、`family`→`companion`、`eat1`→`eat`、`angry1`→`angry`。
  - 未知键**只警告，不拒包**（本文档里"不拒收"只有两处：这里，和 `facing` 的未知值回落）。
- 值是字符串数组（否则 `phrases.<key> 必须是字符串数组`）；每项是字符串（否则 `phrases.<key>[<i>] 不是字符串`）。
- 每条先 `trim()`，**空串直接跳过**；`trim()` 后长度 `> 120` 拒收（`String.length`，UTF-16 码元）。
- 同状态内**先去重再计数**；`> 40` 拒收。
- 全包合计 `> 200` 条拒收；合计 UTF-8 字节 `> 16384` 拒收。
- 生效优先级（`PetOverlayService.kt:2559-2597`）：用户为这个形象写的台词 > 包自带 `phrases` > （仅内置形象）内置语料；第三方形象两级都空 ⇒ **沉默**。`ramble` 没写时退到该包的 `idle`。

---

## 3. `videos/manifest.json` 字段表

路径硬编码为包根下的 `videos/manifest.json`（`SkinCatalog.kt:374`），**JSON 对象**，只有 `actions` 一个有效键。

| 字段 | 类型 | 必填 | 默认 | 取值约束 | 语义 |
|---|---|---|---|---|---|
| `actions` | 对象 | **必填**（否则整段动作表被视为不存在） | 无 | 键是**目录名**，对应 `frames/<键>`，必须与真实目录名逐字符一致 | 动作表 |
| `actions.<键>.fps` | 数字 | 可选 | `24.0` | 有效值 `1.0..60.0`，超出或不写都回落 24 | 该段动画帧率 |
| `actions.<键>.group` | 字符串 | 可选 | 键本身 | 建议只用 §3.1 的九个词；其它值不报错，但永远轮不到它播 | 这段动作播在什么场合 |

解析细节：
- 值不是对象（或整个值写成 `null`）时，`fps` 取 24、`group` 取键名（`SkinCatalog.kt:388-393`）。
- 键对应的 `frames/<键>` 目录不存在、或目录里没有 `.webp` ⇒ 这段动作**静默跳过**。
- 整张动作表都读不出动作 ⇒ 安装**不会**报错，只在切换形象时失败（见 §6 末尾「装成功之后才可能出现的失败」）。

### 3.1 引擎必需组与兜底链（`SkinCatalog.kt:43-50`）

| 目标组 | 依次尝试的 group | 说明 |
|---|---|---|
| `idle` | `idle` | **必须至少有一段能落到这里**，否则整个形象被拒（`SkinCatalog.kt:271`） |
| `move` | `walk` → `move` → `idle` | 走路 |
| `turn` | `walk` → `turn` → `idle` | 换向 |
| `click` | `daze` → `click` → `idle` | 单击 |
| `drag` | `daze` → `drag` → `idle` | 拖动 |
| `eat` | `feed` → `eat` → `idle` | 进食 |

结论：**只要有一段 `group: "idle"` 的动作，六个组都能落地**；只写 `idle` 的包是完全合法的。

---

## 4. 校验规则（按代码执行顺序；任一不满足即停止，后面的不再执行）

阶段 A 在 UI 层（`ui/SkinCache.kt`），阶段 B–E 在 `skin/SkinZip.kt` → `SkinManifest.kt` → `skin/SkinInstaller.kt`。

### 阶段 A · 选文件后先复制到缓存

| # | 检查 | 不满足时的结果 |
|---|---|---|
| A1 | 复制的字节数 `≤ SKIN_CACHE_LIMIT_BYTES = 1024L*1024*1024`（1073741824） | 页面提示「这个形象包太大了，先在电脑上确认它是不是完整的一套」，**不进入安装** |
| A2 | 能打开并读完 | 页面提示「复制失败：文件读不出来，或包体超过 240MB」（`240MB` 是过期文案，真实上限见 A1） |

### 阶段 B · `SkinZip.inspect()`（只读 central directory，不解压）

| # | 检查 | 不满足时的结果 |
|---|---|---|
| B1 | 文件存在且 `length > 0` | `DSKIN_IO：读写文件失败：文件不存在：<name>` / `…：空文件` |
| B2 | 包体 `≤ maxZipBytes = 512L*1024*1024`（536870912） | `DSKIN_ENTRY_TOO_LARGE：单个文件超出体积上限：包体 <n>MB 超过 512MB` |
| B3 | 能被 `ZipFile` 打开 | `DSKIN_IO：读写文件失败：不是有效的 zip：<异常信息>` 或 `…：打不开压缩包：<异常类名>` |
| B4 | 逐条目：条目名非空 | `DSKIN_PATH_UNSAFE：包内含不安全的文件路径：空条目名` |
| B5 | 路径安全（`AssetLayout.isSafeRelative`：总长 `≤ 200`、每段 `≤ 96`、不以 `/` 或 `\` 开头、第 2 字符非 `:`、不含 `\`、不含 `<0x20` 与 `0x7F`、无空段/`.`/`..`） | `DSKIN_PATH_UNSAFE：包内含不安全的文件路径：<path 前 120 字>` |
| B6 | 同名条目只出现一次（目录的尾 `/` 去掉后比较） | `DSKIN_ENTRY_DUPLICATE：包内有重复条目：<path 前 120 字>` |
| B7 | 条目数：加到第 32769 条时拒（判据 `entries.size >= maxEntries`，`maxEntries = 32*1024`，**目录条目也计数**） | `DSKIN_TOO_MANY_ENTRIES：包内文件数量超出上限：超过 32768 个条目` |
| B8 | 文件条目扩展名：非空、不在黑名单、在白名单 `webp/png/jpg/jpeg/json/txt` 内（目录条目跳过） | `DSKIN_ENTRY_EXTENSION：包内含不允许的文件类型：无扩展名：<path>` / `…：夹带 .<ext>：<path>` / `…：不认识的 .<ext>：<path>` |
| B9 | 条目声明大小 `≥ 0` | `DSKIN_IO：读写文件失败：条目大小未知：<path>` |
| B10 | 单条 `≤ maxEntryBytes = 32L*1024*1024`（33554432） | `DSKIN_ENTRY_TOO_LARGE：单个文件超出体积上限：<path 前 80 字> 是 <n>MB，上限 32MB` |
| B11 | 累计解压量 `≤ maxExpandedBytes = 400L*1024*1024`（419430400） | `DSKIN_EXPANDED_TOO_LARGE：解压后总体积超出上限：解压后已超 400MB` |
| B12 | 根目录有 `manifest.json`（子目录里的不算） | `DSKIN_MANIFEST_MISSING：这个包里找不到根目录的 manifest.json：压缩包里没有 manifest.json` 或 `…：只找到 <子目录>/manifest.json，必须在根目录` |
| B13 | 仅当累计解压量 `> ratioFloorBytes = 16L*1024*1024` 时：`expanded / zipBytes ≤ maxRatio = 120`（整除） | `DSKIN_EXPANDED_TOO_LARGE：解压后总体积超出上限：压缩比 <n>x 超过 120x（疑似 Zip Bomb）` |

黑名单全文（命中即拒，`SkinZip.kt:311-316`）：`bin onnx apk dex so jar zip ogg mp3 wav flac m4a aac opus amr mid ttf otf woff woff2 html htm js mjs exe dll bat sh py`。

### 阶段 C · 读 manifest 文本（`SkinZip.readManifest`）

| # | 检查 | 不满足时的结果 |
|---|---|---|
| C1 | manifest 声明大小 `≤ maxManifestBytes = 256L*1024`（262144） | `DSKIN_ENTRY_TOO_LARGE：单个文件超出体积上限：manifest.json 有 <n>MB`（`mb()` 整除，256KB 会显示成 `0MB`） |
| C2 | 限量读取（边读边数，cap = 262144） | `DSKIN_ENTRY_TOO_LARGE：单个文件超出体积上限：manifest.json 超过 0MB`（同一个 `mb()` 取整问题） |
| C3 | UTF-8 解码并剥 BOM 后，首个非空白字符是 `{` 或 `[` | `DSKIN_ENTRY_MAGIC：文件头与扩展名不符：manifest.json 不是 JSON 文本` |

### 阶段 D · `SkinManifest.fromObject`（顺序即代码顺序）

| # | 检查 | 不满足时的结果 |
|---|---|---|
| D1 | JSON 能解析 | `DSKIN_MANIFEST_INVALID：manifest.json 不是合法的 JSON 对象：JSON 解析失败` |
| D2 | 根节点是对象 | `…：根节点不是对象` |
| D3 | `schema`（或别名）是整数 / 字符串整数 | `…：schema 不是整数` |
| D4 | `schema == 1` | `DSKIN_SCHEMA_UNSUPPORTED：不支持的包格式版本：schema=<n>` |
| D5 | `type`（缺省 `"skin"`）`== "skin"` | `DSKIN_TYPE_MISMATCH：这不是形象包：type=<值>` |
| D6 | `kind`（若有）`== "content"` | `DSKIN_TYPE_MISMATCH：这不是形象包：kind=<值>` |
| D7 | `id` 过 `isSafeId` | `DSKIN_MANIFEST_INVALID：manifest.json 不是合法的 JSON 对象：id 非法：'<id>'` |
| D8 | `version` 非空、`≤32`、无 `<0x20` 字符 | `…：version 非法：'<version>'` |
| D9 | `canvas`（若有）是 2 个正整数 | `DSKIN_CANVAS_INVALID：canvas 必须是两个正整数：canvas 含非整数` / `…：canvas=[<值>]` / `…：canvas 不是数组` |
| D10 | `body_box` → 存在 / 是数组 / 4 个整数 / 宽高 > 0 / 无负坐标 / 未超画布 | `DSKIN_BOX_MISSING：形象包缺少 body_box 或 head_box：缺少 body_box`、`…：body_box 不是数组`；`DSKIN_BOX_INVALID：body_box / head_box 数值非法：body_box 含非整数：<n> 项` / `…：body_box 需要 4 个数，实际 <n>` / `…：body_box 宽或高为 0：[…]` / `…：body_box 有负坐标：[…]` / `…：body_box 超出画布 <w>x<h>：[…]` |
| D11 | `head_box` 同上 | 同 D10，字段名换成 `head_box` |
| D12 | `phrases`（若有）见 §2.1 | `DSKIN_MANIFEST_INVALID：manifest.json 不是合法的 JSON 对象：phrases：<SkinPhrases 的原始原因>` |

`facing` / `no_clone` / `integrity` / `forms` / `voiceId` **不会产生任何失败**。

### 阶段 E · 安装层（`SkinInstaller`）

| # | 检查 | 不满足时的结果 |
|---|---|---|
| E1 | 能算出 zip 的 SHA-256 | `DSKIN_IO：读写文件失败：算不出包指纹` |
| E2 | 版本比较（同 id 已装时）：更高 → 要确认；更低 → 要确认且默认取消；相同 → 直接拒 | `DSKIN_ALREADY_EXISTS：已安装过这个版本的形象包：<id> <version> 已经装过了` / `…：<id> <version> 已存在但内容不同，请改版本号后重新打包`；`DSKIN_CONFIRM_UPDATE：确认更新到这个新版本吗：<旧> → <新>（<name>）`；`DSKIN_CONFIRM_DOWNGRADE：这是降级，确认要装这个旧版本吗：<旧> → <新>（默认取消）` |
| E3 | 可用空间 `≥ 解压量 × 1.5`（`SpaceBudget`，判据是 `available < required`） | `DSKIN_NO_SPACE：手机可用空间不足，装不下这个形象包：解压需要 <x.x> MB（已按 1.5 倍余量计），当前可用 <y.y> MB` |
| E4 | 每个条目落盘时：路径安全、边写边数 `≤ 32MB`、写入字节数 == central directory 声明 | `DSKIN_PATH_UNSAFE…`；`DSKIN_ENTRY_TOO_LARGE：…：<name 前 80> 实际超过 32MB`；`DSKIN_IO：读写文件失败：<name> 声明 <n> 实际 <m>` |
| E5 | 除根 `manifest.json` 与 `part.json` 之外的每个 payload 文件过 Magic Number：`webp` = `RIFF....WEBP`；`png` = `\x89PNG\r\n\x1a\n`；`jpg/jpeg` = `FF D8 FF`；`json` = 首个非空白字符是 `{` 或 `[`；`txt` = 永远通过 | `DSKIN_ENTRY_MAGIC：文件头与扩展名不符：文件头不对：<name 前 80>` |
| E6 | 写已装 manifest（`SkinManifest.toJson(extra)`，`extra` 含 `integrity`/`installedAt`/`fileCount`/`bytes`/`source`，有 `part.json` 时加 `clips`） | 见 E7 |
| E7 | staging → 原子替换 → 重算素材文件数；若清单声明了总帧数且实际更少 | `DSKIN_IO：读写文件失败：装出来的文件不完整：清单写着 <n> 帧，落盘只有 <m> 帧` |
| E8 | 任何未预期异常 | `DSKIN_IO：读写文件失败：<异常类名>: <message 前 120 字>` |

**用户看到的形式**：页面上是 `错误码：中文说明：具体原因`（`SkinImportScreen.kt:118`，`SkinIssue.message` 在 `SkinError.kt:88` 拼接）。
`detail` 为空时只有 `错误码：中文说明`。

---

## 5. 可照抄的示例

### 5.1 目录树（最小可运行）

```
example-pet/
├── manifest.json
├── videos/
│   └── manifest.json
└── frames/
    └── idle/
        ├── f_0001.webp
        ├── f_0002.webp
        └── f_0003.webp   ← 帧数不限；这里 3 帧只为示意，实际建议 ≥ 12
```

### 5.2 `manifest.json`（逐字）

```json
{
  "schema": 1,
  "id": "example-pet",
  "name": "示例小宠",
  "version": "1.0.0",
  "canvas": [1024, 1536],
  "body_box": [360, 760, 664, 1500],
  "head_box": [400, 360, 624, 760],
  "phrases": {
    "idle": ["我是示例小宠。"],
    "click": ["别戳我。"]
  }
}
```

| 行 | 内容 | 可改 | 改了会怎样 |
|---|---|---|---|
| 1 | `{` | 不能 | 必须是对象 |
| 2 | `"schema": 1` | 不能改成别的值 | 非 1 ⇒ `DSKIN_SCHEMA_UNSUPPORTED` |
| 3 | `"id": "example-pet"` | **必须改成你自己的** | 身份 = 安装目录名。非法字符整包拒收；`__builtin__` 拒收；`shenshen` 装上但列表不显示 |
| 4 | `"name": "示例小宠"` | 可 | 列表显示名；删掉则用 `id` |
| 5 | `"version": "1.0.0"` | 可，更新时必须升 | 同 id 同版本 ⇒ `DSKIN_ALREADY_EXISTS`；更大 ⇒ 要确认；更小 ⇒ 要确认且默认取消 |
| 6 | `"canvas": [1024, 1536]` | 可，**应等于帧图片像素尺寸** | 代码不校验真实图片尺寸；写错不拒包，但裁切/位置错位 |
| 7 | `"body_box": [360, 760, 664, 1500]` | 可 | 决定贴地锚点与体型分母；负坐标/零宽高/超画布 ⇒ `DSKIN_BOX_INVALID` |
| 8 | `"head_box": [400, 360, 624, 760]` | 可 | 与 body 一起决定初始外壳；缺失 ⇒ `DSKIN_BOX_MISSING` |
| 9-12 | `"phrases": {…}` | 可整段删 | 超限整包拒收；未知状态名只警告 |

### 5.3 `videos/manifest.json`（逐字）

```json
{
  "actions": {
    "idle": { "fps": 24, "group": "idle" }
  }
}
```

| 行 | 内容 | 可改 | 改了会怎样 |
|---|---|---|---|
| 2 | `"actions"` | 名字不能改 | 改了等于没有动作表 ⇒ 装得上、切不过去 |
| 3 | `"idle"`（键） | 可，但**必须等于 `frames/` 下的目录名** | 与目录不一致 ⇒ 这段动作静默消失；一段都不剩 ⇒ 整个形象被拒 |
| 3 | `"fps": 24` | 可 | 只接受 1～60；其它值回落 24 |
| 3 | `"group": "idle"` | 可 | 用 `idle`/`walk`/`move`/`turn`/`click`/`daze`/`drag`/`eat`/`feed`；其它值不报错但永远不播 |

### 5.4 帧图规格

WebP、带 alpha；尺寸等于 `canvas`；每帧大小一致；文件名含序号（`f_0001.webp` 起）；
单帧 `≤ 32MB`；同一目录下所有 `.webp` 都会进这段动画。

---

## 6. 失败清单（本文范围内的 `SkinResult.Fail` 全量文案，供生成后自检）

范围说明：分卷/增补卷（带 `part.json`）专属的三条文案不在本文范围 —— `这个包的动作不完整——…`、`这一卷的文件不完整：…`、`这是增补包（…），请先装主包再装它`。

`mb(n)` = `n / (1024*1024)` 整除后拼 `MB`（`SkinZip.kt:295`）；`<x.x> MB` = `String.format("%.1f MB", …)`（`SpaceBudget.kt:76-77`）。

| 码 | message（`中文` 或 `中文：detail`） | 触发条件 |
|---|---|---|
| `DSKIN_MANIFEST_MISSING` | `这个包里找不到根目录的 manifest.json：压缩包里没有 manifest.json` | 根目录没有 `manifest.json`，子目录里也没有 |
| `DSKIN_MANIFEST_MISSING` | `这个包里找不到根目录的 manifest.json：只找到 <路径>/manifest.json，必须在根目录` | `manifest.json` 在子目录里 |
| `DSKIN_MANIFEST_INVALID` | `manifest.json 不是合法的 JSON 对象：JSON 解析失败` | JSON 语法错误 / 空文件 |
| `DSKIN_MANIFEST_INVALID` | `manifest.json 不是合法的 JSON 对象：根节点不是对象` | 顶层是数组/字符串/数字 |
| `DSKIN_MANIFEST_INVALID` | `manifest.json 不是合法的 JSON 对象：schema 不是整数` | `schema` 是 `1.5`、`"abc"`、对象等 |
| `DSKIN_MANIFEST_INVALID` | `manifest.json 不是合法的 JSON 对象：id 非法：'<id>'` | 空、>64、`.`/`..`、以 `.` 开头、含 `/` `\`、含控制字符、第 2 字符是 `:`、等于 `__builtin__` |
| `DSKIN_MANIFEST_INVALID` | `manifest.json 不是合法的 JSON 对象：version 非法：'<v>'` | 空、>32 字符、含 `<0x20` 字符 |
| `DSKIN_MANIFEST_INVALID` | `manifest.json 不是合法的 JSON 对象：phrases：<原因>` | 任一台词规则失败（见 §2.1） |
| `DSKIN_SCHEMA_UNSUPPORTED` | `不支持的包格式版本：schema=<n>` | `schema != 1` |
| `DSKIN_TYPE_MISMATCH` | `这不是形象包：type=<值>` | `type` 不是 `skin` |
| `DSKIN_TYPE_MISMATCH` | `这不是形象包：kind=<值>` | `kind` 存在且不是 `content` |
| `DSKIN_CANVAS_INVALID` | `canvas 必须是两个正整数：canvas 含非整数` | `canvas` 数组里有非整数 |
| `DSKIN_CANVAS_INVALID` | `canvas 必须是两个正整数：canvas=[…]` | 项数 ≠ 2 或有 ≤ 0 的值 |
| `DSKIN_CANVAS_INVALID` | `canvas 必须是两个正整数：canvas 不是数组` | `canvas` 是字符串/对象 |
| `DSKIN_BOX_MISSING` | `形象包缺少 body_box 或 head_box：缺少 <字段>` | 字段缺失或为 `null` |
| `DSKIN_BOX_MISSING` | `形象包缺少 body_box 或 head_box：<字段> 不是数组` | 字段不是数组 |
| `DSKIN_BOX_INVALID` | `body_box / head_box 数值非法：<字段> 含非整数：<n> 项` | 数组里有非数字 / 非整数 |
| `DSKIN_BOX_INVALID` | `body_box / head_box 数值非法：<字段> 需要 4 个数，实际 <n>` | 项数 ≠ 4 |
| `DSKIN_BOX_INVALID` | `body_box / head_box 数值非法：<字段> 宽或高为 0：[…]` | 归一化后宽或高为 0 |
| `DSKIN_BOX_INVALID` | `body_box / head_box 数值非法：<字段> 有负坐标：[…]` | `left < 0` 或 `top < 0` |
| `DSKIN_BOX_INVALID` | `body_box / head_box 数值非法：<字段> 超出画布 <w>x<h>：[…]` | 声明了 canvas 且 `right > w` 或 `bottom > h` |
| `DSKIN_PATH_UNSAFE` | `包内含不安全的文件路径：空条目名` | 条目名为空/全空白 |
| `DSKIN_PATH_UNSAFE` | `包内含不安全的文件路径：<path 前 120>` | `..`、绝对路径、反斜杠、控制字符、空段、单段 >96、总长 >200 |
| `DSKIN_ENTRY_DUPLICATE` | `包内有重复条目：<path 前 120>` | 同名条目出现两次 |
| `DSKIN_TOO_MANY_ENTRIES` | `包内文件数量超出上限：超过 32768 个条目` | 条目数（含目录）>32768 |
| `DSKIN_ENTRY_TOO_LARGE` | `单个文件超出体积上限：包体 <n>MB 超过 512MB` | zip >512MiB |
| `DSKIN_ENTRY_TOO_LARGE` | `单个文件超出体积上限：<path 前 80> 是 <n>MB，上限 32MB` | 单条未压缩 >32MiB |
| `DSKIN_ENTRY_TOO_LARGE` | `单个文件超出体积上限：<name 前 80> 实际超过 32MB` | 落盘时边写边数超 32MiB（central directory 撒谎） |
| `DSKIN_ENTRY_TOO_LARGE` | `单个文件超出体积上限：manifest.json 有 <n>MB` | manifest >256KiB（`n` 整除成 MB） |
| `DSKIN_ENTRY_TOO_LARGE` | `单个文件超出体积上限：manifest.json 超过 0MB` | 限量读取时超 cap（同一个取整问题） |
| `DSKIN_EXPANDED_TOO_LARGE` | `解压后总体积超出上限：解压后已超 400MB` | 累计解压 >400MiB |
| `DSKIN_EXPANDED_TOO_LARGE` | `解压后总体积超出上限：压缩比 <n>x 超过 120x（疑似 Zip Bomb）` | 解压 >16MiB 且 `expanded/zipBytes > 120` |
| `DSKIN_ENTRY_EXTENSION` | `包内含不允许的文件类型：无扩展名：<path>` | 文件条目没有扩展名 |
| `DSKIN_ENTRY_EXTENSION` | `包内含不允许的文件类型：夹带 .<ext>：<path>` | 命中黑名单 |
| `DSKIN_ENTRY_EXTENSION` | `包内含不允许的文件类型：不认识的 .<ext>：<path>` | 不在白名单 |
| `DSKIN_ENTRY_MAGIC` | `文件头与扩展名不符：manifest.json 不是 JSON 文本` | manifest 首个非空白字符不是 `{` / `[` |
| `DSKIN_ENTRY_MAGIC` | `文件头与扩展名不符：文件头不对：<name 前 80>` | webp/png/jpg 文件头与扩展名不符（json 也查首个非空白字符） |
| `DSKIN_ALREADY_EXISTS` | `已安装过这个版本的形象包：<id> <version> 已经装过了` | 同 id 同版本，且 zip 指纹相同 |
| `DSKIN_ALREADY_EXISTS` | `已安装过这个版本的形象包：<id> <version> 已存在但内容不同，请改版本号后重新打包` | 同 id 同版本但 zip 指纹不同 |
| `DSKIN_CONFIRM_UPDATE` | `确认更新到这个新版本吗：<旧> → <新>（<name>）` | 同 id 更高版本（不是失败，是需要确认） |
| `DSKIN_CONFIRM_DOWNGRADE` | `这是降级，确认要装这个旧版本吗：<旧> → <新>（默认取消）` | 同 id 更低版本（默认取消） |
| `DSKIN_NO_SPACE` | `手机可用空间不足，装不下这个形象包：解压需要 <x.x> MB（已按 1.5 倍余量计），当前可用 <y.y> MB` | 可用空间 < 解压量×1.5 |
| `DSKIN_IO` | `读写文件失败：文件不存在：<name>` / `…：空文件` | 缓存文件缺失/为 0 字节 |
| `DSKIN_IO` | `读写文件失败：不是有效的 zip：<异常信息>` / `…：打不开压缩包：<异常类名>` | 不是 zip |
| `DSKIN_IO` | `读写文件失败：条目大小未知：<path>` | 条目声明大小为负 |
| `DSKIN_IO` | `读写文件失败：算不出包指纹` | 读 zip 做 SHA-256 失败 |
| `DSKIN_IO` | `读写文件失败：<name> 声明 <n> 实际 <m>` | 解压出的字节数与声明不一致 |
| `DSKIN_IO` | `读写文件失败：建不了临时目录：<path>` | 建不了 staging |
| `DSKIN_IO` | `读写文件失败：装出来的文件不完整：清单写着 <n> 帧，落盘只有 <m> 帧` | 已装 manifest 有 `clips[].frames` 且实际帧更少（普通包不会触发） |
| `DSKIN_IO` | `读写文件失败：<异常类名>: <message 前 120>` | 未预期异常 |

`SkinPhrases` 的原始原因（会拼进 `phrases：` 后面）：

| 原文 |
|---|
| `phrases 必须是对象（{"idle": ["…"]}）` |
| `phrases.<key> 必须是字符串数组` |
| `phrases.<key>[<i>] 不是字符串` |
| `phrases.<key>[<i>] 长 <n> 字，超过上限 120` |
| `phrases.<key> 有 <n> 条，超过每个状态 40 条的上限` |
| `台词共 <n> 条，超过全包 200 条的上限` |
| `台词共 <n> 字节，超过全包 16384 字节的上限` |

**装成功之后才可能出现的失败（不在 `SkinResult.Fail` 里）**：形象装进登记簿了，但 `SkinCatalog.build` 拒绝它 —— 用户点「设为使用」时收到 Toast「切换失败，已退回原形象」。触发条件：没有 `frames/` 下能被 `videos/manifest.json` 对上的动作、动作目录里没有 `.webp`、已装 manifest 读不出来、存在上次导入中断留下的标记。日志里有 `SkinCatalog: skin rejected id=… reason=…`。

---

## 7. 用户可见文案（UI 层，不是 `SkinResult.Fail`）

| 场景 | 原文 | 来源 |
|---|---|---|
| 选中文件后复制中 | `正在把包复制到缓存…` | `strings.xml:206` |
| 安装中 | `安装中…（%1$s）`（`%1$s` = 缓存文件名） | `SkinImportScreen.kt:69` |
| 成功 | `已安装：%1$s %2$s，%3$d 个文件`（名字、版本、素材文件数） | `SkinImportScreen.kt:77-82` |
| 成功但有台词警告 | `导入成功。有 %1$d 条提示：%2$s`（最多列 2 条，多则加「等 N 条」） | `SkinImportScreen.kt:83-99` |
| 搬运超 1GB | `这个形象包太大了，先在电脑上确认它是不是完整的一套` | `strings.xml:209` |
| 读不出文件 | `复制失败：文件读不出来，或包体超过 240MB` | `strings.xml:207` |
| 切换失败 | `切换失败，已退回原形象` | `PetOverlayService.kt:3668` |
| 列表一行 | `<name> <version>` + `<n> 个文件 · <size>` | `SkinList.kt:65`、`:81-88` |

---

## 8. 代码中没有（生成时不要发明）

- **封面 / 图标 / 预览图字段**：没有。列表只显示名字、版本、素材文件数、体积。
- **图片以外的素材**：音频、字体、脚本、可执行、嵌套 zip 全在黑名单里，命中即整包拒收。
- **音频 / 语音台词**：台词只有文本。唯一和声音有关的字段是 `voiceId`（音色包 id）。
- **逐帧时长 / 关键帧表**：只有整段一个 `fps`。
- **`no_clone` 的行为**：只解析并写回，全代码无读取点。
- **`facing` 的行为**：只存进登记簿，渲染朝向由 `PetEngine.facingRight`（速度方向）决定。
- **`forms` 的行为**：只数项数，且不写回已装 manifest。
- **`integrity` 对判重的作用**：判重只用安装器对 zip 算的 SHA-256；本字段无影响。
- **`clips` / `actions` 写在根 `manifest.json`**：会被丢弃（根 manifest 由应用重写）。
- **多画布 / 多尺寸 / 分层 / 骨骼 / 换装图层**：没有。
- **把素材打成 `.dshskin.zip` 的导出工具 / 素材生成脚本**：没有；仓库里只有导入端。
- **`.dshskin.zip` 的官方 spec 校验器 CLI**：没有；校验只在导入时发生。

---

## 9. 生成前自检 checklist（可机械执行）

1. `manifest.json` 是 zip 的**第一层**条目（不在任何子目录），且文件名逐字为 `manifest.json`。
2. `manifest.json` 以 UTF-8 保存，能被 JSON 解析器解析；`videos/manifest.json` 同样。
3. `schema == 1`；`id` 通过：非空、`≤64`、不以 `.` 开头、不含 `/` 与 `\` 与 `<0x20`/`0x7F`、第 2 字符非 `:`、不等于 `__builtin__`、不等于 `shenshen`。
4. `version` 非空且 `≤32` 字符。
5. `body_box` / `head_box` 各 4 个整数，宽、高均 >0，`left/top ≥ 0`，若写了 `canvas` 则 `right ≤ w`、`bottom ≤ h`。
6. `canvas` 若写，就是 2 个正整数，且等于帧图片实际像素尺寸。
7. `videos/manifest.json` 的每个键都对应一个已存在的 `frames/<同名目录>`，目录里至少 1 个 `.webp`，且至少有一段 `group` 能落到 `idle`。
8. 全部文件扩展名 ∈ `webp/png/jpg/jpeg/json/txt`；无同名重复条目；素材帧全是真 WebP（文件头 `RIFF....WEBP`）。
9. 体积：zip `≤512MB`、单条 `≤32MB`、解压总量 `≤400MB`、条目（含目录）`≤32768`、`manifest.json` `≤256KB`。
10. `phrases`：键 ⊆ `idle walk eat angry ramble menu weather companion drag click`；每状态 ≤40 条；单条 ≤120 字；合计 ≤200 条且 UTF-8 ≤16384 字节。
