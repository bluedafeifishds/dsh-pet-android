# 音色包制作规格（AI 版）

代码基线：仓库提交 `e537607`（2026-12-03）。路径相对
`android/app/src/main/java/com/bigfish/dshpet`；资源目录 `android/app/src/main/res`。
本文件是 [`MAKER-VOICE-PACK.md`](MAKER-VOICE-PACK.md) 的机器可读对照版：
**只写代码里核实过的内容**，代码里没有的一律标注「代码中没有」或「未验证」，不做补全、不做承诺。
公共底座（字段/常量的逐条出处）见 [`MAKER-FIELDS-AND-LIMITS.md`](MAKER-FIELDS-AND-LIMITS.md) 第 5 节。

生成音色包时按第 6 节的「可照抄结构」产出，按第 8 节的 checklist 自检，不要按第 7 节的五个错做。

---

## 1. 前提事实（决定后面所有结论）

1. 宿主只认三种落盘布局，**判定有严格先后**：有 `model.onnx` → VITS；有 `vocals_e20_s400_v2Pro.onnx` → 单体/混合；否则 → 四图通用包。
   `TtsModelStore.check()`，`tts/TtsModelStore.kt:151-184`。
2. 模型 id = **落盘目录名**，不是包内声明。界面两个导入入口都写死 `"imported"`
   （`ui/TtsModelSection.kt:128`、`:135`）；内置包入口用 `"builtin"`（`TtsModelStore.kt:238` 默认参数）；
   历史下载入口用 `"downloaded"`（`ui/VoicePackDownloadSection.kt:106`，该界面已无渲染）。
3. 导入只搬白名单后缀的文件：`.onnx` / `.bin` / `.json` / `.txt` / `.wav`
   （`TtsModelStore.isModelFileName`，`:74-76`，**大小写敏感**）。
4. VITS 包的加载与四图包完全无关：VITS 走 `VitsZhEngine`，不经过 `TtsPipeline`。
   `tts/TtsService.kt:210-236`。

---

## 2. 必需文件表

### 2.1 VITS 音色包（`model.onnx` 存在时）

| 文件名 | 必需/可选 | 用途 | 缺失后果 |
|---|---|---|---|
| `model.onnx` | **必需**（也是布局触发器） | VITS 声学模型，输出三维 float 张量（代码取 `[0][0]`） | 没有它 → 判定落到四图分支，报「缺 manifest.json 与四图」；导入阶段则可能先报「压缩包里找不到语音模型」 |
| `lexicon.txt` | **必需** | 词 → 音素序列（最长 6 字匹配） | `check()` 判不完整；若绕过 check，读不到词表（或表为空）→ `tryInit` 返回 null → 静默降级内置音色 |
| `tokens.txt` | **必需** | 音素 → 整数 id | 同上（`VitsZhEngine.kt:341-344`） |
| `manifest.json` | 可选 | **只**用于列表显示名（正则 `"name"\s*:\s*"([^"]{1,60})"`，`TtsModelStore.kt:202`） | 显示名回落目录名（即 `imported`）；不影响加载 |
| `reference.wav` | 可选（**引擎不读**） | 无 | 无影响；VITS 包不需要参考音频 |
| `reference.txt` | 可选（**引擎不读**） | 无 | 无影响 |
| 其它 `.onnx`/`.bin`/`.json`/`.txt`/`.wav` | 可选 | 会被落盘、计入体积，但 VITS 引擎不读 | 无影响，只占空间 |

VITS 引擎硬编码的输入名（对不上就是 `OrtException` → null → 降级，代码中没有签名探测）：
`x`、`x_length`、`noise_scale`、`length_scale`、`noise_scale_w`、`sid`。`VitsZhEngine.kt:117-140`。

### 2.2 四图通用包（无 `model.onnx`、无单图时）

| 文件名 | 必需/可选 | 用途 | 缺失后果 |
|---|---|---|---|
| `manifest.json` | **必需** | 包元信息（也提供显示名） | `check()` 与 `missingFiles()` 都判缺 |
| `dfy_t2s_encoder.onnx` | **必需** | 文本+参考 → 隐变量 | 两套判据都判缺 |
| `dfy_t2s_fsdec.onnx` | **必需** | 首步解码（产出 KV） | 两套判据都判缺 |
| `dfy_t2s_sdec.onnx` | **必需** | 自回归解码语义码（上限 120 步） | 两套判据都判缺 |
| `dfy_vits.onnx` | **必需** | 32kHz 声码器 | 两套判据都判缺 |
| `cpu_enc.bin` + `gpt_shared.bin` + `vits_weights.bin` | **必需**（三段式）或 `shared_weights.bin` | ONNX external_data，必须与 `.onnx` 同目录 | `check()`/`missingFiles()` 判缺；缺了 ONNX 加载会报 external data 失败 |
| `shared_weights.bin` | 与三段式二选一 | 旧版单份权重 | 两套判据都判缺 |
| `ssl.onnx` | **必需（但 `check()` 不查）** | 参考音频 → SSL 特征 | 列表仍显示完整，合成前被判缺 → 引擎降级 |
| `reference.wav` | **必需（但 `check()` 不查）** | 参考音频（决定音色），要求 16-bit PCM | 同上；格式不对时 `open()` 报「参考音频不可用」 |
| `reference.txt` | 可选 | 参考音频的转写，供 `ref_seq` | 缺失时退回「用目标台词前 16 个 id」（不报错） |
| `bert.onnx` + `bert_vocab.json` | 可选 | 文本特征 | 缺失时 `text_bert` 全零（能出声，读字更差） |
| `sv.onnx` | 可选 | 说话人嵌入 | 缺失时 `sv_emb` 零向量（音色偏） |

### 2.3 单体 / 混合（有 `vocals_e20_s400_v2Pro.onnx`）

| 文件名 | 必需/可选 | 用途 | 缺失后果 |
|---|---|---|---|
| `vocals_e20_s400_v2Pro.onnx` | **必需**（布局触发器） | 大肥鱼 SoVITS 解码单图 | 没有它就走四图分支 |
| `reference.wav` | **必需** | 参考音频 | `check()` 的 `missing` 含 `reference.wav` |
| `dfy_t2s_encoder/fsdec/sdec.onnx` | 三图全有 → 混合模式必需 | 文本 → 语义码 | 三图不全时按"纯单体"处理（能出声但不是这句话的内容） |
| `cpu_enc.bin` + `gpt_shared.bin` | 有 GPT 三图时必需 | GPT 阶段权重 | `check()` 报 `cpu_enc.bin / gpt_shared.bin（GPT 三图要用）` |
| `ssl.onnx` | 有 GPT 三图时必需 | 参考特征 | `check()` 报缺 |

---

## 3. 目录布局

### 3.1 压缩包（制作侧）

```
voicepack.zip                 ← zip 根目录必须是模型目录本身
├── model.onnx                ← 必需
├── lexicon.txt               ← 必需
└── tokens.txt                ← 必需
```

**不要套文件夹**。原因见第 5 节 5.1 的步骤 11（`installFrom` 用 `source.parentFile` 定位目标）。

### 3.2 运行期落盘（导入后）

```
filesDir/
├── tts_models/                     ← TtsModelStore.DIR = "tts_models"（:39）
│   ├── imported/                   ← 界面「选择 .zip / 选择文件夹」的固定 id
│   │   ├── model.onnx
│   │   ├── lexicon.txt
│   │   └── tokens.txt
│   ├── builtin/                    ← assets/tts_models/*.zip「解压并启用」的 id
│   ├── downloaded/                 ← 历史下载入口 id（UI 已无渲染）
│   └── .staging-<id>/              ← 导入临时区；list() 跳过以 "." 开头的目录（:142）
├── builtin_voice/                  ← VitsZhEngine.DIR（:254），APK 内置音色释放目录
│   ├── model.onnx
│   ├── lexicon.txt
│   ├── tokens.txt
│   └── version.txt                 ← 内容 == ASSET_VERSION（:257、:359-365）
├── audio/probe-*.wav               ← 「试听一句」产物
└── settings/
    ├── voice_bindings.json         ← 形象/全局绑定（VoiceBinding.kt:37-38）
    └── voice_effective.txt         ← 跨进程生效音色（:131）
```

---

## 4. 两套判据对照表（核心）

`TtsModelStore.check()` 决定"列表里算不算完整、能不能被选中、状态行怎么写"；
`TtsPipeline.missingFiles()` 决定"管线 `ready`"，进而决定引擎能不能建起来。
**两者不是同一套集合。**

| 文件 | `check()` · VITS 分支 | `check()` · 单体分支 | `check()` · 四图分支 | `missingFiles()` · 纯单体 | `missingFiles()` · 混合 | `missingFiles()` · 四图 |
|---|---|---|---|---|---|---|
| `model.onnx` | 必需（触发器） | —（有它就走 VITS） | — | — | — | — |
| `lexicon.txt` / `tokens.txt` | 必需 | — | — | — | — | — |
| `vocals_e20_s400_v2Pro.onnx` | — | 必需（触发器） | — | 必需 | 必需 | — |
| `dfy_t2s_encoder.onnx` | — | 仅在有完整三图时参与 | 必需 | — | 必需 | 必需 |
| `dfy_t2s_fsdec.onnx` | — | 同上 | 必需 | — | 必需 | 必需 |
| `dfy_t2s_sdec.onnx` | — | 同上 | 必需 | — | 必需 | 必需 |
| `dfy_vits.onnx` | — | —（用单图代替） | 必需 | — | —（用单图代替） | 必需 |
| 三段权重（`cpu_enc.bin`/`gpt_shared.bin`/`vits_weights.bin`） | — | 仅 `cpu_enc.bin`+`gpt_shared.bin`（有 GPT 三图时） | 三件或 `shared_weights.bin` | — | `cpu_enc.bin`+`gpt_shared.bin` | 三件或 `shared_weights.bin` |
| `shared_weights.bin` | — | — | 三段式的替代 | — | — | 三段式的替代 |
| `manifest.json` | — | — | 必需 | — | — | 必需 |
| `ssl.onnx` | — | 有 GPT 三图时必需 | **不要求** | — | 必需 | **必需** |
| `reference.wav` | — | 必需 | **不要求** | 必需 | 必需 | **必需** |
| `reference.txt` | — | — | 可选 | 可选 | 可选 | 可选 |
| `bert.onnx`/`bert_vocab.json` | — | — | 可选 | 可选 | 可选 | 可选 |
| `sv.onnx` | — | — | 可选 | 可选 | 可选 | 可选 |

差异只有两个文件，但后果是致命的：

- 四图包里缺 `ssl.onnx` 或 `reference.wav` 时，`check()` 判 **complete = true**
  （`TtsModelStore.kt:176-183`），而 `missingFiles()` 判缺（`TtsPipeline.kt:242-248`），
  `OnnxTtsEngine` 构造时也手动补这两个（`OnnxTtsEngine.kt:38-53`）⇒
  **界面"已装好"、合成时静默降级回内置音色**。
- VITS 包不走 `missingFiles()`；它的"能不能出声"= `check()` 三文件齐 **且** `VitsZhEngine.tryInit`
  成功（词表非空 + `model.onnx` 能建 session，`VitsZhEngine.kt:337-354`）。
  文件在、内容不对时同样"完整但无声"。

**结论（写进任何生成器提示词都成立）**：
能不能出声以 `TtsPipeline.missingFiles()`（四图/单体）或 `VitsZhEngine.tryInit`（VITS）为准；
`check()` 只回答"文件名齐不齐"。

---

## 5. 校验顺序（照真实实现）与失败文案原文

### 5.1 zip 导入：`importZip` / `importZipFile` → `doImport`（`TtsModelStore.kt:365-435`）

| 步 | 动作 | 失败/文案原文 |
|---|---|---|
| 1 | 取包大小：SAF 查 `OpenableColumns.SIZE`，拿不到 = null（`:438-443`） | 不失败 |
| 2 | `TtsImportGuard.requiredFreeBytes(pkg)` = `max(pkg / 10 * 16, 1600MB)`（`TtsImportGuard.kt:33-37`） | 不失败 |
| 3 | `StatFs(filesDir).availableBytes`，异常返回 `-1`（`:446-448`） | 不失败 |
| 4 | `if (free in 1 until need)` → 拒绝（`:412-414`） | `空间不足：需要 ${need / 1024 / 1024}MB，可用 ${free / 1024 / 1024}MB` |
| 5 | staging = `tts_models/.staging-<modelId>`，先 `deleteRecursively()` 再 `mkdirs()` | — |
| 6 | `unzipTo`：只处理 `!entry.isDirectory && safeEntry(name) && isModelFileName(name)`（`:282`） | 其余条目**静默跳过** |
| 7 | 流式写，逐条累计；单条 > 600MB → 抛；累计 > 2048MB → 抛（`:293-294`） | `条目过大：${entry.name}` / `整包过大：超过 2048MB` |
| 8 | 任一步抛异常 → `it.message ?: 类名` 作 reason，删 staging（`:421-425`） | `导入失败：<异常消息或类名>`（UI 前缀，`strings.xml:493`） |
| 9 | `mergeAddon`：staging 有 `manifest.json`、**无** `SINGLE_GRAPH`、且 `layout == "hybrid-addon"` 时才尝试（`:316-328`） | 找不到宿主：`还没有大肥鱼单体模型：请先点「解压并启用」内置音色` |
| 10 | `findModelRoot`：root 有 `manifest.json` → root；root 有 `model.onnx` → root；否则 `walkTopDown().maxDepth(3)` 找第一个含其一者（`:524-532`） | `压缩包里找不到语音模型（manifest.json 或 model.onnx）` |
| 11 | `installFrom(modelRoot, modelId)`：`modelsRoot = source.parentFile`，`target = modelsRoot/modelId`；**先删 target 再拷**；只搬 source 顶层白名单文件；删 source（`:494-507`） | 拷不动时静默（`renameTo` 返回值未检查） |
| 12 | `check(target)` 判定 | 不完整：`模型不完整：` + `missing.joinToString("、")`（`:513`） |
| 13 | 成功 | UI：`导入成功：%1$s`（`%1$s` = `bytes/1024/1024` + `MB`，`strings.xml:492`、`TtsModelSection.kt:44`） |

**实现与注释不一致（必须知道）**：第 10 步名义上支持"外层套一层目录"，但第 11 步用
`source.parentFile` 当模型根 ⇒ 模型根为 `staging/pack` 时 `target` 落到
`staging/imported`，而 `list()` 跳过 `.staging-*`（`:142`）⇒ 返回 `ok=true` 但包里看不见。
此结论为静态推导，未真机复现；生成器唯一安全做法：**zip 根目录直接放文件**。

### 5.2 文件夹导入：`importTree`（`:456-491`）

- **没有**空间预检（不调用 `requiredFreeBytes`）；
- 只遍历所选目录的第一层（`root.listFiles()`），按 `isModelFileName` 过滤后**扁平**复制到 staging；
- 有 600MB/2048MB 两道上限，文案与 zip 相同；
- **不调用** `findModelRoot`，直接 `installFrom(staging, modelId)`；
- 子目录里的文件不会被复制 ⇒ 常见结果是 `模型不完整：manifest.json、dfy_…`。

### 5.3 内置包：`installBuiltin`（`:235-259`）

- 无空间预检；解压失败 reason = 异常消息/类名；
- 找不到模型根：`内置包里找不到语音模型（manifest.json 或 model.onnx）`；
- 之后同样走 `installFrom`（`modelId` 默认 `"builtin"`）。

### 5.4 引擎侧：VITS 包加载（`TtsService.engineOrCreate` → `VitsZhEngine.getFrom`）

| 步 | 动作 | 结果/日志 |
|---|---|---|
| 1 | `pickModel()`：只考虑 `check().complete` 的目录；绑定命中优先，否则名字排序 + 优先 `builtin`（`TtsService.kt:291-317`） | 日志 `picked model dir: <id> layout=…` |
| 2 | `check(dir).vits == true` → `VitsZhEngine.getFrom`（`:214-223`） | — |
| 3 | `loadTokens` / `loadLexicons`（`VitsZhEngine.kt:339-340`） | 文件在但读不出条目 → 空表 → `Log.w("lexicon/tokens empty after release")`；文件缺失 → 抛异常，走下一行的 `init threw` |
| 4 | `env.createSession(model.onnx)`（`:351`） | 抛异常 → `Log.w("init threw: <类名>: <消息>")` |
| 5 | 返回 null → `Log.w("imported vits pack not loadable (<id>), falling through")` → 内置音色 → 系统语音 → 假引擎（`TtsService.kt:232-259`） | **引擎层无用户可见文案** |

### 5.5 引擎侧：四图/单体（`OnnxTtsEngine` + `TtsPipeline.open`）

| 步 | 动作 | 文案原文 |
|---|---|---|
| 1 | `check().missing` + （非单体时）`ssl.onnx`、`reference.wav`（`OnnxTtsEngine.kt:38-53`） | `缺文件：` + `missing.joinToString("、")`（进 `lastError`，不直接给用户） |
| 2 | `TtsPipeline.open()` 读音素表 `assets/g2p_zh.json`（`:263-267`） | `音素表加载失败：<SimpleName>` |
| 3 | 读 `reference.wav`（`readWavPcm16`，`:365-398`） | `参考音频不可用：<message.take(60)>`；内部还可能抛 `缺 <name>` / `<name> 太小` / `<name> 没有 data 块` / `<name> 不是 16-bit` |
| 4 | `missingFiles()` 复核（`:271-272`） | `缺 ` + `missing.joinToString("、")` |
| 5 | `ready` = 参考音频已加载 且 `missingFiles()` 为空 且（纯单体 或 音素索引非空）（`:216-218`） | `status()`：`pipeline 未就绪：` + `lastError` 或 `缺 …`（`:251-255`） |
| 6 | 合成中失败 | `lastError` = `合成失败：<类名>: <message.take(120)>` / `台词里没有可发音的字（丐版 G2P 只认汉字与标点）` / `自回归只出 EOS` / `encoder 输出为空` / `参考音频未加载` / `缺 ssl.onnx` / `<ssl.onnx> 推理失败：…` / `<sv.onnx> 推理失败：…` |

`TtsPipeline` 的 `lastError` 只进 `:tts` 的 status 串与 logcat，**没有**接到 Compose 界面上。

### 5.6 用户实际能看到的界面文案（`res/values/strings.xml`）

| 场景 | 文案原文 |
|---|---|
| 导入成功 | `导入成功：%1$s` |
| 导入失败 | `导入失败：%1$s` |
| 导入后提示 | `导入成功！已自动加载完毕，直接点台词就能听到新音色。` / `导入成功！下次说话时会自动加载新音色。` |
| 列表项不完整 | `文件不完整，请重新导入`（**不显示缺哪个文件**） |
| 列表项完整 | 只有体积，如 `41MB`；同名包追加导入时间 |
| 状态行 | `当前使用：已导入的音色包（%1$s）` / `当前使用：极简内置音色` / `当前使用：云端 API 音色` |
| 试听 | `正在生成试听…（第一次会慢一点）` / `已生成 %1$s（%2$d 字节，耗时 %3$d ms），正在播放` / `试听失败：引擎未就绪或合成失败`（最后一句在 `TtsModelSection.kt:313` 写死） |
| 绑定弹窗 | 条目名固定为 `已导入的音色包`，副行 = `NMB · <目录名>`（`VoiceBindDialog.kt:45-53`） |

`TtsModelStore.Installed.describe()` 的 `已就绪·VITS 音色包（N MB）` / `已就绪（N MB）` /
`缺文件：…` **只出现在 `:tts` status 串与 logcat**，界面没有渲染（`TtsModelSection.kt:146-154`
只用 `engineStatus.startsWith("web-api")`）。

---

## 6. 可照抄的包结构示例

### 6.1 最小可出声（推荐；VITS 三文件）

```
feiyu-voice-vX.zip
├── model.onnx         # 39.9MB 级；输入 x/x_length/noise_scale/length_scale/noise_scale_w/sid
├── lexicon.txt        # 2.0MB 级；"词 音素 音素 …"
└── tokens.txt         # 1.6KB 级；"音素 id"
```

体积为 APK 内置那套的实测值（`TtsModelSection.kt:432-439` 注释），只作量级参考。

### 6.2 四图通用包（仅当确实有四图导出物时）

```
gpt-sovits-pack.zip
├── manifest.json                  # 至少含 "name"（1..60 字）；不要写 "layout": "hybrid-addon"
├── dfy_t2s_encoder.onnx
├── dfy_t2s_fsdec.onnx
├── dfy_t2s_sdec.onnx
├── dfy_vits.onnx
├── ssl.onnx                       # check() 不查，missingFiles() 要
├── reference.wav                  # 16-bit PCM；check() 不查，missingFiles() 要
├── reference.txt                  # 可选
├── cpu_enc.bin                    # 或改用单个 shared_weights.bin
├── gpt_shared.bin
└── vits_weights.bin
```

### 6.3 不许出现的东西

- `layout: "hybrid-addon"`（非单图包上会被 `mergeAddon` 截走，报「还没有大肥鱼单体模型」）；
- 与所选布局冲突的触发文件：四图包混入 `model.onnx` 会被判成 VITS 包（四图文件全部忽略）；
  混入 `vocals_e20_s400_v2Pro.onnx` 会被判成单体包；
- `.pth` / `.ckpt` / `.pt` / `.npy` / `.tar` / `.7z` / `.rar`（不在白名单，静默丢弃）；
- 加密或分卷 zip（未验证具体报错）。

---

## 7. AI 生成这个包时最容易犯的 5 个错

1. **在 zip 里套一层目录**（`voicepack/model.onnx`）：`findModelRoot` 认，但 `installFrom`
   用 `source.parentFile` 定位目标，装进 `.staging-*` 后列表看不见 —— "导入成功但列表为空"。
2. **文件名不精确**：`Model.onnx`、`vits.onnx`、`token.txt`、`tokens.TXT`。落盘白名单与引擎读取
   都是大小写敏感字面量，错一个字符就整包不可用。
3. **把 `manifest.json` 当成必需文件，或用它改 id/音色**：VITS 分支不校验它；模型 id 由导入入口
   决定（固定 `imported`），manifest 只影响列表显示名。
4. **拿别的项目的 VITS 包直接改名**：tokens/lexicon 的词表格式、ONNX 输入名（六个固定名）都对不上；
   另外输出采样率在代码里按 8kHz 写死（`VitsZhEngine.kt:42`），换成别的模型会变调/变速。
   失败表现通常是"界面完整、试听是内置音色"，没有报错。
5. **把形象包的上限套过来**（512MB / 400MB / 32768 条 / 120 倍压缩比）：音色包的生效上限只有
   单条 600MB、累计 2048MB、可用空间 1600MB 地板；条目数与压缩比**代码中没有**限制。

（第 6 个高频错，单独提醒：以为 `check()` 完整 = 能出声。见第 4 节。）

---

## 8. 生成前自检 checklist

1. `unzip -l` 第一层就是三个文件，**没有**任何目录前缀。
2. 文件名逐字为 `model.onnx`、`lexicon.txt`、`tokens.txt`，全小写、扩展名不多不少。
3. `model.onnx` 输入名为 `x` / `x_length` / `noise_scale` / `length_scale` / `noise_scale_w` / `sid`，输出浮点波形。
4. `tokens.txt` 每行 `音素 id`；`lexicon.txt` 每行 `词 音素…`，且词条内每个音素都在 `tokens.txt` 里。
5. 单文件 ≤ 600MB；解压后合计 ≤ 2048MB（超了是整包拒收，不会截断）。
6. 目标机可用空间 ≥ 1600MB（zip 路径的硬地板；小于约 1000MB 的包，门槛恒为它）。
7. 没有 `layout: hybrid-addon`、没有与所选布局冲突的触发文件、没有 `.pth` 类文件。
8. 导入后 logcat 出现 `using imported vits pack: imported`，且试听不是 8kHz 内置音色、也不是正弦提示音。

---

## 9. 未验证 / 代码中没有（生成器不得据此编造）

| 条目 | 结论 |
|---|---|
| 音色包导出/转换工具 | **代码中没有**。`tools/` 下无 ONNX 导出脚本；代码注释提到的 `tools/shrink_onnx.py`、`tools/export_features.py` 在仓库中不存在（已全仓搜索） |
| 官方 release 链接现状 | `ui/page/VoicePage.kt:157-176` 记录了 name/size/sha256；**本次未联网验证**链接可用性 |
| 音色模型的许可证 | 仓库文档**没有**条目（`THIRD_PARTY_NOTICES.md`、`assets/NOTICE.txt`、`assets/THIRD_PARTY_NOTICES.md` 均未提）；只有代码注释称 `vits-zh-aishell3.int8.onnx` 为 Apache-2.0（`VitsZhEngine.kt:23-25`），未独立核实 |
| "zip 套目录 → 导入成功但列表为空" | 静态推导自 `TtsModelStore.kt:494-497`、`:142`、`:524-532`，**未真机复现** |
| 非 zip / 加密 zip 的报错形态 | **未验证**。非 zip 可能表现为"一个条目都没解出" → `压缩包里找不到语音模型…`，也可能抛异常 → `导入失败：<类名>` |
| `TtsImportGuard.PER_ENTRY_LIMIT`（600MB） | 定义在 `TtsImportGuard.kt:15`，`src/main` 下**无调用点**（仅单测引用）；生效的是 `TtsModelStore.MAX_ENTRY_BYTES` |
| `TtsImportGuard.hasEnoughSpace` / `isModelFile` | 只有单测调用；生产路径用 `free in 1 until need` 与 `TtsModelStore.isModelFileName` |
| 「设置全局音色」入口 | `VoiceBindingStore.setGlobal` **无调用点**；界面全局一档只能显示"自动" |
| 界面是否显示 `describe()` / status 原文 | **不显示**。因此「已就绪（N MB）」「缺文件：…」不是用户可见文案 |
| assets 内置音色包 | `android/app/src/main/assets/tts_models/` 为空 ⇒ 「解压并启用」入口实际不会出现 |
| VITS 说话人数 / 采样率 | 174 说话人、8kHz 均来自代码注释（`VitsZhEngine.kt:24-26`、`:42`），未复测；`SPEAKER_ID` 写死 0 |
| 其它 VITS 签名的兼容性 | **代码中没有**签名探测或适配层，只有一套硬编码输入名 |

---

## 10. 相关文档

- 人版（面向作者，含逐步操作与 14 条常见错误）：[`MAKER-VOICE-PACK.md`](MAKER-VOICE-PACK.md)
- 字段与上限总清单（常量出处、形象包/插件包对照）：[`MAKER-FIELDS-AND-LIMITS.md`](MAKER-FIELDS-AND-LIMITS.md) 第 5 节
- 桌面端 TTS provider 接入（另一套实现，切勿混用概念）：[`ADDING-A-TTS-PROVIDER.md`](ADDING-A-TTS-PROVIDER.md)
