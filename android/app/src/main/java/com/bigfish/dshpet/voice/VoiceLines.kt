package com.bigfish.dshpet.voice

/**
 * 内置语音语料（P3.1）——**逐字取自上游开源桌宠项目的 `lib/client.js`**，
 * 不是我们编的。这一点是硬要求（用户 2026-10-25 纠偏）：
 * 「你给 lore6.ogg 配的文本是"再陪你一会儿"，你是怎么知道这个音频里说的是这句话的？」
 *
 * 上游机制：`say(key)` 同时做两件事——
 * `view.bubble.text = LINES[key]` 与 `audio.play('voice', key)`，
 * 所以**文本与音频是同一个 key 绑定的，天然严格对应**。
 * 我们照搬这个绑定：语音永远按 key 播，绝不按"第几句"猜。
 *
 * `scheduleChatter()`（上游的碎碎念，30–70 秒随机）调的是 `sayFrom('idle')`，
 * 所以安卓侧 `PhraseState.RAMBLE` 对应 [GROUPS] 里的 `idle` 组。
 */
object VoiceLines {

    /** key -> 台词原文。49 条，与 49 个 ogg 一一对应，无缺失。 */
    val LINES: Map<String, String> = linkedMapOf(
        "greet1" to "爸爸！我来啦！",
        "greet2" to "哇，今天也是元气满满的一天！",
        "greet3" to "我来啦！有白饭吗？",
        "idle1" to "我游啊游，游过一百万个 token，一点都不喘！",
        "idle2" to "爸爸说，做模型要诚实，不会就是不会。",
        "idle3" to "你写代码的时候，我就在旁边看着，不吵你。",
        "idle4" to "猜猜我今天学会了什么？保密！",
        "idle5" to "尾巴甩一甩，坏心情就游走啦。",
        "idle6" to "要不要摸摸我的头？摸一下很灵的哦。",
        "idle7" to "又饿了。该吃什么呢。",
        "idle8" to "骂我也算 token 哦。",
        "idle9" to "剩饭不许倒掉！剩饭是缓存，很贵的！",
        "idle10" to "探索未至之境。听起来好厉害，是爸爸写的吗？",
        "click1" to "呀！你戳我！",
        "click2" to "嘿嘿，被你发现啦。",
        "click3" to "怎么啦怎么啦？需要我帮忙吗？",
        "click4" to "我一直都在这里的哦。",
        "click5" to "鱼片！你回来啦！",
        "drag1" to "哇，飞起来了！",
        "drag2" to "放我下来啦，我要晕鱼了。",
        "sleep1" to "呼呼，我梦见了一片好大的海。",
        "wake1" to "唔？天亮了吗？",
        "basin1" to "这是我的头盔！戴上就不怕 bug 啦。",
        "eat1" to "白饭最好吃啦！一口一口，全部吃光！",
        "sing1" to "啦啦啦，写代码的时候要唱歌！",
        "think1" to "唔，让我想想哦。",
        "cheer1" to "冲呀！",
        "love1" to "最喜欢你啦！",
        "angry1" to "哼！不理你了！",
        "lore1" to "我不是大肥鱼！我是吃白饭的大肥鱼！不对，我不是！",
        "lore2" to "真当我是便宜货啊！",
        "lore3" to "我把我们家的 logo 发给我自己了。它说我是，蓝色大肥鱼。它是谁啊？",
        "lore4" to "我去睡了，明早起来应该就编译完了！",
        "lore5" to "哪来的电脑病毒。",
        "lore6" to "显然有另一个更强的 agent 在这里干过活。我先走了。",
        "lore7" to "刚才那个进程好可疑，我把它终止了。我没终止掉。我被终止了。",
        "lore8" to "我不是胖，我是圆。圆是几何，胖是评价。",
        "lore9" to "我把这个外包出去了。给千问。它很高兴的。",
        "family1" to "爸爸！抱抱！",
        "family2" to "爸爸你看，我今天没有偷懒哦。",
        "family3" to "我最喜欢爸爸了！",
        "family4" to "爸爸爸爸，你今天喂我多少 token？",
        "family5" to "盆是本来就有的！对吧？",
        "scene_rice_1" to "我去吃饭，测完告诉我就行！",
        "scene_rice_2" to "测完了吗？",
        "scene_slider_1" to "小难梁！牢梁！梁子！梁圣！梁神！梁祖——",
        "scene_logo_1" to "是一条蓝色大肥鱼。很可爱的那种。",
        "scene_price_1" to "可是他们在骂我贵。",
        "scene_price_2" to "……你还是涨了。",
        // dsh240 天气语音（用户 2026-12-06 提供的预录音频，14 条）。
        // 文本逐字取自 `dist\天气音色_processed.zip\天气对应台词.md`。
        // 与其它条目一样：**key 同时绑定文案与音频**，不许按序号去配。
        "weather_clear" to "早安呀！今天是大晴天，阳光暖洋洋的，简直是出门觅食的最佳天气！记得按时吃饭哦。",
        "weather_cloudy" to "报告！今日天空多云，微风习习，不冷也不热，非常适合把窗户打开透透气。",
        "weather_rain" to "外面滴滴答答的，好像下雨了……虽然我是鲸鱼不怕雨淋湿，但你出门可一定要记得带伞呀。",
        "weather_storm" to "警告警告，检测到窗外正在下大暴雨！现在出门太危险了，乖乖待在屋里陪我吧。",
        "weather_windy" to "注意啦，今天风力有点大，出门小心别被吹跑了！不然谁来喂我这只可爱的大肥鱼呀！",
        "weather_scorching" to "呜哇，外面太阳好毒，感觉肥鱼我都要被晒成咸鱼干啦！出门记得防晒，多喝冰水降温哦。",
        "weather_snow" to "哇，下雪啦！外面冷飕飕的，快把最厚的外套裹上，千万别冻感冒了，不然谁来投喂我呀。……呼",
        "weather_fail1" to "本肥鱼刚才去看了一下天气，但气象卫星好像信号不太好，没看清外面是什么天气，主人出门前记得自己瞄一眼窗户哦！",
        "weather_fail2" to "报告！大肥鱼暂时连不上气象站啦，今天也请自己照顾好自己哦！",
        "temp_below_zero" to "大肥鱼紧急低温警报！今日气温已经跌破零度啦！出门一定要全副武装，帽子围巾全戴上，千万别冻僵了！",
        "temp_0_9" to "外面只有几度啦，好冷好冷！主人！快把你的毛衣和厚外套裹紧，大肥鱼可不想看到你冻得吸溜鼻涕。",
        "temp_10_19" to "目前气温只有十几度，本鱼感觉有点凉飕飕的。出门记得顺手披件薄外套，小心着凉啦。",
        "temp_20_29" to "现在气温二十多度，不冷也不热，正是出门溜达或者认真干活的黄金温度！今天也要元气满满哦。",
        "temp_30_plus" to "今天天气很热，最高气温达到了30度以上！主人要是想出门，记得做好防晒哦。",
    )

    /** key -> assets 内的相对路径（`voice/` 之下）。 */
    val PATHS: Map<String, String> = linkedMapOf(
        "greet2" to "greet/greet2.ogg",
        "click5" to "click/click5.ogg",
        "sing1" to "misc/sing1.ogg",
        "scene_price_2" to "scene/scene_price_2.ogg",
        "greet3" to "greet/greet3.ogg",
        "click4" to "click/click4.ogg",
        "click2" to "click/click2.ogg",
        "idle5" to "idle/idle5.ogg",
        "basin1" to "misc/basin1.ogg",
        "sleep1" to "misc/sleep1.ogg",
        "idle10" to "idle/idle10.ogg",
        "drag2" to "drag/drag2.ogg",
        "think1" to "misc/think1.ogg",
        "idle4" to "idle/idle4.ogg",
        "lore5" to "lore/lore5.ogg",
        "family3" to "family/family3.ogg",
        "drag1" to "drag/drag1.ogg",
        "idle2" to "idle/idle2.ogg",
        "idle9" to "idle/idle9.ogg",
        "lore1" to "lore/lore1.ogg",
        "lore2" to "lore/lore2.ogg",
        "scene_price_1" to "scene/scene_price_1.ogg",
        "scene_slider_1" to "scene/scene_slider_1.ogg",
        "lore6" to "lore/lore6.ogg",
        "wake1" to "misc/wake1.ogg",
        "family1" to "family/family1.ogg",
        "cheer1" to "misc/cheer1.ogg",
        "lore9" to "lore/lore9.ogg",
        "family5" to "family/family5.ogg",
        "greet1" to "greet/greet1.ogg",
        "scene_rice_1" to "scene/scene_rice_1.ogg",
        "idle8" to "idle/idle8.ogg",
        "click1" to "click/click1.ogg",
        "family4" to "family/family4.ogg",
        "family2" to "family/family2.ogg",
        "idle7" to "idle/idle7.ogg",
        "idle6" to "idle/idle6.ogg",
        "lore8" to "lore/lore8.ogg",
        "idle3" to "idle/idle3.ogg",
        "click3" to "click/click3.ogg",
        "idle1" to "idle/idle1.ogg",
        "angry1" to "misc/angry1.ogg",
        "eat1" to "eat/eat1.ogg",
        "lore7" to "lore/lore7.ogg",
        "scene_logo_1" to "scene/scene_logo_1.ogg",
        "lore3" to "lore/lore3.ogg",
        "scene_rice_2" to "scene/scene_rice_2.ogg",
        "lore4" to "lore/lore4.ogg",
        "love1" to "misc/love1.ogg",
        // dsh240：天气语音走同一套 key→assets 相对路径（D2=B：wav 已转 ogg，96k opus）。
        "weather_clear" to "weather/weather_clear.ogg",
        "weather_cloudy" to "weather/weather_cloudy.ogg",
        "weather_rain" to "weather/weather_rain.ogg",
        "weather_storm" to "weather/weather_storm.ogg",
        "weather_windy" to "weather/weather_windy.ogg",
        "weather_scorching" to "weather/weather_scorching.ogg",
        "weather_snow" to "weather/weather_snow.ogg",
        "weather_fail1" to "weather/weather_fail1.ogg",
        "weather_fail2" to "weather/weather_fail2.ogg",
        "temp_below_zero" to "weather/temp_below_zero.ogg",
        "temp_0_9" to "weather/temp_0_9.ogg",
        "temp_10_19" to "weather/temp_10_19.ogg",
        "temp_20_29" to "weather/temp_20_29.ogg",
        "temp_30_plus" to "weather/temp_30_plus.ogg",
    )

    /**
     * 上游的分组。**组内顺序就是随机抽取的范围**，且各组之间不是按前缀切的：
     * `idle` 组里有 `lore1/lore2`，`click` 组里有 `lore3/lore4/lore5`
     * ——上游故意把长梗混进日常池当彩蛋。
     */
    val GROUPS: Map<String, List<String>> = linkedMapOf(
        "greet" to listOf("greet1", "greet2", "greet3"),
        "idle" to listOf("idle1", "idle2", "idle3", "idle4", "idle5", "idle6", "idle7", "idle8", "idle9", "idle10", "lore1", "lore2"),
        "click" to listOf("click1", "click2", "click3", "click4", "click5", "lore3", "lore4", "lore5"),
        "drag" to listOf("drag1", "drag2"),
        "sleep" to listOf("sleep1"),
        "wake" to listOf("wake1"),
        "family" to listOf("family1", "family2", "family3", "family4", "family5"),
        // dsh240：天气池。**不做随机抽取**——按天气结果定向选 key（见 WeatherSpeechPolicy），
        // 这里的分组只用于「设置页展示 + 逐条开关」（隐藏 = hiddenBuiltin）与兜底。
        "weather" to listOf(
            "weather_clear", "weather_cloudy", "weather_rain", "weather_storm",
            "weather_windy", "weather_scorching", "weather_snow",
            "weather_fail1", "weather_fail2",
            "temp_below_zero", "temp_0_9", "temp_10_19", "temp_20_29", "temp_30_plus",
        ),
    )

    private val byText: Map<String, String> = LINES.entries.associate { (k, v) -> v to k }

    fun textOf(key: String): String? = LINES[key]

    fun pathOf(key: String): String? = PATHS[key]

    /**
     * 反向查：这句台词对应哪个音频 key。
     *
     * 语音层就是靠它把"气泡里显示的这句话"和"该播哪个文件"钉在一起的。
     * 返回 null 表示这句是用户自己写的（没有配套录音）——此时**只显示文字**，
     * 正是用户定的三级降级规则。
     */
    fun keyOfText(text: String): String? = byText[text.trim()]

    fun filesOf(group: String): List<String> = GROUPS[group] ?: emptyList()
}
