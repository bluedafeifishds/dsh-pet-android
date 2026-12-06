# 插件制作指南（人版）

给要写插件的人看的一份文档：**一个插件 = 一个 zip 文件**，里面根目录放 `manifest.json` 与 `classes.dex`，导入应用、逐条授权之后才生效。
插件只能通过 `PluginContext` 里那几个固定接口跟宿主打交道（拿不到 `Context`、拿不到 `File`、拿不到 socket），所有能力调用都由宿主代跑并当场查权限。
本文每一条都按 199（`versionCode = 199` / `versionName = 0.18.12`）的代码复核过；要给 AI 直接读的逐字版见 [MAKER-PLUGIN.AI.md](MAKER-PLUGIN.AI.md)，字段与上限的公共底座见 [MAKER-FIELDS-AND-LIMITS.md](MAKER-FIELDS-AND-LIMITS.md)。

> 本文不教你怎么设计一个好插件，只回答两件事：**怎么做出一个能装上、能跑、能看见效果的最小插件**，以及**为什么你的包会被拒**。

---

## 一、前置条件

### 1.1 你需要装什么

| 需要 | 版本要求 | 为什么 |
|---|---|---|
| JDK | **17**（本机在 `D:\DSH-Test\toolchain\jdk17`） | 编译 Java 源码、打 jar、给 zip 排序 |
| `javac` 的 `--release` | **11**（示例就写 `--release 11`） | 插件以 Java 11 字节码为目标，宿主 minSdk 30 上跑得动 |
| Android build-tools 的 `d8` | 本机 `D:\DSH-Test\android-sdk\build-tools\36.0.0\d8.bat` | `.jar` 转 `classes.dex`，`DexClassLoader` 只认 dex |
| 已编译过一次的宿主 | `versionCode = 199` | 编译插件要用宿主的接口 class 当 classpath |
| 一台装了宿主的手机/模拟器 | Android 11（API 30）以上 | `minSdk = 30` |
| `adb`（看日志用） | 能连上设备即可 | 五条通道的结局必须看日志才知道 |

**必须先编译一次宿主**：插件是拿宿主编译出来的接口 class 当 `-cp` 的，那批 class 在
`repo\android\app\build\tmp\kotlin-classes\debug`（里面要有 `com\bigfish\dshpet\plugin\api\BalanceProvider.class`）。
本机编宿主的入口是 `D:\DSH-Test\tmp\build.cmd`（它跑 `gradlew.bat assembleDebug`，日志写 `D:\DSH-Test\tmp\build.log`）。
**顺序不能反**：没编过宿主就没有 API class，插件第一步 `javac` 就失败。

### 1.2 `build.cmd` 到底做了什么（逐句）

示例插件 `samples\balance-plugin\build.cmd` 只有四步，下面按它的真实内容逐句解释（行号是那份文件的行号）：

| 行 | 内容 | 作用 |
|---|---|---|
| 12 | `setlocal` | 所有变量只在本次脚本里有效，不污染你的命令行 |
| 13 | `set HERE=%~dp0` | 脚本所在目录（结尾**自带**反斜杠），后面拼路径都靠它 |
| 14 | `set REPO=%HERE%..\..` | 从 `repo\samples\balance-plugin\` 往上两级 = `repo` |
| 15 | `set JAVA_HOME=D:\DSH-Test\toolchain\jdk17` | **这台机器上的绝对路径**。换机器必须改 |
| 16 | `set D8=...\build-tools\36.0.0\d8.bat` | 同上，d8 的绝对路径。换机器必须改 |
| 17 | `set API=%REPO%\android\app\build\tmp\kotlin-classes\debug` | 宿主接口 class 的目录 |
| 19-22 | `if not exist "%API%\...\BalanceProvider.class"` → `exit /b 1` | **前置自检**：没编过宿主就立刻失败，而不是让后面的 javac 报一堆莫名其妙的错 |
| 24-26 | `rmdir /s /q out` + `mkdir out\classes`、`out\dex` | 每次从零开始，避免旧产物混进新包 |
| 29 | `javac -encoding UTF-8 --release 11 -cp "%API%" -d out\classes src\...\BalancePlugin.java` | 编译插件源码；`-cp` 指到宿主 class，插件才能 `implements Plugin` |
| 30-33 | `if errorlevel 1` → 打印 `[FAIL] javac failed, see out\javac.log` | 失败先看日志，不要猜 |
| 36 | `jar cf out\plugin.jar -C out\classes .` | 把 class 打成 jar（d8 的输入是 jar/class） |
| 43 | `d8 --min-api 30 --lib "%API%" --classpath "%API%" --output out\dex out\plugin.jar` | jar → dex。**`--min-api 30` 不能省**：省了默认按 API 1 处理，运行期碰到高版本 API 会崩 |
| 44-47 | `if not exist out\dex\classes.dex` → `[FAIL] d8 did not produce classes.dex` | d8 静默不产物的唯一判据就是看文件 |
| 50 | `copy /y manifest.json out\dex\manifest.json` | dex 与清单**平级**放，一起进 zip 根 |
| 51 | `jar cfM out\com.example.balance.zip -C out\dex .` | 打最终 zip。`M` = 不生成 META-INF/MANIFEST.MF（那玩意儿对插件没用，只是多一个条目） |
| 52-55 | `if errorlevel 1` → `[FAIL] zip failed` | |
| 57 | `echo OK: out\com.example.balance.zip` | 产物路径，导入应用时选它 |

两条与 cmd 有关的坑（示例文件自己也写着）：

- **`rem` 注释必须是纯 ASCII**：中文注释会让 `cmd.exe` 解析出错，整个脚本不执行。
- 路径里有空格要加引号；`%HERE%` 已经带尾反斜杠，别再写 `%HERE%\%X%`。

**换机器只改 1.1 表格里的三条绝对路径**（JDK、d8、API 目录），别的不用动。

---

## 二、五步做出一个插件

### 第 1 步：写 `manifest.json`

放在**插件目录的根**（打包时也必须在 zip 根，不能在子目录里）。

```json
{
  "schema": 1,
  "id": "com.example.health",
  "name": "健康检查（示例）",
  "version": "1.0.0",
  "versionCode": 1,
  "author": "示例作者",
  "description": "说明这个插件干什么、会要哪些权限、用户会看到什么。",
  "minHostVersion": 199,
  "entryClass": "com.example.health.HealthPlugin",
  "capabilities": ["BALANCE"],
  "permissions": ["SPEECH", "SOUND", "ANIMATION", "NOTIFY", "FILES"],
  "reasons": {
    "SPEECH": "让桌宠把我写的一句话说出来",
    "FILES": "只在我自己的小目录里存一个文本文件"
  },
  "settings": [
    {
      "key": "greeting",
      "type": "text",
      "label": "打招呼的话",
      "hint": "留空则用默认那句",
      "default": "健康检查：五条通道都试一遍。"
    }
  ]
}
```

必填七个：`schema`、`id`、`name`、`version`、`versionCode`、`minHostVersion`、`entryClass`，外加至少一个 `capabilities`。
`permissions` 可以是空数组（那就什么权限都不要，插件照常装得上）。`reasons` / `settings` / `author` / `description` 可选。

**`minHostVersion` 填的是宿主的 `versionCode`，不是 `versionName`**：

- 199 的宿主 `versionName = "0.18.12"`、`versionCode = 199`；
- 写 `"minHostVersion": 199` → 199 能装，198 装不上（提示「它要求 199，当前是 198」）；
- 写 `"minHostVersion": 198` → 198 也放行，但如果你**调用了 199 才有的五条通道**，198 的接口里根本没有这些成员，调用点会失败（推断是 `NoSuchMethodError`，被宿主归类成「插件执行时出错」）——**这条没有在 198 真机上验过**，所以别赌，用了就写 199；
- 写 `"minHostVersion": 1812`（把版本名当版本码） → 谁都装不上，而且看起来像"应用版本不够"。

一句话：**用了 199 的能力就写 199**。

### 第 2 步：写 Java 类

规则只有四条：

1. 实现 `com.bigfish.dshpet.plugin.api.Plugin`（必须），再实现你要提供的能力接口（示例是 `BalanceProvider`）；
2. **必须有无参构造**（宿主用 `getDeclaredConstructor().newInstance()` 造实例）——所以类要写 `public final class X implements Plugin`，不要私有构造；
3. `onLoad` **只记引用**、不做耗时的事（它有 **2 秒**上限）。`dsh339` 起宿主是「先标已启用、失败回滚」，
   所以 onLoad 里调通道**不再**被拒成 `Denied`；但仍然不建议在这里做任何事情（见第五节），
   因为 onLoad 抛异常/超时会让这次「启用」整体失败并回滚成未启用；
4. 接口全是**同步阻塞的普通方法**，没有 `suspend`、没有回调。写慢了自己超时（本地取值 2 秒、联网 15 秒）。

`entryClass` 里不能有 `$`（内部类不许当入口），不能有 `/` 和空格，长度 3..200。

### 第 3 步：编译成 dex

```bat
javac -encoding UTF-8 --release 11 -cp "<API>" -d out\classes src\com\example\health\HealthPlugin.java
jar cf out\plugin.jar -C out\classes .
d8 --min-api 30 --lib "<API>" --classpath "<API>" --output out\dex out\plugin.jar
```

`<API>` = `...\android\app\build\tmp\kotlin-classes\debug`。
产物的判据只有一个：`out\dex\classes.dex` 存在。不存在就是 d8 那一步失败了，打开它的日志看。

Java 侧怎么调这些 Kotlin 接口（写错就会编译不过）：

| 你在 Kotlin 源码里看到的 | Java 里要写的 |
|---|---|
| `val speech: SpeechChannel` | `context.getSpeech()` |
| `val sound` / `animation` / `notify` / `files` / `net` | `context.getSound()` / `getAnimation()` / `getNotify()` / `getFiles()` / `getNet()` |
| `fun setting(key: String): String?` | `context.setting("key")`（**函数**，不是 `getSetting`） |
| `fun log(message: String)` | `context.log("...")` |
| `SpeakResult.Accepted`（Kotlin `data object`） | 用 `result instanceof SpeakResult.Accepted` 判，不要当常量引用 |

### 第 4 步：打成 zip

zip 根必须是这样两样（再放别的普通文件也行，单个不超过 2MB）：

```
com.example.health.zip
├── manifest.json      ← 必须在根，不能是 a/manifest.json
└── classes.dex        ← 必须在根
```

四条硬规矩：

- **不能让 zip 多套一层目录**。用「右键 → 发送到 → 压缩(zipped)文件夹」压一个文件夹，得到的 zip 根是那个文件夹名，装的时候会报「插件包里没有 manifest.json（要在压缩包最外层）」。
- **多 dex 要平铺在 zip 根**（`classes.dex`、`classes2.dex`），**不要放 `libs/classes2.dex`**：加载侧只扫安装目录顶层的 `*.dex`，放子目录的能通过导入检查却不会被加载。
- **文件名随便**（`.zip` 即可）：导入时按内容识别，不靠后缀。
- **单条目不能超过 8MB**（dex 8MB、其它文件 2MB、清单 64KB、整包 8MB、条目数 512），超了**拒收**，不截断。

### 第 5 步：导入、授权、看到效果

1. 手机连电脑，把 `out\com.example.health.zip` 拷到手机（`adb push` 或发给自己）；
2. 打开应用 → 底部「插件」Tab → 「导入插件包」→ 系统文件选择器里选那个 zip；
3. 状态行出现「装好了：健康检查（示例） 1.0.0（去详情里授权后才会生效）」；
4. 列表里点该插件的「详情」→ 展开后点「启用」——这一步会跑 `onLoad`。`dsh339` 起，宿主**先**把插件标成「已启用」再跑 `onLoad`（失败回滚），所以那一刻调通道是按授权如实回答的；但 `onLoad` 只有 2 秒，**别在这里做自检**；
5. 同一个详情卡片里，逐条打开权限开关（`说话与气泡` / `播放音效` / `播放动作` / `发送提醒` / `自己的存储空间`）；
   也可以点上方「插件授权」卡片进去，一屏看所有插件的所有开关；
6. 点「读一次余额」→ 这就是**用户触发的那一下**：宿主调 `currentBalance()`，五条通道各跑一次，
   气泡/音效/动作/通知栏/文件都应当有反应，数字显示「自检 5/5 项已受理」；
7. 看日志核对每一条的真实结局：

```bat
adb logcat -s DshPlugin
```

日志形如 `[com.example.health] health speech -> Accepted`、`[com.example.health] health animation(idle) -> Failed(当前形象里没有叫「idle」的动作)`。
宿主还会补一行 `[com.example.health] speech denied reason=PERMISSION_MISSING` 这类拒绝原因。

---

## 三、最小可运行插件（完整代码）

### 3.1 `manifest.json`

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

### 3.2 `src\com\example\health\HealthPlugin.java`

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
 * <p>为什么不在 onLoad 里做自检：onLoad 有 2 秒上限，且它一旦抛异常/超时，
 * 宿主会把这次「启用」回滚成未启用（dsh339 起通道本身不再因为"还没标已启用"而 Denied）。
 * 验收要的是「用户点一下、五条通道如实回答」，那就把自检放用户点得到的方法里。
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

### 3.3 `build.cmd`（可直接用，只改标了 `change` 的那几行）

```bat
@echo off
rem Build one plugin into a zip. ASCII-only comments on purpose: Chinese rem breaks cmd.exe.
setlocal
set HERE=%~dp0

rem ==== change the absolute paths below if your machine differs ====
set JDK=D:\DSH-Test\toolchain\jdk17
set JAVA_HOME=%JDK%
set D8=D:\DSH-Test\android-sdk\build-tools\36.0.0\d8.bat
set API=D:\DSH-Test\repo\android\app\build\tmp\kotlin-classes\debug
set SRC=%HERE%src\com\example\health\HealthPlugin.java
set OUTZIP=com.example.health.zip
rem ================================================================

if not exist "%API%\com\bigfish\dshpet\plugin\api\BalanceProvider.class" (
  echo [FAIL] plugin API classes not found. Build the host app first.
  exit /b 1
)

rmdir /s /q "%HERE%out" 2>nul
mkdir "%HERE%out\classes" 2>nul
mkdir "%HERE%out\dex" 2>nul

echo [1/4] javac
"%JDK%\bin\javac.exe" -encoding UTF-8 --release 11 -cp "%API%" -d "%HERE%out\classes" "%SRC%" > "%HERE%out\javac.log" 2>&1
if errorlevel 1 (
  echo [FAIL] javac failed, see out\javac.log
  type "%HERE%out\javac.log"
  exit /b 1
)

echo [2/4] jar + d8
"%JDK%\bin\jar.exe" cf "%HERE%out\plugin.jar" -C "%HERE%out\classes" . > "%HERE%out\jar.log" 2>&1
call "%D8%" --min-api 30 --lib "%API%" --classpath "%API%" --output "%HERE%out\dex" "%HERE%out\plugin.jar" > "%HERE%out\d8.log" 2>&1
if not exist "%HERE%out\dex\classes.dex" (
  echo [FAIL] d8 did not produce classes.dex, see out\d8.log
  type "%HERE%out\d8.log"
  exit /b 1
)

echo [3/4] copy manifest into the dex folder
copy /y "%HERE%manifest.json" "%HERE%out\dex\manifest.json" >nul

echo [4/4] zip
"%JDK%\bin\jar.exe" cfM "%HERE%out\%OUTZIP%" -C "%HERE%out\dex" . > "%HERE%out\zip.log" 2>&1
if errorlevel 1 (
  echo [FAIL] zip failed, see out\zip.log
  exit /b 1
)

echo OK: %HERE%out\%OUTZIP%
endlocal
```

---

## 四、用户可触发的入口（硬规矩）

**插件里的"自检/探针/演示动作"必须挂在用户点得到的地方。**

| 做法 | 能不能用 | 为什么 |
|---|---|---|
| 挂在 `currentBalance()` 里（用户点「读一次余额」） | **推荐** | 真实用户动作，五条通道此刻按授权如实回答 |
| 挂在插件自己的设置项变化上 | 可以 | 用户改设置 → 保存后宿主会停用+启用一次，但**那一刻是 onLoad**：2 秒上限、失败会回滚。所以设置项只适合"传参数"，不适合当探针 |
| 挂在 `onLoad` 里 | **不推荐** | `dsh339` 起通道已经不再因为"还没标已启用"而 `Denied`；别放的原因换成两个更实际的：onLoad 只有 **2 秒**，且它抛异常/超时会让**启用失败并回滚**（用户看到的是"启用失败"，不是"插件能说话"） |
| 挂在 `onUnload` 里（`samples\balance-plugin` 3.3.0 就是这么做取证的） | **不推荐** | 只有用户点「停用」才看得到，验收路径反直觉，而且插件已经在走下坡路。这份文档的示例**不**这么做 |

**所以：不要在 `onLoad` 里做初始化探针。** 你要证明"插件能说话"，就让用户在详情里点一下按钮。

一个诚实的限制：宿主对「读一次余额」有 **5 分钟节流**。点第二下只会得到
「刚刚才读过，约 N 分钟后可以再读」，**宿主不会再去调你的 `currentBalance()`**。
这不是插件坏了；想看第二遍就等 5 分钟（重新停用再启用也不会清掉节流）。

---

## 五、六条权限：用户看到什么 / 不声明会怎样

权限是**两级授权**里的第二级：①设备给了应用 ∩ ②用户授给了这个插件。两级缺一，调用就不通。
声明之后，用户会在「插件」Tab →「插件授权」卡片里看到一行开关；插件详情里还能看到**具体对象**（网络权限的域名）和你写的 `reasons` 用途。

| 权限 id | 授权页上的字 | 声明后用户看到什么 | 声明了但没授权时调用会得到 | 完全不声明时调用会得到 |
|---|---|---|---|---|
| `NETWORK:<host>` | 网络访问 | 一个开关 + 详情页里的域名和用途 | `NetReply.Denied`（**一个字节都不会发出去**） | 同上（`Denied`）。单独写 `NETWORK` 不带域名**不代表任何域名被授权** |
| `SPEECH` | 说话与气泡 | 一个开关 | `SpeakResult.Denied` | 同上 |
| `SOUND` | 播放音效 | 一个开关 | `PlayResult.Denied` | 同上 |
| `ANIMATION` | 播放动作 | 一个开关 | `PlayResult.Denied` | 同上 |
| `NOTIFY` | 发送提醒 | 一个开关；**Android 13+ 应用还没拿到通知权限时，这一行不是开关**，而是一句「（应用还未得到相应的权限，点击授权。）」，点整行跳系统设置 | `NotifyResult.Denied` | 同上 |
| `FILES` | 自己的存储空间 | 一个开关 | `read` 返回 `null`、`write` 返回 `false`、`list` 返回空表、`delete` 返回 `false`（**刻意不告诉你"是被拒还是文件不存在"**） | 同上 |

三条容易误解的：

- **授权是运行时开关**：用户关掉之后**下一次调用**就拒，不用重启应用（门卫每次都现查登记表）。
- **权限不代表"插件能提供什么"**：`capabilities`（BALANCE 等）是插件给宿主的，由「启用/停用」控制，不进授权页。
- **网络按域名逐个授权，不支持通配符**：`NETWORK:*.example.com`、`NETWORK:localhost`、带端口/路径的写法都**不合法**，导入时直接拒装。
  host 可以是 IP（`192.168.1.100` 合法），明文 `http://` 也能用（宿主 manifest 开了 `usesCleartextTraffic`）。

---

## 六、「我调用 X 会得到什么」结果表

行 = 通道，列 = 那一刻的状态。**这些类型名是代码里的真名**，别自己发明。

| 通道 | 未授权（或插件被停用） | 已授权且一切正常 | 桌宠隐藏期 / 用户暂停 | 宿主服务没在跑 | 参数非法 |
|---|---|---|---|---|---|
| `speech.speak(text, ms)` | `SpeakResult.Denied` | `SpeakResult.Accepted`（**受理了，不是播完了**） | `SpeakResult.Muted`（不是错误） | `SpeakResult.Unavailable` | `Failed("要说的文本是空的")`；文本超 200 字**截断**；`ms` 夹到 500..60000 |
| `sound.play(name)` | `PlayResult.Denied` | `PlayResult.Ok` | 不受影响 | `PlayResult.Unavailable` | `Failed("没有这个音效：「x」（当前只有 click）")`；空名 `Failed("音效名是空的")` |
| `animation.play(name, loop)` | `PlayResult.Denied` | `PlayResult.Ok` | 不受影响 | `PlayResult.Unavailable`（服务没跑 / 素材目录没就绪） | `Failed("当前形象里没有叫「x」的动作")`、`Failed("暂不支持循环播放，只支持播一次")`、`Failed("动作名是空的")`、`Failed("桌宠还没启动")` |
| `notify.post(key, title, body)` | `NotifyResult.Denied` | `NotifyResult.Ok`（同 key 再发 = **覆盖**） | 不受影响 | `NotifyResult.Unavailable`；Android 13+ 没有系统通知权限 → `NotifyResult.NeedsSystem` | `Failed("通知的 key 是空的…")`、`Failed("标题太长（最多 120 个字符）")`、`Failed("正文太长（最多 600 个字符）")`、key 超 64 |
| `files.read/write/list/delete` | 假值（`null` / `false` / 空表），不抛异常 | 真读写；撞上限返回 `false` / `null` | 不受影响 | **不受影响**（不走服务，直接落应用私有目录） | 文件名非法 → 同样返回假值（见第七节） |
| `net.get(url)` | `NetReply.Denied` | `NetReply.Ok(status, body)`（只有 2xx；body 超 2MB 则 `Failed("响应太大（超过 2 MB）")`） | 不受影响 | 也不受影响（联网由宿主进程直接发：`HttpURLConnection`、15 秒超时、UA `DshPet-Plugin/1`；只有宿主没注入 HTTP 实现时才是 `Unavailable`） | URL 解析不出 host → `Failed("这个网址不合法")`；连不上 → `Failed("连不上（超时）")` / `Failed("域名解析不了")` / `Failed("服务器返回 404")` |

三个必须记住的语义：

- **`Accepted` / `Ok` 都只是"宿主受理了"**，播放是异步的，真实结果进 logcat。不要等回调（接口里没有回调）。
- **`Muted` 不是错误**：桌宠被应用内隐藏或暂停时，宿主宁可不出声。
- **`Failed(reason)` 里的 `reason` 是给用户看的短句**，可以原样显示，也可以只记日志。
- **"服务没在跑"与"桌宠没启动"不是一回事**：宠物服务根本没起来时，五个通道都退化成 `Unavailable`；服务在跑但桌宠还没出来时，`speak` 给 `Muted`、`animation` 给 `Failed("桌宠还没启动")`。

---

## 七、上限与超限行为：拒收，不是截断

**包与清单层的超限一律"拒收整包"**，没有"悄悄截掉一段还能装上"这回事：

| 对象 | 上限 | 超了就 |
|---|---|---|
| 插件 zip | 8MB | 拒收：`插件包太大（N KB，上限 8192 KB）` |
| zip 条目数 | 512 | 拒收：`插件包里的文件太多（N 个，上限 512 个）` |
| 单个 dex | 8MB | 拒收：`插件代码太大：<名>` |
| 单个非 dex 文件 | 2MB | 拒收：`插件包里的文件太大：<名>` |
| `manifest.json` | 64KB | 拒收：`插件描述文件异常大（N 字节）` |
| zip 条目路径 | 不许绝对路径、`..`、冒号、空段 | 拒收：`插件包里有非法路径：<名>` |
| `schema` | 只能 `1` | 拒收：`插件格式版本不支持：它写的是 X，当前应用只认 1` |
| `id` | 3..96 字符，字母开头，只含字母/数字/`.`/`_`/`-` | 拒收：`插件标识不合法：…` |
| `entryClass` | 3..200，必须含 `.`，不含 `/`、空格、`$` | 拒收：`插件入口类名不合法（entryClass=「…」）` |
| `capabilities` | 至少一个，且必须是 `BALANCE` / `FEED` | 拒收：`插件没有声明任何能力…` / `这个插件需要的能力当前版本不支持：X` |
| `permissions` | 每一项都必须是已知权限 | 拒收：`这个插件要的权限当前版本没有定义：X` |
| `settings` | 最多 12 项；`key` ≤32 字符且正则 `^[a-z][A-Za-z0-9_]{0,31}$`；`label` ≤40；`hint` ≤120；`choice` 候选 2..12 个、每个 ≤40；`default` ≤256 | 拒收：`插件的设置项写得不对：<具体原因>` |
| `settings` 单个值（用户填的） | 2048 字符 | 保存时拒收（`MAX_VALUE_LEN`）：值太长 | 
| `settings` 整个文件 | 32KB | 拒收：`设置太大：单个插件最多 32 KB` |
| `PluginFiles` 单文件 | 1MB | `write` 返回 `false`、`read` 返回 `null`（不截断） |
| `PluginFiles` 合计 | 4MB | `write` 返回 `false` |
| `PluginFiles` 文件名 | `^\w[\w.\-]{0,63}$`（首字符字母/数字/下划线，之后允许 `.` `-` `_`，≤64 字符），不许 `.`、`..`、不许含 `/` `\` | 一律假值返回（`read`→`null`，`write`/`delete`→`false`），**不做任何"清洗"**：`../x` 不会被修成 `x` |

**少数几处是宿主有意截断的**（因为它们是装饰性文本，不是接口），别和上面的拒收混起来：

- `speak(text, …)` 的文本超过 **200 字** → 截到 200；
- `reasons` 里的用途说明超过 **200 字** → 截到 200；
- `Balance.source` 超过 **32 字** → 截到 32；
- `Balance.currency` 会 `trim().uppercase()`，长度必须在 1..8，**超了不是截断而是失败**。

另外，`Balance` 还有语义校验（不是"类型对就收"）：`amount` 必须是有限数且绝对值 ≤ 1e12，
`currency` 非空且 ≤8，`source` 非空（展示时宿主会加「插件自述：」前缀），
`updatedAt` 会被**钳到当前时间**（防止插件给一个未来时间戳让数据永远"刚读到"）。

---

## 八、常见错误（现象 → 原因 → 怎么改）

### 1. 「这不是一个能打开的压缩包（文件可能坏了）」

- **原因**：zip 本身坏了，或者你是把 `.zip` 又压了一层；也可能是复制过程中被截断。
- **怎么改**：拿 `unzip -l`（或资源管理器打开）确认能列出条目；用示例的 `build.cmd` 重新生成，不要手搓。

### 2. 「插件包里没有 manifest.json（要在压缩包最外层）」

- **原因**：`manifest.json` 在子目录里（典型的"压缩了一个文件夹"），代码认得的是**根目录**那一个。
- **怎么改**：`jar cfM out.zip -C out\dex .` 这样从包含 `manifest.json` 的目录**内容**打；打完用 `unzip -l` 看根上第一层就是它。

### 3. 「插件包里没有代码（缺 classes.dex）：插件要用 d8 把 jar 转成 dex 再打包」

- **原因**：忘了跑 d8，或 d8 产物叫别的名字/在子目录里，或把 `.jar` 当代码打进了 zip。
- **怎么改**：确认 `out\dex\classes.dex` 真的存在，再把它和 `manifest.json` 一起放在 zip 根。

### 4. 「插件格式版本不支持：它写的是 0，当前应用只认 1」

- **原因**：漏写 `schema`，或把 `schema` 写成字符串 `"1"`（解析只吃 JSON 数字，写字符串会拿到缺省 0）。
- **怎么改**：`"schema": 1`（数字、不带引号）。

### 5. 「插件缺少整数版本号（versionCode）：升级判断只认它」

- **原因**：漏写 `versionCode`，或写成 `"1.0"` / `0`。升级/降级/同版本重装全靠它比大小。
- **怎么改**：写正整数，且**每次发版都加一**（`version` 改不改都行，决定装不装的是 `versionCode`）。

### 6. 「插件标识不合法：只允许字母、数字、点和下划线，且不能为空（现在是「…」）」

- **原因**：`id` 不是字母开头（`1foo`）、含中文/空格、长度不在 3..96。
- **怎么改**：用反向域名式 `com.yourname.plugin`。

### 7. 「插件入口类名不合法（entryClass=「…」）」

- **原因**：写了内部类（`com.example.Outer$Inner`）、带 `/`、带空格，或漏了包名。
- **怎么改**：`entryClass` 必须等于 Java 文件里的全限定类名，逐字一致（大小写敏感）。

### 8. 「插件没有声明任何能力（capabilities 是空的）」

- **原因**：写成 `[]`，或写成了数字/对象——非字符串项会被**静默丢弃**，于是变成空数组。（`"balance"` 这种大小写**没问题**：`Capability.of` 会先 `uppercase`。）
- **怎么改**：`"capabilities": ["BALANCE"]`。

### 9. 「这个插件要的权限当前版本没有定义：NETWORK:*.example.com」

- **原因**：host 不合法。规则是：非空、≤253 字符、只含字母/数字/`.`/`-`/`_`、**必须含一个点**、不能以 `.` 或 `-` 开头结尾、每段 ≤63 字符；**不支持通配符**，`/`、`:`、`@` 一律不合法。
- **怎么改**：写具体域名（`NETWORK:api.example.com`）。局域网 IP 可以（`NETWORK:192.168.1.100`），`localhost` 不行（没有点）。

### 10. 「这个插件需要更新的应用版本：它要求 200，当前是 199」

- **原因**：`minHostVersion` 比宿主 `versionCode` 大。反过来，`198` 的宿主装 `minHostVersion: 199` 的包也会被这句挡住。
- **怎么改**：用 199 的能力就写 `199`；确实只想用老能力才写更低的数。不要写 `versionName`（`0.18.12` 对应的是 `199`，不是 `1812`）。
- **另一种相反的错误——`minHostVersion` 写得太低**：现象是"在老宿主上装得上，一调就失败"，而不是被拒装。原因：你用了 199 才有的五条通道，却把 `minHostVersion` 写成 198/87 之类，老宿主的接口里没有那些成员，调用点直接抛错（宿主只会把它归类成「插件执行时出错」）。这条是**推断**（没在 198 真机上验过），所以最省事的做法是：用了就写 199。

### 11. 「插件的设置项写得不对：第 2 个设置项的 key 重复了：「apiKey」」

- **原因**：`settings` 任何一处不合规——项数 > 12、`key` 不合正则或重复、`type` 不是四种之一、`label` 空/超 40、`hint` 超 120、`choice` 候选 <2 或 >12 或重复、非 `choice` 写了 `options`、`default` 超 256、`switch` 的默认值不是 `"true"`/`"false"`、`choice` 的默认值不在候选里。
- **怎么改**：按报错里那句具体原因逐条改。**设置项写错是整包拒收**，不会"跳过这一项还能装"。

### 12. 装上了、启用了，点「读一次余额」却全是 `Denied`

- **三种原因，先看日志再改**：
  - 日志是 `reason=PERMISSION_MISSING`，且**授权页上有这一行** → 用户**没授权**。去「插件授权」把对应开关打开（不用重启）。
  - 日志是 `reason=PERMISSION_MISSING`，但**授权页上根本没有这一行** → 你**没在 `manifest.json` 的 `permissions` 里声明**它。插件照样能装（因为 `permissions` 可为空），但这一条永远是 `Denied`，用户也没地方去开。改清单，重新导入。
  - 日志是 `reason=DISABLED` → 插件被停用了，或者根本没启用。（`dsh339` 起 onLoad 期间已经是启用态，所以这里**不再**由"启用顺序"引起。）
- **怎么改**：权限没授就授、没声明就补声明；探针挪到用户点得到的方法里（见第四节）。

### 13. 「插件入口 com.example.health.HealthPlugin 没有实现 Plugin 接口」

- **原因**：类实现了别的接口、`entryClass` 指向了别的类，或者你编译的是旧版本的 class（`out\classes` 里残留）。
- **怎么改**：`implements com.bigfish.dshpet.plugin.api.Plugin`；清掉 `out` 重编。

### 14. 「插件入口加载失败（ClassNotFoundException：…）」/「插件入口加载失败（NoClassDefFoundError：…）」

- **原因**：`entryClass` 与 dex 里的真实类名不一致；或者插件里用了宿主没有的类（比如自己引了第三方库却没打进 dex）。
- **怎么改**：`jar tf out\plugin.jar` 看真实类名；插件保持零依赖（示例故意不引 JSON 库），要用库就得一起 d8 进 dex。

### 15. 同名同版本重新导入 → 弹「该插件存在冲突…」

- **这是**正常的确认流程，不是报错：同一个 `id` 且 `versionCode` 相同 → 弹窗让你选「保留」/「安装」；内容完全一样时窗里写「已经装过了」，内容不同写「内容不同（可能是作者重发了同一个版本号）」。
- **怎么改**：确认后点「安装」即可覆盖。**升级/重装后插件是停用状态**（不自动启用），要自己再点一次「启用」。

### 16. 「插件包里有非法路径：../evil.dex」

- **原因**：zip 条目名里有 `..`、绝对路径、空段或冒号。这是防目录穿越，宿主会拒收整包。
- **怎么改**：把产物平铺在 zip 根（`manifest.json` + `classes.dex`），不要带任何 `..` 路径。

### 17. `files.write()` 一直返回 `false`

- **三种原因**：文件名不合法（含 `/`、以 `.` 开头、超过 64 字符、叫 `.`/`..`）；单文件超过 1MB；这个插件目录合计超过 4MB。
- **路径穿越（`../x`、`a/b.txt`、`..`）不是"被清洗成 x"**，而是**直接拒绝**：`read` 给 `null`、`write`/`delete` 给 `false`。宿主不做任何"帮你修好路径"的处理，因为它会让调用方以为写到了想写的地方。
- **怎么改**：用 `^\w[\w.\-]{0,63}$` 这种名字（`state.txt`、`cache_1.json`），把大数据分文件或压缩后再存。**没有"截断保存"这条路**。

### 18. 点第二次「读一次余额」只显示「刚刚才读过，约 N 分钟后可以再读」

- **原因**：宿主对同一插件有 5 分钟最短拉取间隔，插件无权决定频率。
- **怎么改**：等；这不是失败，也不占"连续 3 次失败自动停用"的计数。

### 19. 装上后一启用就变成「已停用」，并显示「插件没有响应（超过 2000 毫秒没返回）」

- **原因**：`onLoad` 里做了耗时的事（读文件、联网、算余额）。加载超时是 **2 秒**，停用回调只有 **400 毫秒**。
- **另一个停用条件（容易漏）**：连续 **3 次**超时/异常会自动停用（`PluginGate.MAX_CONSECUTIVE_FAILURES = 3`），**不是一次就停**。所以第 1、2 次失败你还能在日志里看到"插件没有响应"，第 3 次才变成「已停用」。
- **怎么改**：`onLoad` 只记引用和读设置；重活留给用户触发的方法（`currentBalance()`，超时 2 秒；有 `NETWORK:<host>` 授权时 15 秒）。

### 20. 插件能用，但「读一次余额」看到的数字是 0，且来源写着「自检 0/5 项已受理」

- **原因**：权限一条都没授，五条通道全部 `Denied`（示例把"被受理的条数"当数字，所以显示 0）。
- **怎么改**：这不是插件坏了，是授权没做。去授权页逐条打开，再点一次（注意 5 分钟节流）。

---

## 九、发布前自检（人版）

1. `manifest.json` 在 zip 根，`schema` 是数字 `1`，七个必填项齐全；
2. `versionCode` 是正整数且这次发版比上一版大；
3. 用了 199 的五条通道 → `minHostVersion` 是 `199`；
4. `entryClass` 与 dex 里的真实类名逐字一致，且类有无参构造、实现了 `Plugin`；
5. `capabilities` 非空；`permissions` 每一项都能被规范化（网络权限写具体域名）；
6. 每条权限都在 `reasons` 里写了一句人话（用户会在详情页看到「用途：…」）；
7. `settings` ≤12 项、key/label/hint/options/default 都在上限内；
8. 探针/演示动作挂在用户点得到的方法里，`onLoad` 里没有任何能力调用；
9. 在真机上走一遍：导入 → 启用 → 逐条授权 → 点按钮 → `adb logcat -s DshPlugin` 核对五条结局；
10. 打包工具链的产物（`out/`）没有一起打进 zip。

---

## 十、相关文档

- [MAKER-PLUGIN.AI.md](MAKER-PLUGIN.AI.md)：给 AI 直接读的逐字版（字段表、校验顺序、完整可照抄示例、结果类型表）。
- [MAKER-FIELDS-AND-LIMITS.md](MAKER-FIELDS-AND-LIMITS.md)：形象包 / 插件包 / 音色包的字段与上限公共底座（含 `代码位置: 文件:行号`）。
- 完整可运行示例（联网、带四类设置项）：`repo\samples\balance-plugin\`（注意：它的 3.3.0 把通道自检挂在 `onUnload` 里，是为了取证；**新插件不要学这一手**）。
