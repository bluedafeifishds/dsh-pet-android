package com.example.balance;

import com.bigfish.dshpet.plugin.api.Balance;
import com.bigfish.dshpet.plugin.api.BalanceProvider;
import com.bigfish.dshpet.plugin.api.NetReply;
import com.bigfish.dshpet.plugin.api.NotifyResult;
import com.bigfish.dshpet.plugin.api.PlayResult;
import com.bigfish.dshpet.plugin.api.Plugin;
import com.bigfish.dshpet.plugin.api.PluginContext;
import com.bigfish.dshpet.plugin.api.SpeakResult;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

/**
 * 示例插件：**真的联网**读一个公开接口，把读到的一个数字当成"余额"报给宿主。
 *
 * <p>为什么一定要联网：这个示例的全部价值是证明 **NETWORK 能力真的被执行过**。
 * 如果它返回本地常量，"插件能不能联网"就只是纸面功能 —— 用户看到的数字永远不会变。
 *
 * <p>它读的是国内可直接访问的公开接口（一言），每次返回的 `id` 都不一样，
 * 所以**每点一次「读一次余额」数字都会变**，这就是"确实联网了"的直接证据。
 * 它读的不是任何人的真实账户，README 与插件详情页都写清了这一点。
 *
 * <p>三件照做：实现 {@link Plugin} 与能力接口、提供**无参构造**、`onLoad` 里不做耗时的事。
 *
 * <p>联网注意（宿主契约）：
 * <ul>
 *   <li>只能走 {@code ctx.net.get(url)}，**拿不到 socket/OkHttp/Context**；
 *   <li>URL 的域名必须在 {@code manifest.json} 的 {@code permissions} 里逐条申请（`NETWORK:api.github.com`），
 *       用户逐个点过同意才发得出去；否则得到 {@link NetReply.Denied}，一个字节都不会发出。
 * </ul>
 */
public final class BalancePlugin implements Plugin, BalanceProvider {

    private static final String ENDPOINT = "https://v1.hitokoto.cn/?encode=json&c=d";

    private PluginContext context;

    @Override
    public void onLoad(PluginContext context) {
        this.context = context;
        // dsh299：把读到的设置打一行日志 —— 这是"用户填的值真的到了插件手里"的唯一直接证据
        // （文件里有值 ≠ 插件读到了值，两条链路）。读不到就打 null，别假装有值。
        // ⚠️ secret 只打"有没有填"，**绝不打印值**（宿主与插件都不该把它写进日志）。
        String secret = context.setting("demoSecret");
        context.log("balance demo loaded; sourceNote=" + context.setting("sourceNote")
                + " showRaw=" + context.setting("showRaw")
                + " sourceStyle=" + context.setting("sourceStyle")
                + " demoSecret=" + (secret == null || secret.isEmpty() ? "empty" : "set"));
        // dsh339：五条通道自检。宿主现在是**先标已启用、再跑 onLoad**（失败回滚），所以下面
        // 这几行**不再**恒为 `Denied(DISABLED)` —— 结局取决于用户授权：授权过就是 Accepted/Ok，
        // 没授权才是 `Denied(PERMISSION_MISSING)`。两处日志（onLoad 与「读一次余额」）留着，
        // 正好把「同一份权限在启用瞬间与用户点击时结局一致」实测出来。
        probeChannels("onLoad");
    }

    /**
     * 五条通道各调一次，把**结局**打出来 —— 示例的价值是演示"怎么判结果"，不是保证成功。
     *
     * <p>结局含义：`Accepted`/`Ok` = 宿主受理（异步的，不是说已经播完）；
     * `Denied` = 用户没授这条权限（或插件还没启用）；`Muted` = 桌宠此刻不该出声
     * （应用内隐藏 / 用户暂停），不是错误；`NeedsSystem` = 系统那一级没授通知权限；
     * `Failed(reason)` = 参数或名字不对，reason 是给用户看的短句。
     */
    private void probeChannels(String when) {
        if (context == null) {
            return;
        }
        SpeakResult speaking = context.getSpeech().speak("我是余额示例插件，来打个招呼。", 4000L);
        context.log("channels[" + when + "] speech -> " + describe(speaking));

        PlayResult sound = context.getSound().play("click");
        context.log("channels[" + when + "] sound(click) -> " + describe(sound));

        PlayResult animation = context.getAnimation().play("idle", false);
        context.log("channels[" + when + "] animation(idle) -> " + describe(animation));

        // key 固定 = 演示"同一件事"：再发一次是替换，不是叠加。
        NotifyResult notification = context.getNotify().post(
                "balance-demo", "余额示例", "这是一条来自插件的提醒");
        context.log("channels[" + when + "] notify(balance-demo) -> " + describe(notification));

        byte[] payload = ("hello from balance demo @ " + System.currentTimeMillis())
                .getBytes(StandardCharsets.UTF_8);
        boolean written = context.getFiles().write("state.txt", payload);
        byte[] readBack = context.getFiles().read("state.txt");
        boolean same = readBack != null && Arrays.equals(payload, readBack);
        List<String> names = context.getFiles().list();
        context.log("channels[" + when + "] files write=" + written
                + " readBackSame=" + same
                + " bytes=" + (readBack == null ? -1 : readBack.length)
                + " list=" + names);
    }

    /** 把 sealed result 打成一句人话：`Accepted` / `Ok` / `Failed(原因)`。 */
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

    @Override
    public void onUnload() {
        if (context != null) {
            // 这里是示例里**唯一能随时看到真实结局**的地方：停用发生在"插件还是启用状态"
            // 的那一瞬（宿主先跑 onUnload 再把 enabled 置 false），所以五条通道会按你的授权
            // 如实回答（Accepted/Ok/Denied/Muted）。点「读一次余额」也能看到，但那条路有
            // 5 分钟节流；dsh339 起 onLoad 里也**不再**恒为 Denied（见上面那段说明）。
            probeChannels("onUnload");
            context.log("balance demo unloaded");
        }
    }

    /**
     * 余额 = 刚才那次请求里剩下的额度。
     *
     * <p>返回 null = "这次读不到"（宿主会保留上一次的值并标"暂时读不到"）。
     * **不要为了失败返回 0** —— 那会被当成"真的没钱"去切动作。
     */
    @Override
    public Balance currentBalance() {
        if (context == null) {
            return null;
        }
        // 故意**不**在这里跑通道自检：这个函数每点一次「读一次余额」就跑一次（还有 5 分钟节流），
        // 每次都让桌宠说话 + 发通知会变成噪音。自检放在 onLoad / onUnload（见上）。
        NetReply reply = context.getNet().get(ENDPOINT);
        if (!(reply instanceof NetReply.Ok)) {
            // Denied / Failed / Unavailable 都归"这次读不到"，具体原因宿主已经打了日志。
            return null;
        }
        String body = ((NetReply.Ok) reply).getBody();
        long remaining = extractId(body);
        if (remaining < 0L) {
            return null;
        }
        // 币种不写人民币：这个数字不是钱，写 CNY 会让人以为那是真实余额。
        // source 会被详情页展示成「插件自述：…」，所以把"这是示例数据"直接写进去。
        //
        // 用户填的设置（dsh299）：`PluginContext.setting(key)` 返回"用户填的 ?: 作者声明的默认值"。
        // **只在 onLoad 读一次**是宿主契约 —— 所以这里读的是宿主启用时捕获的那份值，
        // 用户改完保存后宿主会停用+启用重建一次，插件这边不需要监听任何东西。
        String note = context.setting("sourceNote");
        if (note == null || note.trim().isEmpty()) {
            note = "一言随机 id（示例数据，不是余额）";
        }
        // choice 的用法：一个字符串，插件自己解释。
        if ("简洁".equals(context.setting("sourceStyle")) && note.length() > 12) {
            note = note.substring(0, 12) + "…";
        }
        if ("true".equals(context.setting("showRaw"))) {
            note = note + "（原始 " + remaining + "）";
        }
        return new Balance(
                (double) remaining,
                "HITOKOTO",
                System.currentTimeMillis(),
                note);
    }

    /**
     * 从 JSON 里取 `"remaining":N`。
     *
     * <p>故意不引 JSON 库：插件越轻越好，示例也不要带依赖。真实插件该用自己的 JSON 解析。
     */
    private static long extractId(String body) {
        if (body == null) {
            return -1L;
        }
        int at = body.indexOf("\"id\":");
        if (at < 0) {
            return -1L;
        }
        int i = at + "\"id\":".length();
        while (i < body.length() && Character.isWhitespace(body.charAt(i))) {
            i++;
        }
        int start = i;
        while (i < body.length() && Character.isDigit(body.charAt(i))) {
            i++;
        }
        if (i == start) {
            return -1L;
        }
        return Long.parseLong(body.substring(start, i));
    }
}
