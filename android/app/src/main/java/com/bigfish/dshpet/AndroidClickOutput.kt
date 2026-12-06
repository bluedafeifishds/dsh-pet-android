package com.bigfish.dshpet

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.SoundPool
import android.media.VolumeShaper
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log

/** Short bundled samples use SoundPool, with prepared MediaPlayers as a fallback. */
class AndroidClickOutput(context: Context, uri: String?, private val changed: () -> Unit) : ClickAudio.Output {
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private var pool: SoundPool? = null
    private val ids = mutableMapOf<ClickAudio.Sound, Int>()
    private val loaded = mutableSetOf<Int>()
    private val failedIds = mutableSetOf<Int>()
    private val streams = mutableMapOf<ClickAudio.Sound, Int>()
    private val players = mutableMapOf<ClickAudio.Sound, MediaPlayer>()
    private val prepared = mutableSetOf<ClickAudio.Sound>()
    private var gain = .7f
    private var path = "loading"
    override var failed = false
        private set
    private val timeout = Runnable {
        if (!closed && !ready(ClickAudio.Sound.PRESS)) fail()
    }

    init {
        if (uri == null) loadBundled(context) else loadCustom(context, uri)
        if (!ready(ClickAudio.Sound.PRESS) && !failed) handler.postDelayed(timeout, 5_000)
    }

    private fun loadBundled(context: Context) {
        val resources = mapOf(ClickAudio.Sound.PRESS to R.raw.click_press,
            ClickAudio.Sound.RELEASE to R.raw.click_release)
        try {
            pool = SoundPool.Builder().setMaxStreams(2).setAudioAttributes(attributes).build().also { pool ->
                pool.setOnLoadCompleteListener { current, id, status ->
                    if (!closed && current === this.pool) {
                        if (status == 0) loaded += id else failedIds += id
                        failed = ids.any { (sound, sample) -> sample in failedIds && sound !in prepared }
                        changed()
                    }
                }
                resources.forEach { (sound, resource) -> ids[sound] = pool.load(context, resource, 1) }
            }
        } catch (error: RuntimeException) { Log.e("PetOverlay", "SoundPool unavailable", error) }
        resources.forEach { (sound, resource) ->
            try {
                MediaPlayer.create(context, resource, attributes, AudioManager.AUDIO_SESSION_ID_GENERATE)
                    ?.let { player ->
                        players[sound] = player
                        prepared += sound
                        player.setVolume(gain, gain)
                        player.setOnErrorListener { _, _, _ ->
                            prepared -= sound
                            failed = ids[sound] !in loaded
                            changed()
                            true
                        }
                    }
            } catch (error: RuntimeException) { Log.e("PetOverlay", "Tap fallback unavailable", error) }
        }
        failed = resources.keys.any { !ready(it) && (ids[it] ?: 0) == 0 }
    }

    private fun loadCustom(context: Context, uri: String) {
        val sound = ClickAudio.Sound.PRESS
        val player = MediaPlayer()
        players[sound] = player
        try {
            player.setAudioAttributes(attributes)
            player.setDataSource(context, Uri.parse(uri))
            player.setOnPreparedListener {
                if (!closed && players[sound] === it) {
                    prepared += sound
                    handler.removeCallbacks(timeout)
                    it.setVolume(gain, gain)
                    changed()
                }
            }
            player.setOnErrorListener { _, _, _ -> if (!closed) fail(); true }
            player.prepareAsync()
        } catch (error: Exception) {
            Log.e("PetOverlay", "Cannot open selected tap audio", error)
            fail()
        }
    }

    private fun fail() {
        failed = true
        handler.removeCallbacks(timeout)
        prepared.clear()
        players.values.forEach { it.release() }
        players.clear()
        changed()
    }

    override fun ready(sound: ClickAudio.Sound) = !closed && !failed &&
        (sound in prepared || ids[sound] in loaded)

    override fun play(sound: ClickAudio.Sound, volume: Float): Boolean {
        if (!ready(sound)) return false
        setVolume(volume)
        // dsh153（用户 2026-11-18 听到"倍速 / 只有尾音"）：一次手势只有**一段**样本在播
        // （见 `ClickSoundModule`：按下播前段、松开不补声），所以这里只需要保证
        // **同一样本连点不叠流**，绝不再去掐断正在播的那段——掐断正是"前音被加速"的来源。
        stopReplaced(sound)
        val id = ids[sound]
        if (id != null && id in loaded) {
            val stream = pool?.play(id, gain, gain, 1, 0, 1f) ?: 0
            if (stream != 0) {
                streams[sound] = stream
                path = "pool-${sound.name.lowercase()}"
                return true
            }
        }
        val player = players[sound] ?: return false
        return try {
            player.setVolume(gain, gain)
            player.seekTo(0)
            player.start()
            // dsh111（用户死命令）：用户自选的点击音可能有几秒长，尾部 90ms 用 VolumeShaper
            // 线性淡到 0，消除播完那一下的「咔哒」；内置音效只有几十毫秒，淡出会把整声吃掉，
            // 所以短音频直接跳过（见 [AudioFade.tooShort]）。
            scheduleTailFade(player)
            path = "media-${sound.name.lowercase()}"
            true
        } catch (error: IllegalStateException) {
            Log.e("PetOverlay", "Tap playback failed", error)
            fail()
            false
        }
    }

    /**
     * 掐掉**同一个样本**上一条还在响的流（连点不叠）。
     *
     * 只处理自己：别的样本（松开音）现在根本不播（见 [com.bigfish.dshpet.modules.ClickSoundModule]），
     * 跨样本互掐会把正在播的那段从中间截断，听感就是"前音被加速"——dsh152 踩过这个坑。
     *
     * - SoundPool：按 streamId `stop()`；流已播完时 stop 是空操作。
     * - MediaPlayer：`pause()` + `seekTo(0)`（不能用 `stop()`，那会要求重新 prepare）。
     */
    private fun stopReplaced(keep: ClickAudio.Sound) {
        streams.remove(keep)?.let { stale -> runCatching { pool?.stop(stale) } }
        players[keep]?.let { player ->
            runCatching {
                if (player.isPlaying) {
                    player.pause()
                    player.seekTo(0)
                }
            }
        }
    }

    /**
     * 给 MediaPlayer 挂一条尾部淡出（dsh111）。
     *
     * `VolumeShaper` 是这里唯一能用的官方 API：它直接作用于播放器的输出增益，
     * 到点自动从 1 线性降到 0，不需要逐帧 `setVolume`，也不会改系统音量。
     * `AudioTrack.drain()` 拿不到句柄（MediaPlayer 内部持有），所以用「淡到静音再自然播完」
     * 代替——爆音的根因是"在非零波形上硬切"，不是缺少 drain。
     */
    private fun scheduleTailFade(player: MediaPlayer) {
        val duration = runCatching { player.duration.toLong() }.getOrDefault(0L)
        if (AudioFade.tooShort(duration)) return
        handler.postDelayed({
            if (closed) return@postDelayed
            runCatching {
                player.createVolumeShaper(
                    VolumeShaper.Configuration.Builder()
                        .setDuration(AudioFade.TAIL_MS)
                        .setCurve(AudioFade.shaperTimes(), AudioFade.shaperCurve())
                        .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
                        .build(),
                ).apply(VolumeShaper.Operation.PLAY)
            }.onFailure { Log.w("PetOverlay", "VolumeShaper unavailable", it) }
        }, (duration - AudioFade.TAIL_MS).coerceAtLeast(0L))
    }

    override fun setVolume(volume: Float) {
        gain = volume
        streams.values.forEach { pool?.setVolume(it, gain, gain) }
        prepared.forEach { sound -> players[sound]?.setVolume(gain, gain) }
    }

    override fun diagnostics() = "path=$path loaded=${loaded.size} prepared=${prepared.size}"

    override fun close() {
        if (closed) return
        closed = true
        handler.removeCallbacksAndMessages(null)
        pool?.release()
        pool = null
        players.values.forEach { it.release() }
        players.clear()
        prepared.clear()
        loaded.clear()
        streams.clear()
    }
}
