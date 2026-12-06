package com.bigfish.dshpet.tts;

/**
 * TTS 引擎跨进程接口（dsh125）。
 *
 * 为什么走 AIDL：TTS 推理（不论假引擎还是将来的 onnxruntime）都必须在 **`:tts` 独立进程**里跑。
 * 放在主进程会有两个后果：①推理卡顿时整个悬浮窗帧循环一起卡；②进程内存峰值把桌宠顶掉。
 * 这是项目红线（TTS 单模型 ≤400MB / 整机 ≤600MB，且禁止主进程跑重型推理）。
 *
 * 接口刻意保持**同步 + 极小的面**（4 个方法）：
 * - 假引擎阶段够用，真引擎接进来时只需换 `TtsEngine` 实现，AIDL 不用动；
 * - 队列/命名/落盘全在**主进程**（[com.bigfish.dshpet.pool.TtsQueue]），
 *   `:tts` 进程只做一件事：把文字合成成 WAV 字节。这样将来换引擎不用重写队列。
 */
interface ITtsService {

    /** 引擎自述（写进日志/dump，例如 `fake-sine-16k`）。 */
    String engineName();

    /** 引擎是否可用（假引擎恒真；真引擎要等模型加载完）。 */
    boolean isAvailable();

    /**
     * 合成一段语音，返回**完整 WAV 字节**（含 44 字节头）。
     *
     * 返回 null = 失败（文案过长、引擎未就绪、内部异常）。**不抛异常跨进程**：
     * RemoteException 之外的自定义异常跨进程会变成 Parcelable 问题，返回值约定更稳。
     */
    byte[] synthesize(String text, String voiceId);

    /** 主动释放（模型卸载）。 */
    void shutdown();

    /**
     * dsh127 BYOM：引擎 + 模型的一行状态（`onnx:dfy | onnx dfy 已加载（4/4 图）` 或
     * `fake-sine-16k | fake（未导入模型）`）。
     *
     * 加这个方法是因为"到底加载了哪个引擎"必须能被 dump/UI 观测到——
     * 否则用户导入了模型、界面却毫无变化，谁也说不清是没导入成功还是引擎没切。
     */
    String status();

    /**
     * dsh149：**指定下一次合成用哪个音色包**（形象 ↔ 音色绑定的落地口）。
     *
     * @param modelId 模型目录名（`filesDir/tts_models/<modelId>`）；空串 = 自动（谁先谁上）；
     *                字符串 `builtin` = 强制用内置极简音色，即使有导入的包也不用。
     * @return 切换后的 [status] 一行，调用方直接拿去 Toast / 日志。
     *
     * 实现约定：只记下"想要谁"并丢掉当前引擎，**绝不在这里同步建图**——
     * 大包建图要几秒，跨进程调用会把主进程 UI 卡住（用户明确要求后台线程 + 提示）。
     */
    String selectVoice(String modelId);

    /**
     * dsh173：**上一次合成产生了多少个语义码**（`codes`）。
     *
     * 为什么要暴露它：`TtsPipeline.MAX_STEPS = 120` 是硬截断上限，
     * `codes == MAX_STEPS` 就是「这句被截断了」的**铁证** —— 与字数、音素数、
     * 参考音频、模型版本**全都无关**。有了这个数，调用方不必再猜"多少字会打满"。
     *
     * 返回 -1 = 还没有成功合成过（或上次失败）。
     *
     * **为什么不改 `synthesize` 的签名**：它是热路径，加返回值包装类会让整个
     * Parcelable 面变大；这个数只是诊断/判定用的旁路信息，独立方法更轻。
     */
    int lastCodes();
}