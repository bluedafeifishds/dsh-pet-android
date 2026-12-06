# 音色包（TTS 模型包）制作与导入指南

代码基线：本仓库提交 `e537607`（2026-12-03）。本文的每一个文件名、上限与提示语都逐条对照过代码
（路径相对 `android/app/src/main/java/com/bigfish/dshpet`），完整字段/常量清单见
[`MAKER-FIELDS-AND-LIMITS.md`](MAKER-FIELDS-AND-LIMITS.md) 第 5 节。
给 AI 读者/生成器的版本见 [`MAKER-VOICE-PACK.AI.md`](MAKER-VOICE-PACK.AI.md)。

## 0. 三行说明

1. 音色包就是一个目录（打成 zip，或直接选文件夹），里面放 **`model.onnx` + `lexicon.txt` + `tokens.txt`**
   三个文件；导入后由应用自带的 VITS 引擎直接加载，不需要转换。
2. 听到什么声音**完全由你给的 `model.onnx` 决定**；应用只带一个固定的内置兜底音色，
   不提供任何可下载音色，也**没有应用内下载入口**。
3. 界面上"装好了"只代表三个文件都在；**能不能出声是另一套判据**，两者并不一致（见第 6 节）。

---

## 1. 前置：你需要准备什么

### 1.1 三个必需文件

| 文件名（必须逐字一致） | 作用 | 格式 |
|---|---|---|
| `model.onnx` | VITS 声学模型，决定音色与采样率 | ONNX 图，输入名固定为 `x` / `x_length` / `noise_scale` / `length_scale` / `noise_scale_w` / `sid`，输出是三维 float 张量（代码取 `[0][0]` 当波形，`VitsZhEngine.kt:117-140`） |
| `tokens.txt` | 音素 → 整数 id 的表 | 纯文本，一行一个 `音素 id`（空格分隔、至少两列），引擎按第 2 列取整数（`VitsZhEngine.kt:386-396`） |
| `lexicon.txt` | 词 → 音素序列的表（中文 G2P 用最长 6 字匹配） | 纯文本，一行一个 `词 音素1 音素2 …`（空格分隔）；词条里只要有 tokens 表里没有的音素，**整条会被丢掉**（`VitsZhEngine.kt:398-418`） |

文件名**大小写敏感**：导入时只按后缀 `.onnx` / `.bin` / `.json` / `.txt` / `.wav` 收文件
（`TtsModelStore.kt:74-76`），而引擎是按字面量读 `model.onnx`、`lexicon.txt`、`tokens.txt`
（`VitsZhEngine.kt:339-340`、`:351`）。`Model.onnx`、`token.txt`、`tokens.TXT` 都不会被认出来。

### 1.2 这些文件从哪来

- **作者发布过的那个 zip**：代码注释里记录了唯一一条官方直链与资产事实
  （`ui/page/VoicePage.kt:157-176`）：`feiyu-voice-v1.0.0.zip`，41,921,455 字节，
  sha256 `52be1382191cfdec8249473a1f3d6159aeb81731953e7fc42b580f78845602f1`。
  **但同一段注释写明：解压出的三个文件与 APK 内置音色 md5 完全相同，下载它等于把内置再装一份，
  不会得到不同音色。** 本次核对没有联网验证该链接现在是否还能下载。
- **你自己/别人导出的、签名匹配的 VITS 中文模型** + 它配套的两份词表。这是真正能换音色的路子，
  但门槛在模型侧：输入名对不上、词表格式不对，都会静默降级回内置音色。
- **仓库里没有导出/转换工具**：`tools/` 下只有帧序列与内存探针脚本，代码注释提到的
  `tools/shrink_onnx.py`、`tools/export_features.py` 在当前仓库中不存在（已搜过）。
- **许可问题只能你自己确认**：代码注释称内置模型是 `vits-zh-aishell3.int8.onnx`（Apache-2.0，
  `VitsZhEngine.kt:23-25`），但仓库的 `THIRD_PARTY_NOTICES.md`、APK 里的 `assets/NOTICE.txt`
  与 `assets/THIRD_PARTY_NOTICES.md` **都没有音色模型的条目**。本文不替你确认任何第三方模型的许可证。

### 1.3 不支持什么

- 只有三种布局会被认（第 4 节）；而且判定有先后：**目录里只要出现 `model.onnx`，就只按 VITS 三文件处理**，
  你同时放的四图文件不会被使用（`TtsModelStore.kt:155`）。
- 不吃训练产物：`.pth` / `.ckpt` / `.pt` / `.npy` / `.tar` / `.7z` / `.rar` 都不在落盘白名单里，
  会被**静默丢弃**（不报错、也不提示）。
- 不吃加密 zip、分卷 zip（`ZipInputStream` 逐条读，这类包的具体报错未在此仓库验证）。
- 文件夹导入只复制**所选目录第一层**的白名单文件，子目录里的文件不会进来（`TtsModelStore.kt:465-483`）。
- 同一时间只能有一个"用户导入"的包：界面上两个入口都用固定 id `imported`
  （`ui/TtsModelSection.kt:128`、`:135`），再次导入会覆盖旧的。
- 应用内没有音色包下载入口：`VoicePackDownloadSection` 没有被任何页面渲染，`VoicePackDownloader`
  只被 `adb` 调试直通使用（`ui/page/VoicePage.kt:88-93`）。
- 没有"设置全局音色"的界面入口：`VoiceBindingStore.setGlobal` 没有任何调用点，
  全局那一档实际只显示"自动"（`tts/VoiceBinding.kt:92-95`）。

---

## 2. 一步步做

### 第 1 步：准备三个文件

把 `model.onnx`、`lexicon.txt`、`tokens.txt` 放在同一个文件夹里，先在本机确认：

- `model.onnx` 能用 ONNX Runtime 打开（用桌面端 onnxruntime 跑一次 `InferenceSession` 最稳）；
- `tokens.txt` 每行是 `音素 id`，`lexicon.txt` 每行的每个音素都能在 `tokens.txt` 里找到；
- 三个文件名全小写、扩展名不多不少。

### 第 2 步：摆目录、打包

压缩包**根目录直接放这三个文件**，不要在外面再套一层文件夹：

```
voicepack.zip
├── model.onnx
├── lexicon.txt
└── tokens.txt
```

这一步不是"风格问题"，是硬要求。代码里 `findModelRoot()` 名义上支持"找最浅一层含
`manifest.json` 或 `model.onnx` 的目录"（`TtsModelStore.kt:524-532`），但紧接着的
`installFrom()` 用 `source.parentFile` 当模型根（`:494-497`）—— 如果模型根是
`tts_models/.staging-imported/pack`，目标目录就会变成 `tts_models/.staging-imported/imported`，
而列表会跳过以 `.` 开头的目录（`:142`）。结果是**提示"导入成功"、列表里什么都没有**。
这一段是静态推导（未在真机复现），但路径由代码决定，别赌。

### 第 3 步：导入

设置 → **音色管理** → 卡片「导入音色包」：

- 点「选择 .zip 文件」选压缩包；或点「选择文件夹」直接选第 1 步那个目录。
- 成功后提示：`导入成功：41MB`，并跟一句「导入成功！已自动加载完毕，直接点台词就能听到新音色。」
  或「导入成功！下次说话时会自动加载新音色。」（取决于 `:tts` 当前状态）。
- 失败后提示：`导入失败：<原因>`，原因原文见第 5 节与第 7 节。

注意：**导入失败也可能留下一条"文件不完整"的包**，而且如果失败发生在"已经开始往目标目录搬文件"
之后，原来那个 `imported` 包已经被删掉了（`TtsModelStore.kt:497-499` 先删目标再拷）。
所以重装前最好先确认新包是好的。

### 第 4 步：选用

导入的包不会自动"绑定"给某个形象，去 **形象管理 → 某个形象 → 音色绑定** 里选它。
弹窗里它显示为「已导入的音色包 · 41MB · imported」——不显示包自己的名字，这是代码现状
（`ui/VoiceBindDialog.kt:45-53`）；包名只出现在音色管理页的列表里。

不绑也能用：`:tts` 会在所有**完整**的包里挑一个，规则是"名字排序 + 优先 `builtin`"
（`TtsService.kt:291-317`）。因为导入的目录名固定是 `imported`，只有它一个时就是它。
但只要你给某形象绑过别的，就按绑定优先。

另外：如果配置了「网页端 TTS 接口」，它在优先级上**高于**你导入的包
（`TtsService.kt:203-208`），这时怎么导都不会用你的包。

### 第 5 步：试听

同一个卡片里点「试听一句」，合成的是固定台词「你好呀，我是大肥鱼」（`ui/TtsModelSection.kt:41`）：

- 成功：`已生成 probe-<时间戳>.wav（N 字节，耗时 M ms），正在播放`，音频落在
  `files/audio/probe-*.wav`；
- 失败：`试听失败：引擎未就绪或合成失败`（这句是写死的，不含具体原因）。

**试听成功不等于"用的是你的包"**：外部包加载失败时服务会自动降级到内置音色（甚至最后一级的
440Hz 提示音，"假引擎"），照样能生成一段音频。要确认到底用的谁，看第 8 节的 logcat。

### 第 6 步：失败怎么自查

按这个顺序看：

1. 列表里那一行显示的是体积，还是「文件不完整，请重新导入」；
2. 状态行写的是「当前使用：已导入的音色包（NMB）」还是「当前使用：极简内置音色」；
3. logcat 里有没有 `using imported vits pack: imported`（真的用上了）还是
   `imported vits pack not loadable (imported), falling through`（加载失败、已降级）。

---

## 3. 一个最小可用音色包的完整目录树

```
voicepack.zip                        ← 根目录就是模型目录，别套文件夹
│
├── model.onnx                       ← 必需。声学模型本体；音色、8kHz 采样率都来自它。
│                                      输入 x / x_length / noise_scale / length_scale /
│                                      noise_scale_w / sid，输出三维 float 张量（取 [0][0]）。
│                                      说话人在代码里写死 0（VitsZhEngine.kt:264），
│                                      换说话人必须换模型，包里改不了。
├── lexicon.txt                      ← 必需。词→音素表。缺它 = 不能把汉字切音素。
└── tokens.txt                       ← 必需。音素→id 表。缺它 = 音素无法变成模型输入。
```

可选的附加文件（**都不影响出声**，别指望它们改音色）：

| 文件 | 作用 | 不写会怎样 |
|---|---|---|
| `manifest.json` | 只用于列表里显示包名：用正则取第一个 `"name":"…"`（1..60 字，`TtsModelStore.kt:197-207`） | 列表名回落成目录名 `imported` |
| 其它 `.onnx` / `.bin` / `.wav` / `.txt` / `.json` | 会被原样导入并计入体积，VITS 引擎**不读**它们 | 无影响，只占空间 |

两个坑：

- 给 VITS 包写 `manifest.json` 时**不要写 `"layout": "hybrid-addon"`**：那会被 `mergeAddon()`
  当成 GPT 增补包去合并（`TtsModelStore.kt:316-355`），而 VITS 包里没有
  `vocals_e20_s400_v2Pro.onnx`，于是直接报「还没有大肥鱼单体模型」。
- 包里**不要混进其它布局的触发文件**：四图/单体包一旦出现 `model.onnx`，判定就直接走 VITS 三文件
  分支，四图文件全部被忽略（`TtsModelStore.kt:155-161`）；反过来，没有 `model.onnx` 时混进
  `vocals_e20_s400_v2Pro.onnx`，四图包会被判成单体包。

体积参考（APK 内置那套，`ui/TtsModelSection.kt:432-439` 注释里记的实测值）：
`model.onnx` 39,870,124 B、`lexicon.txt` 2,042,943 B、`tokens.txt` 1,671 B，合计约 41.9MB。

---

## 4. 代码还认的另外几种布局（做包不必用）

判定顺序是 VITS → 单体 → 四图（`TtsModelStore.check()`，`TtsModelStore.kt:151-184`）：

| 布局 | 触发条件 | 必需文件 |
|---|---|---|
| **VITS 音色包**（本文） | 目录里有 `model.onnx` | `model.onnx` + `lexicon.txt` + `tokens.txt` |
| 单体包 | 有 `vocals_e20_s400_v2Pro.onnx`，且没有完整 GPT 三图 | 单图 + `reference.wav` |
| 混合模式 | 单图 + GPT 三图（`dfy_t2s_encoder/fsdec/sdec`）都在 | 三图 + `cpu_enc.bin` + `gpt_shared.bin` + 单图 + `ssl.onnx` + `reference.wav` |
| 四图通用包 | 以上都不成立 | `manifest.json` + `dfy_t2s_encoder.onnx` + `dfy_t2s_fsdec.onnx` + `dfy_t2s_sdec.onnx` + `dfy_vits.onnx` + 权重（三段 `cpu_enc.bin`/`gpt_shared.bin`/`vits_weights.bin`，或旧的单个 `shared_weights.bin`） |

后三种布局（单体 / 混合 / 四图）都要一份 16-bit PCM 的 `reference.wav`（采样率不是 32kHz 会被重采样，
多声道只取第 0 声道，`TtsPipeline.kt:365-398`）；四图包除此之外还必须带 `ssl.onnx` 与 `manifest.json`
才算真能跑 —— 详见第 6 节。

---

## 5. 上限：全部是"整包拒收"，代码里没有"截断"

| 检查项 | 阈值（代码里的值） | 超限时用户看到 |
|---|---|---|
| 可用空间（**只有** zip 导入会查） | 需求 = max(包体 ÷ 10 × 16, **1600MB**)（`TtsImportGuard.kt:33-37`），比较方式是 `free in 1 until need`（`TtsModelStore.kt:412`） | `导入失败：空间不足：需要 1600MB，可用 812MB` |
| 单个条目解压后 | **600MB** = 629,145,600 B（`TtsModelStore.kt:68`） | `导入失败：条目过大：model.onnx` |
| 整包解压后累计 | **2048MB** = 2,147,483,648 B（`TtsModelStore.kt:71`） | `导入失败：整包过大：超过 2048MB` |
| 解压后找不到模型根 | 根目录既无 `manifest.json` 也无 `model.onnx`，且 3 层内都没有 | `导入失败：压缩包里找不到语音模型（manifest.json 或 model.onnx）` |
| 装完仍缺必需文件 | 见第 6 节 | `导入失败：模型不完整：<缺的文件清单>` |
| `layout: hybrid-addon` 增补包找不到宿主 | 必须有含 `vocals_e20_s400_v2Pro.onnx` 的目录 | `导入失败：还没有大肥鱼单体模型：请先点「解压并启用」内置音色` |

要点：

- **三道大小闸（空间 / 条目 / 总量）都是整包拒收**：抛异常 → 删掉 staging → 返回失败，
  不会"只导入前面一部分"。代码里没有任何截断逻辑。
- **空间门槛有 1600MB 地板**：小于约 1000MB 的包，需求恒为 1600MB。一个 42MB 的音色包同样要求
  1.6GB 可用空间，这是最容易白折腾的一条。拿不到包大小时按 1000MB 估算，结果一样是 1600MB。
- **文件夹导入不查空间**：`importTree` 里没有 `requiredFreeBytes` 调用（`TtsModelStore.kt:456-491`），
  空间不够会在复制到一半时报 `导入失败：<异常类名/消息>`。
- 这里**没有**条目数上限、也没有压缩比（zip bomb）上限 —— 那是形象包的规矩
  （见 [`MAKER-FIELDS-AND-LIMITS.md`](MAKER-FIELDS-AND-LIMITS.md) 第 2.3 节），不要套到音色包上。
- `TtsImportGuard.PER_ENTRY_LIMIT`（同样是 600MB，`TtsImportGuard.kt:15`）**代码里定义了但没有调用点**，
  真正生效的是 `TtsModelStore.MAX_ENTRY_BYTES`。两者同值，别以为是两个不同的阈值。
- 被**静默丢弃**（不报错、不算拒收）的东西：白名单外的扩展名、目录条目、名称含 `..`、
  以 `/` 或 `\` 开头、含 `:` 的条目（`TtsImportGuard.kt:46-52`）、模型根下的子目录。

---

## 6. 两套判据：界面说"装好了" ≠ 真的能出声

代码里同时存在两套"齐不齐"的判断，它们**不是同一套**：

| | `TtsModelStore.check()`（列表/状态行用） | `TtsPipeline.missingFiles()`（合成前用） |
|---|---|---|
| 四图包是否要求 `ssl.onnx` | **不要求** | **要求** |
| 四图包是否要求 `reference.wav` | **不要求** | **要求** |
| 四图包是否要求 `manifest.json` | 要求 | 要求 |
| 谁决定"能不能出声" | 只决定"列表里算不算完整、能不能被选中" | 决定管线 `ready`，进而决定引擎能不能建起来 |

具体到代码：`check()` 的四图分支只查 `manifest.json` + 四张图 + 权重（`TtsModelStore.kt:176-183`）；
`missingFiles()` 的四图分支多查 `ssl.onnx`、`reference.wav`（`TtsPipeline.kt:242-248`），
`OnnxTtsEngine` 在构造时也手动补上这两个（`OnnxTtsEngine.kt:38-53`）。

于是会出现这条链：

1. 包里有 manifest + 四图 + 权重，但**没有** `ssl.onnx` / `reference.wav`；
2. 列表判定 complete，状态行变成「当前使用：已导入的音色包（1376MB）」，音色绑定弹窗也能选到它；
3. `:tts` 真去加载时 `OnnxTtsEngine` 报 `缺文件：ssl.onnx、reference.wav`，引擎建不起来；
4. 服务静默降级到内置音色（`TtsService.kt:232-248`），你听到的是 8kHz 内置音色，
   而界面上一切正常。

**所以以 `missingFiles()` 为准**（等价地：看 `:tts` 的 logcat 有没有
`using imported vits pack` / `using onnx`，还是 `falling through to builtin`）。

VITS 音色包是另一条路径：它根本不用 `TtsPipeline`，判据是
`check()` 的 VITS 分支（三个文件在）+ `VitsZhEngine` 能不能真加载
（词表非空、`model.onnx` 能建 session，`VitsZhEngine.kt:337-354`）。
所以 VITS 包也可能"文件都在、界面完整、加载失败"——词表格式不对、ONNX 签名不对都会这样，
而且**没有任何用户可见的报错**，只有 logcat。

缺文件时你实际会看到什么：

- 已装目录缺件：列表里那一行只写「文件不完整，请重新导入」，**不告诉你缺哪个**
  （`ui/TtsModelSection.kt:223-235`；`describe()` 里的「缺文件：…」只出现在 `:tts` 的
  status 串和 logcat 里，界面没有渲染它）；
- 导入当场就缺件：toast 会写全 `导入失败：模型不完整：lexicon.txt、tokens.txt`。

---

## 7. 常见错误：现象 → 原因 → 怎么改

| # | 现象 | 原因 | 怎么改 |
|---|---|---|---|
| 1 | `导入失败：模型不完整：tokens.txt`（或 `lexicon.txt`） | 文件名不对：大小写不匹配、扩展名写成 `.TXT`、写成 `token.txt` | 三个文件名逐字改成 `model.onnx` / `lexicon.txt` / `tokens.txt` |
| 2 | 导入的是 VITS 三件套，报错却说缺 `manifest.json` 和 `dfy_*.onnx` | `model.onnx` 没落在模型根（套了子目录，或被 `isModelFileName` 过滤掉），判定落到"四图通用包"分支 | 保证三个文件与压缩包根目录同级；确认后缀是小写 |
| 3 | 提示「导入成功：41MB」，但列表里没有这一行，状态行还是内置音色 | zip 里套了一层文件夹：`installFrom()` 用 `source.parentFile` 定位目标，安装落进 `.staging-*` 子目录，而列表跳过点目录（静态推导，未真机复现） | 把三个文件放 zip 根目录后重新打包；重新导入也会顺手清掉上次的 `.staging-*` |
| 4 | 选文件夹导入后：`导入失败：模型不完整：…` | 文件夹导入只复制**第一层**文件；文件放在子文件夹里就等于没导 | 直接选"三个文件所在的那一层"目录 |
| 5 | 界面显示「文件不完整，请重新导入」，但不说是哪个文件 | 界面只渲染一句固定文案，具体清单只写进 logcat | 看 logcat（第 8 节）里 `TtsService` 的 `model dirs: imported(缺N,4graph)` |
| 6 | 四图包：列表完整、状态行正常，但说话是内置音色 | `check()` 不要求 `ssl.onnx` / `reference.wav`，`missingFiles()` 要求 —— 两套判据不一致 | 补上 `ssl.onnx` 和 `reference.wav`（16-bit PCM WAV；采样率会被重采样到 32kHz，多声道取第 0 声道） |
| 7 | VITS 包：列表完整，试听是 8kHz 内置音色 | 词表读空了（格式不对/分隔符不对）、或 `model.onnx` 不是 VITS 签名，`tryInit` 返回 `null` 后降级 | 用桌面 onnxruntime 验证签名与词表；logcat 会打 `lexicon/tokens empty after release` 或 `init threw: …` |
| 8 | `导入失败：空间不足：需要 1600MB，可用 812MB`（包只有 42MB） | 空间需求 = max(包体 × 1.6, 1600MB)，与小包无关 | 清出 ≥1.6GB 可用空间；注意这只在 zip 导入时预检 |
| 9 | `导入失败：条目过大：model.onnx` / `整包过大：超过 2048MB` | 单文件 >600MB，或解压后累计 >2048MB | 拆权重、降精度、或换成更小的模型；代码不会截断 |
| 10 | 导入后完全没声，或听到"嘀"的一声 | 一路降级到底：外部包 → 内置 → 系统 → 假引擎（440Hz 正弦音，`tts/TtsEngine.kt:21-49`） | 看 logcat 定位断在哪一层；听到正弦音基本等于"前三级全挂" |
| 11 | 重新导入一个坏包之后，原来的好包也没了 | `installFrom()` 先 `deleteRecursively()` 目标目录再拷；失败不回滚 | 先在电脑上验包；坏包会在列表里留一条「文件不完整」 |
| 12 | 导入成功、也能试听，但台词用的还是云端音色 | 「网页端 TTS 接口」优先级最高，启用且填了地址就走它 | 关掉接口或清空地址后再试听 |
| 13 | 包名在列表里是 `imported`，不是自己写的名字 | 没放 `manifest.json`，或 `name` 不满足 `"name":"…"` 的 1..60 字正则 | 加 `manifest.json` 并写 `"name": "…"`；注意它只影响显示名 |
| 14 | 数字/英文台词被吞掉或读不出来 | VITS 引擎按词表最长匹配，词表外字符**静默跳过**；数字不做归一化（`VitsZhEngine.kt:84-115`） | 词表里补上这些符号，或改台词；这不是导入错误 |

---

## 8. 自查命令（真机）

```powershell
adb logcat -s TtsModelStore TtsService TtsPipeline VitsZh OnnxTtsEngine
```

关键行对照：

| 日志 | 含义 |
|---|---|
| `model dirs: imported(ok,4graph)` | `check()` 认为完整 |
| `picked model dir: imported layout=4graph` | 选中的是导入包（不是 `builtin`） |
| `using imported vits pack: imported (41MB)` | 真的用上了你的 VITS 包 |
| `imported vits pack not loadable (imported), falling through` | 加载失败，已降级 |
| `onnx not usable (imported), falling through to builtin` | 四图/单体包建不起来，已降级 |
| `缺文件：ssl.onnx、reference.wav` | 就是"界面说好、实际跑不了"的那个缺口 |
| `unzip done: N MB` / `installed imported complete=true bytes=…` | 导入管道走完，且 `check()` 判定为完整 |

试听生成的音频在 `files/audio/probe-*.wav`，`adb pull` 出来可以直接听。

---

## 9. 相关文档

- 字段与上限总清单：[`MAKER-FIELDS-AND-LIMITS.md`](MAKER-FIELDS-AND-LIMITS.md)（第 5 节 = 音色包）
- 同一份内容的 AI 版（给生成器看的表格与校验顺序）：[`MAKER-VOICE-PACK.AI.md`](MAKER-VOICE-PACK.AI.md)
- 桌面端的 TTS provider 接入规范（不同实现，勿混用）：[`ADDING-A-TTS-PROVIDER.md`](ADDING-A-TTS-PROVIDER.md)
