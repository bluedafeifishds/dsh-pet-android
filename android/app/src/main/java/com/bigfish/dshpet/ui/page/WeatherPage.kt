package com.bigfish.dshpet.ui.page

// 外壳 / 卡片 / 配色等公共件都在 ui 包里（本文件是从那里拆出来的，所以按包导入）。
import com.bigfish.dshpet.ui.*

import android.Manifest
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import com.bigfish.dshpet.PetOptions
import com.bigfish.dshpet.PetRuntime
import com.bigfish.dshpet.SettingsRepository
import com.bigfish.dshpet.R
import com.bigfish.dshpet.WeatherKind
import com.bigfish.dshpet.weather.NetworkClient
import com.bigfish.dshpet.weather.WeatherCache
import com.bigfish.dshpet.weather.WeatherCities
import com.bigfish.dshpet.weather.WeatherCity
import com.bigfish.dshpet.weather.WeatherPipeline
import com.bigfish.dshpet.weather.DevicePlace
import com.bigfish.dshpet.weather.DevicePlaceStore
import com.bigfish.dshpet.weather.Place
import com.bigfish.dshpet.weather.PlaceResolver
import com.bigfish.dshpet.weather.WeatherLocation
import com.bigfish.dshpet.weather.WeatherProbe
import com.bigfish.dshpet.weather.WeatherSnapshot
import com.bigfish.dshpet.weather.WeatherSpeechPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * 天气（213：系统天气优先 + 212 网络/城市表降级）。
 *
 * 用户 2026-12-04 验收口径：这一版**只能查，还不会说话**。
 * - 先读 ColorOS `oplus_weather_info`：读到 ⇒ 显示“手机自带天气”，不发网络请求；
 * - 读不到/不可用 ⇒ 走 212 的联网开关 + 100 城手选 + Open-Meteo + 缓存；
 * - 来源行必须能分辨「手机自带天气」/「网络」；失败按手动/自动分（手动行内提示，自动静默）。
 *
 * 网络只在 [NetworkClient]（天气专用单文件）里发生；本页不碰 `PetOverlayService`。
 */
@Composable
fun WeatherPage(options: PetOptions, onChanged: (PetOptions) -> Unit) {    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // dsh250：试听需要母宠（sayWeather 找不到母宠会静默返回）⇒ 没启动时置灰并说明。
    val running by PetRuntime.state.collectAsState()
    val cities = remember { WeatherCities.load(context) }
    val city = WeatherCities.find(cities, options.weatherCity)
    val deviceMode = options.weatherDeviceMode
    var devicePlace by remember { mutableStateOf(DevicePlaceStore.load(context.filesDir)) }

    var snapshot by remember(options.weatherCity, options.weatherDeviceMode) {
        // dsh247：最后一次操作赢 —— 当前位置模式优先读 device 缓存，否则读手选城市缓存。
        mutableStateOf(
            if (options.weatherDeviceMode) {
                WeatherCache.load(context.filesDir, DevicePlaceStore.CITY_ID)
                    ?: WeatherCache.load(context.filesDir, options.weatherCity)
            } else {
                WeatherCache.load(context.filesDir, options.weatherCity)
                    ?: WeatherCache.load(context.filesDir, DevicePlaceStore.CITY_ID)
            },
        )
    }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    /** dsh256：宠物没启动 + 查询失败 ⇒ 应用内对话框（用户明确不要 Toast/通知）。 */
    var showNoPetDialog by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var systemWeather by remember { mutableStateOf<WeatherProbe.SystemWeather?>(null) }
    var systemChecked by remember { mutableStateOf(false) }
    /** dsh245：刷新中（按钮显示「正在读取…」并临时禁用）。 */
    var probing by remember { mutableStateOf(false) }
    /** dsh246：定位中（「更新定位」按钮态）与最近一次定位结果提示。 */
    var locating by remember { mutableStateOf(false) }
    /** dsh261：刚定位成功的时间戳；5 秒内禁止手选城市的后台刷新抢跑（旧 LaunchedEffect）。 */
    var locationSavedAt by remember { mutableStateOf(0L) }
    var locationNote by remember { mutableStateOf<String?>(null) }

    /**
     * dsh241：天气播报的唯一出口（页面侧）。**只调 [WeatherPipeline]**，不直接碰服务。
     *
     * ⚠️ 必须声明在 `probeSystem()` **之前**：Kotlin 的局部函数不做提升，写在后面会
     * "Unresolved reference"（本批真踩过，编译期就红）。
     */
    fun maybeSpeak(
        kind: WeatherKind?,
        text: String?,
        tempC: Double?,
        fail: WeatherSpeechPolicy.Fail?,
        active: Boolean,
    ) {
        val outcome = WeatherPipeline.requestOutcome(
            context = context,
            kind = kind,
            text = text,
            tempC = tempC,
            fail = fail,
            active = active,
            options = options,
        )
        val key = outcome.key
        if (key != null) {
            Log.i("WeatherQuery", "pipeline request=$key active=$active")
        } else {
            val block = outcome.block
            Log.i(
                "WeatherSay",
                "blocked reason=${block?.reason ?: "unknown"} needMs=${block?.needMs ?: 0} active=$active",
            )
            // dsh250：冷却提示的秒数从**实际命中的常量**算（2s/60s/30min/2min 都可能）。
            if (active && block != null && block.needMs > 0L) {
                val seconds = ((block.needMs + 999L) / 1000L).toInt()
                Toast.makeText(
                    context,
                    context.getString(R.string.weather_wait_moment_seconds, seconds),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            // dsh256：失败台词需要宠物；没启动就没有任何可见反馈 ⇒ 应用内对话框。
            if (block?.reason == "noPet" && fail != null) {
                showNoPetDialog = true
            }
        }
    }

    /**
     * 重新读一次系统天气 key。
     *
     * dsh245：用户报「手机自带天气没办法刷新了」——根因是**按钮名误导**：
     * 这里只能 `Settings.Secure` 重读厂商 key，**不能强制系统天气 App 更新它**；
     * 系统没更新时读出的对象与上次相等，界面不动、也没有任何反馈 ⇒ 体感"点了没反应"。
     * 所以 manual=true 时：按钮进入「正在读取…」+ 读完 Toast，并给「改用联网天气」出口。
     */
    fun probeSystem(manual: Boolean = false) {
        if (manual) probing = true
        val raw = WeatherProbe.read(context.applicationContext)
        val parsed = WeatherProbe.parse(raw)
        systemWeather = parsed
        systemChecked = true
        // 这条是本批唯一必须看的日志：读不到也要留下 raw=null。
        Log.i(
            "WeatherSrc",
            "sys raw=${raw?.length} parsed=${if (WeatherProbe.isUsable(parsed)) parsed?.text else "null"} " +
                "city=${parsed?.city ?: "null"} code=${parsed?.cityCode ?: "null"}",
        )
        // dsh240 T1：系统天气可用 ⇒ 按结果说一句。读不到不算失败（不播 fail）。
        if (WeatherProbe.isUsable(parsed)) {
            maybeSpeak(kind = null, text = parsed?.text, tempC = parsed?.temperatureC, fail = null, active = false)
        }
        if (manual) {
            probing = false
            Toast.makeText(
                context,
                context.getString(R.string.weather_sys_reread_done),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    LaunchedEffect(Unit) { if (options.weatherEnabled) probeSystem() }

    /** 一次联网查询（手选城市 / 定位坐标共用）。 */
    fun fetchAt(lat: Double, lon: Double, cityId: String, manual: Boolean) {
        if (loading) return
        loading = true
        if (manual) error = null
        Log.i("WeatherQuery", "fetch city=$cityId manual=$manual lat=$lat lon=$lon")
        scope.launch {
            val result = withContext(Dispatchers.IO) { NetworkClient.fetch(lat, lon) }
            Log.i("WeatherQuery", "fetch result=${result::class.simpleName} city=$cityId")
            when (result) {
                is NetworkClient.Result.Ok -> {
                    val fresh = WeatherSnapshot(
                        cityId = cityId,
                        kind = result.kind,
                        temperatureC = result.temperatureC,
                        fetchedAt = System.currentTimeMillis(),
                    )
                    WeatherCache.save(context.filesDir, fresh)
                    snapshot = fresh
                    maybeSpeak(
                        kind = result.kind, text = null, tempC = result.temperatureC,
                        fail = null, active = manual,
                    )
                }
                is NetworkClient.Result.Failed -> {
                    if (manual) {
                        error = when (result.reason) {
                            NetworkClient.Reason.NETWORK -> context.getString(R.string.weather_fail_network)
                            NetworkClient.Reason.SERVER -> context.getString(R.string.weather_fail_server)
                            NetworkClient.Reason.DATA -> context.getString(R.string.weather_fail_data)
                        }
                    }
                    maybeSpeak(
                        kind = null, text = null, tempC = null,
                        fail = when (result.reason) {
                            NetworkClient.Reason.DATA -> WeatherSpeechPolicy.Fail.DATA
                            else -> WeatherSpeechPolicy.Fail.NETWORK
                        },
                        active = manual,
                    )
                }
            }
            loading = false
        }
    }

    fun refresh(manual: Boolean) {
        // dsh253：定位中不许后台刷新抢跑（旧请求会在定位成功后把城市写回手选值）。
        if (locating && !manual) return
        // dsh261：刚定位成功的 5 秒内也不许手选城市后台刷新抢跑 —— 旧 composition 的
        // LaunchedEffect 会在定位后仍按旧选项跑一次，把刚切好的 device 模式覆盖回手选城市。
        if (!manual && devicePlace != null &&
            System.currentTimeMillis() - locationSavedAt < 5_000L
        ) {
            Log.i("WeatherQuery", "skip manual refresh: just located")
            return
        }
        // dsh247：当前位置模式用缓存坐标，**绝不重新定位**。
        if (deviceMode) {
            val place = devicePlace ?: return
            fetchAt(place.lat, place.lon, DevicePlaceStore.CITY_ID, manual)
            return
        }
        val target = city ?: return
        fetchAt(target.lat, target.lon, target.id, manual)
    }

    /** 反查城市名：只用于显示，失败返回 null（不天气查询）。 */
    fun reverseName(lat: Double, lon: Double): String? = runCatching {
        if (!android.location.Geocoder.isPresent()) return@runCatching null
        val geocoder = android.location.Geocoder(context, java.util.Locale.getDefault())
        geocoder.getFromLocation(lat, lon, 1)?.firstOrNull()
            ?.let { it.locality ?: it.subAdminArea ?: it.adminArea }
    }.getOrNull()

    /** 城市名 → 坐标：内置表 → geocoding → null（调用方转手选/提示）。 */
    fun resolvePlace(name: String): Place? {
        val hit = PlaceResolver.resolve(name, cities) { query ->
            val g = NetworkClient.fetchGeocode(query)
            Log.i("WeatherQuery", "geocode name=$query hit=${if (g != null) "geocode" else "miss"}")
            g
        }
        if (hit != null && hit.source == Place.Source.TABLE) {
            Log.i("WeatherQuery", "geocode name=$name hit=table")
        }
        return hit
    }

    fun failLocation(reason: String) {
        Log.i("WeatherQuery", "fallback result=none reason=$reason")
        locationNote = null
        error = context.getString(R.string.weather_location_failed)
    }

    /**
     * 定位失败/被拒的降级（quick-raven 拍板顺序 A→C→提示，且**不许把 deviceMode 置 true**）：
     * ① **device.json 旧坐标**（上次定位的地方，注明"可能不是现在"）；
     * ② 手选城市（已有）；
     * ③ 系统缓存城市（表 → geocoding）；
     * ④ 提示「读不到位置」。
     */
    fun fallbackAfterLocation(reason: String) {
        Log.i("WeatherQuery", "fallback reason=$reason deviceMode=$deviceMode")
        val old = devicePlace
        val sys = systemWeather
        when {
            old != null -> {
                // dsh256：更新定位失败但手里有上次坐标 ⇒ 仍切回内容位置模式（有坐标，状态自洽），
                // 否则用户手选城市后再点更新定位会永远切不回来（真机 2026-12-06 报障）。
                if (!options.weatherDeviceMode || options.weatherCity.isNotBlank()) {
                    SettingsRepository.save(SettingsRepository.current().copy(weatherDeviceMode = true, weatherCity = ""))
                    Log.i("WeatherQuery", "persist deviceMode=true (fallback old place)")
                }
                locationNote = context.getString(R.string.weather_location_last_known)
                if (options.weatherOnlineFirst) {
                    fetchAt(old.lat, old.lon, DevicePlaceStore.CITY_ID, manual = true)
                } else {
                    probeSystem(manual = true)
                }
            }
            options.weatherOnlineFirst && city != null -> {
                locationNote = context.getString(R.string.weather_location_from_cache)
                fetchAt(city.lat, city.lon, city.id, manual = true)
            }
            options.weatherOnlineFirst -> {
                val name = sys?.city?.takeIf { it.isNotBlank() }
                val place = name?.let { resolvePlace(it) }
                if (place != null) {
                    locationNote = context.getString(R.string.weather_location_from_cache)
                    fetchAt(place.lat, place.lon, "geocode:$name", manual = true)
                } else {
                    failLocation("no-cache-city")
                }
            }
            WeatherProbe.isUsable(sys) -> {
                locationNote = context.getString(R.string.weather_location_from_cache)
                probeSystem(manual = true)
            }
            else -> failLocation("no-system-weather")
        }
    }

    /** 真定位（只在用户点「更新定位」后调用；启动/进页不碰）。 */
    fun locateAndFetch() {
        if (locating) return
        locating = true
        error = null
        locationNote = null
        Log.i("WeatherQuery", "location start")
        scope.launch {
            val coords = withContext(Dispatchers.IO) { WeatherLocation.current(context) }
            Log.i("WeatherQuery", "location result=${coords != null}")
            if (coords == null) {
                locating = false
                fallbackAfterLocation("location-null")
                return@launch
            }
            val name = withContext(Dispatchers.IO) { reverseName(coords.first, coords.second) }
                ?: "当前位置"
            val place = DevicePlace(
                lat = coords.first, lon = coords.second,
                name = name, at = System.currentTimeMillis(),
            )
            withContext(Dispatchers.IO) { DevicePlaceStore.save(context.filesDir, place) }
            devicePlace = place
            // 最后一次操作赢：定位成功 ⇒ 持久切到"当前位置"。
            SettingsRepository.save(SettingsRepository.current().copy(weatherDeviceMode = true, weatherCity = ""))
            // dsh261：直接写一次仓库（磁盘真值），不依赖父层是否立刻重组/是否会带着旧 options 再保存。
            runCatching {
                SettingsRepository.save(
                    SettingsRepository.options.value.copy(weatherDeviceMode = true, weatherCity = ""),
                )
            }
            locationSavedAt = System.currentTimeMillis()
            Log.i("WeatherQuery", "persist deviceMode=true name=$name old=${options.weatherDeviceMode} direct=true")
            locationNote = context.getString(R.string.weather_current_location, name)
            Log.i("WeatherQuery", "location saved name=$name")
            if (options.weatherOnlineFirst) {
                fetchAt(coords.first, coords.second, DevicePlaceStore.CITY_ID, manual = true)
            } else {
                // 本地路线：定位只用来显示城市，天气仍读手机自带缓存。
                probeSystem(manual = true)
            }
            locating = false
        }
    }

    /** 权限弹窗：**只在点「更新定位」时**注册并触发（不点不弹）。 */
    val locationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        Log.i("WeatherQuery", "permission granted=$granted")
        if (granted) locateAndFetch() else fallbackAfterLocation("permission-denied")
    }

    fun updateLocation() {
        if (locating) return
        Log.i("WeatherQuery", "updateLocation enter granted=${WeatherLocation.hasPermission(context)}")
        if (WeatherLocation.hasPermission(context)) {
            locateAndFetch()
        } else {
            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    /** dsh249：试听 —— 走 preview 通道，**不进 WeatherPipeline、无冷却、不写状态**。 */
    fun previewKey(key: String) {
        Log.i("WeatherQuery", "preview key=$key")
        PetRuntime.weatherPreview.value = key to options.weatherVoice
    }

    /**
     * dsh254：补一次保存，**只认坐标变化**（key 不含 weatherDeviceMode）。
     *
     * 253 把 options.weatherDeviceMode 放进 key ⇒ 保存改状态 ⇒ 自身重入 ⇒ 无限循环。
     * 这里用 devicePlace.at 做一次性标记，保存后无论父层是否立刻重组都不会再触发。
     */
    var syncedDeviceAt by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(devicePlace) {
        val place = devicePlace ?: return@LaunchedEffect
        if (syncedDeviceAt == place.at) return@LaunchedEffect
        syncedDeviceAt = place.at
        if (!options.weatherDeviceMode) {
            Log.i("WeatherQuery", "persist deviceMode=true (one-shot) name=${place.name}")
            // 顺手清掉旧手选城市：否则旧 city 仍会被后台刷新拿去查（真机 city=5 抢跑）。
            SettingsRepository.save(SettingsRepository.current().copy(weatherDeviceMode = true, weatherCity = ""))
        }
    }

    // 数据源：联网优先时先显缓存 + 后台刷新；本地路线才走系统优先。
    LaunchedEffect(
        options.weatherEnabled, options.weatherOnline, options.weatherOnlineFirst,
        options.weatherCity, options.weatherDeviceMode, systemChecked, systemWeather,
    ) {
        error = null
        if (!options.weatherEnabled) return@LaunchedEffect
        if (options.weatherOnlineFirst) {
            if (options.weatherDeviceMode) {
                val place = devicePlace
                val cached = WeatherCache.load(context.filesDir, DevicePlaceStore.CITY_ID)
                // dsh271：只在没有当前快照时回填缓存 —— 定位成功后的 fresh 不许被 effect 的
                // cached 覆盖（真机：定位成功页面仍显示「还没获取到天气」，退出重进才正常）。
                Log.i(
                    "WeatherQuery",
                    "effect reload mode=device current=${snapshot?.fetchedAt ?: -1} " +
                        "cached=${cached?.fetchedAt ?: -1} loading=$loading",
                )
                if (snapshot == null) snapshot = cached
                if (!loading && place != null && (cached == null || WeatherCache.isStale(cached))) {
                    fetchAt(place.lat, place.lon, DevicePlaceStore.CITY_ID, manual = false)
                }
                return@LaunchedEffect
            }
            if (city == null) return@LaunchedEffect
            val cached = WeatherCache.load(context.filesDir, options.weatherCity)
                ?: WeatherCache.load(context.filesDir, DevicePlaceStore.CITY_ID)
            // dsh271：同上，不覆盖已有 fresh。
            Log.i(
                "WeatherQuery",
                "effect reload mode=manual current=${snapshot?.fetchedAt ?: -1} " +
                    "cached=${cached?.fetchedAt ?: -1} loading=$loading",
            )
            if (snapshot == null) snapshot = cached
            if (!loading && (cached == null || WeatherCache.isStale(cached))) refresh(manual = false)
            return@LaunchedEffect
        }
        if (!systemChecked) return@LaunchedEffect
        if (WeatherProbe.isUsable(systemWeather)) return@LaunchedEffect
        if (!options.weatherOnline || city == null) return@LaunchedEffect
        val cached = WeatherCache.load(context.filesDir, options.weatherCity)
        // dsh271：同上，不覆盖已有 fresh。
        Log.i(
            "WeatherQuery",
            "effect reload mode=system current=${snapshot?.fetchedAt ?: -1} " +
                "cached=${cached?.fetchedAt ?: -1} loading=$loading",
        )
        if (snapshot == null) snapshot = cached
        if (!loading && (cached == null || WeatherCache.isStale(cached))) refresh(manual = false)
    }

    // dsh241：总开关。**入口常驻**，关着时显示「已关闭」+ 怎么开 —— 绝不整块隐藏
    // （入口消失 = 用户永远找不到怎么开回来）。关掉后：不查、不缓存、不显示，下面的卡片直接不渲染。
    SettingsCard(title = stringResource(R.string.weather_master_title)) {
        SettingSwitch(R.string.weather_master_title, options.weatherEnabled) {
            onChanged(options.copy(weatherEnabled = it))
        }
        HintText(stringResource(R.string.weather_master_hint))
        if (!options.weatherEnabled) {
            Spacer(Modifier.height(PetTokens.Spacing.Xs))
            Text(
                text = stringResource(R.string.weather_closed_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = PetPalette.TextPrimary,
            )
        }
    }
    if (!options.weatherEnabled) return

    // dsh241：菜单入口 + 语音（子开关；总开关关掉时它们不渲染，但值保留）。
    SettingsCard {
        SettingSwitch(R.string.weather_menu_entry, options.weatherMenuEntry) {
            onChanged(options.copy(weatherMenuEntry = it))
        }
        SettingSwitch(R.string.weather_voice, options.weatherVoice) {
            onChanged(options.copy(weatherVoice = it))
        }
        HintText(stringResource(R.string.weather_voice_hint))
        // dsh272：用户 2026-12-07 拍板的设计意图文案（与当前行为一致：天气不会切断正在播的台词）。
        HintText(stringResource(R.string.weather_voice_priority_hint))
    }

    WeatherScheduleCard(options, onChanged)

    if (!options.weatherOnlineFirst && !systemChecked) {
        SettingsCard(title = stringResource(R.string.weather_source_system)) {
            Text(
                text = stringResource(R.string.weather_sys_checking),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
        return
    }
    if (!options.weatherOnlineFirst && WeatherProbe.isUsable(systemWeather)) {
        val sys = systemWeather!!
        SettingsCard(title = stringResource(R.string.weather_source_system)) {
            Text(
                text = WeatherProbe.display(sys) + " · " +
                    stringResource(R.string.weather_source_system),
                style = MaterialTheme.typography.bodyMedium,
                color = PetPalette.TextPrimary,
            )
            // dsh245：说清语义 —— 这是「重新读取」；换城市后系统天气会自己更新。
            HintText(stringResource(R.string.weather_sys_semantics))
        }
        return
    }

    // dsh259：三卡合并（用户 2026-12-06 明确要求）：当前天气 → 联网搜索 → 城市。
    SettingsCard(title = stringResource(R.string.weather_current_title)) {
        // ---- 当前天气 -------------------------------------------------------
        when {
            !options.weatherOnlineFirst && !options.weatherOnline -> {
                Text(
                    text = stringResource(R.string.weather_online_off),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.weather_not_fetched),
                    style = MaterialTheme.typography.bodyMedium,
                    color = PetPalette.TextPrimary,
                )
            }
            !options.weatherDeviceMode && city == null -> {
                Text(
                    text = stringResource(R.string.weather_location_failed),
                    style = MaterialTheme.typography.bodySmall,
                    color = PetPalette.TextSecondary,
                )
            }
            else -> {
                val snap = snapshot
                if (snap != null) {
                    Text(
                        text = weatherLine(snap) + " · " +
                            stringResource(R.string.weather_source_online),
                        style = MaterialTheme.typography.bodyMedium,
                        color = PetPalette.TextPrimary,
                    )
                    Text(
                        text = updatedText(snap),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                    )
                } else if (!loading) {
                    Text(
                        text = stringResource(R.string.weather_not_fetched),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                    )
                }
            }
        }
        if (loading) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.weather_refreshing),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
        error?.let {
            Spacer(Modifier.height(4.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.Danger,
            )
        }
        Spacer(Modifier.height(4.dp))
        TextButton(onClick = { updateLocation() }, enabled = !locating) {
            Text(
                stringResource(
                    if (locating) R.string.weather_locating else R.string.weather_update_location,
                ),
            )
        }

        // ---- 联网搜索 -------------------------------------------------------
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.weather_source_online),
            style = MaterialTheme.typography.titleSmall,
            color = PetPalette.TextPrimary,
        )
        SettingSwitch(R.string.weather_online_first, options.weatherOnlineFirst) {
            onChanged(options.copy(weatherOnlineFirst = it))
        }
        HintText(stringResource(R.string.weather_online_first_hint))
        if (!options.weatherOnlineFirst) {
            SettingSwitch(R.string.weather_online, options.weatherOnline) {
                onChanged(options.copy(weatherOnline = it))
            }
            HintText(stringResource(R.string.weather_online_hint))
        }
        HintText(stringResource(R.string.weather_privacy))
        if (deviceMode && devicePlace != null) {
            HintText(
                stringResource(
                    R.string.weather_current_location,
                    devicePlace!!.name.ifBlank { "当前位置" },
                ),
            )
        }
        locationNote?.let { HintText(it) }

        // ---- 城市 -----------------------------------------------------------
        Spacer(Modifier.height(10.dp))
        Text(
            text = stringResource(R.string.weather_city_title),
            style = MaterialTheme.typography.titleSmall,
            color = PetPalette.TextPrimary,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { picker = true },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = if (options.weatherDeviceMode) {
                    stringResource(
                        R.string.weather_current_location,
                        devicePlace?.name?.ifBlank { "当前位置" } ?: "当前位置",
                    )
                } else {
                    city?.name ?: stringResource(R.string.weather_city_unselected)
                },
                style = MaterialTheme.typography.bodyMedium,
                color = PetPalette.TextPrimary,
            )
            Text(
                text = stringResource(R.string.weather_city_pick),
                style = MaterialTheme.typography.bodySmall,
                color = PetPalette.TextSecondary,
            )
        }
    }

    // dsh256：试听放在「当前天气」下面，默认收起（用户 2026-12-06 拍板）。
    WeatherTryCard(running.running, ::previewKey)


    if (showNoPetDialog) {
        AlertDialog(
            onDismissRequest = { showNoPetDialog = false },
            title = { Text(stringResource(R.string.weather_fail_dialog_title)) },
            text = { Text(stringResource(R.string.weather_fail_dialog_body)) },
            confirmButton = {
                TextButton(onClick = { showNoPetDialog = false }) {
                    Text(stringResource(R.string.weather_fail_dialog_ok))
                }
            },
        )
    }

    if (picker) {
        CityPickerDialog(
            cities = cities,
            onDismiss = { picker = false },
            onPick = { picked ->
                picker = false
                snapshot = null
                error = null
                // dsh258：手选城市 ⇒ 清掉上一次定位提示，否则「联网搜索卡」会一直显示
                // 「当前位置：清远」而城市卡/当前天气已是石家庄（用户 2026-12-06 报的三处不同步）。
                locationNote = null
                onChanged(options.copy(weatherCity = picked.id, weatherDeviceMode = false))
            },
        )
    }
}

@Composable
private fun WeatherTryCard(running: Boolean, onPreview: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    SettingsCard(title = stringResource(R.string.weather_try_title)) {
        TextButton(onClick = {
            expanded = !expanded
            Log.i("WeatherQuery", "try expand=$expanded")
        }) {
            Text(
                stringResource(
                    if (expanded) R.string.weather_try_collapse else R.string.weather_try_expand,
                ),
            )
        }
        if (expanded) {
            HintText(stringResource(R.string.weather_try_hint))
            if (!running) HintText(stringResource(R.string.weather_try_need_pet))
            Column(modifier = Modifier.fillMaxWidth()) {
                listOf(
                    R.string.weather_try_clear to "weather_clear",
                    R.string.weather_try_cloudy to "weather_cloudy",
                    R.string.weather_try_rain to "weather_rain",
                    R.string.weather_try_storm to "weather_storm",
                    R.string.weather_try_windy to "weather_windy",
                    R.string.weather_try_scorching to "weather_scorching",
                    R.string.weather_try_snow to "weather_snow",
                    R.string.weather_try_below_zero to "temp_below_zero",
                    R.string.weather_try_0_9 to "temp_0_9",
                    R.string.weather_try_10_19 to "temp_10_19",
                    R.string.weather_try_20_29 to "temp_20_29",
                    R.string.weather_try_30_plus to "temp_30_plus",
                    R.string.weather_try_fail1 to "weather_fail1",
                    R.string.weather_try_fail2 to "weather_fail2",
                ).forEach { (label, key) ->
                    TextButton(
                        onClick = { onPreview(key) },
                        enabled = running,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(label)) }
                }
            }
        }
    }
}

@Composable
private fun weatherLine(snapshot: WeatherSnapshot): String {
    val label = stringResource(labelOf(snapshot.kind))
    val temp = snapshot.temperatureC
    return if (temp != null) {
        stringResource(R.string.weather_temperature, label, temp.roundToInt())
    } else {
        label
    }
}

@Composable
private fun updatedText(snapshot: WeatherSnapshot): String {
    val minutes = ((System.currentTimeMillis() - snapshot.fetchedAt) / 60_000L)
        .coerceAtLeast(0L)
    return when {
        minutes < 1L -> stringResource(R.string.weather_updated_now)
        minutes < 60L -> stringResource(R.string.weather_updated_minutes, minutes.toInt())
        else -> stringResource(R.string.weather_updated_hours, (minutes / 60L).toInt())
    }
}

@Composable
private fun CityPickerDialog(
    cities: List<WeatherCity>,
    onDismiss: () -> Unit,
    onPick: (WeatherCity) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val filtered = remember(query, cities) {
        if (query.isBlank()) cities else cities.filter { it.name.contains(query.trim()) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.weather_city_pick)) },
        text = {
            Column {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.weather_city_search)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(6.dp))
                if (filtered.isEmpty()) {
                    Text(
                        text = stringResource(R.string.weather_city_none),
                        style = MaterialTheme.typography.bodySmall,
                        color = PetPalette.TextSecondary,
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(filtered, key = { it.id }) { c ->
                            Text(
                                text = c.name,
                                style = MaterialTheme.typography.bodyMedium,
                                color = PetPalette.TextPrimary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onPick(c) }
                                    .padding(vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** 天气 → 文案资源。 */
private fun labelOf(kind: WeatherKind): Int = when (kind) {
    WeatherKind.CLEAR -> R.string.weather_clear
    WeatherKind.CLOUDY -> R.string.weather_cloudy
    WeatherKind.RAIN -> R.string.weather_rain
    WeatherKind.SNOW -> R.string.weather_snow
    WeatherKind.THUNDER -> R.string.weather_thunder
}

/**
 * dsh241：定时播报设置卡（模式 + 小时 + 时刻）。
 *
 * 三种模式：每天一次（24h）/ 每 N 小时（1–12）/ 每天定点。**只改配置**，真正的定时器在服务侧
 * （Handler + 墙钟，见 `WeatherSchedule` 的 KDoc）；页面不持有任何计时器。
 */
@Composable
private fun WeatherScheduleCard(options: PetOptions, onChanged: (PetOptions) -> Unit) {
    val mode = options.weatherScheduleMode
    var pickTime by remember { mutableStateOf(false) }
    SettingsCard(title = stringResource(R.string.weather_schedule_title)) {
        SettingSwitch(R.string.weather_schedule_title, mode != "off") { on ->
            onChanged(options.copy(weatherScheduleMode = if (on) "dailyAt" else "off"))
        }
        if (mode != "off") {
            ScheduleRadio(
                text = stringResource(R.string.weather_schedule_daily),
                selected = mode == "daily",
            ) { onChanged(options.copy(weatherScheduleMode = "daily")) }
            ScheduleRadio(
                text = stringResource(R.string.weather_schedule_interval, options.weatherScheduleHours),
                selected = mode == "interval",
            ) { onChanged(options.copy(weatherScheduleMode = "interval")) }
            if (mode == "interval") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        onChanged(
                            options.copy(
                                weatherScheduleHours = (options.weatherScheduleHours - 1).coerceIn(1, 12),
                            ),
                        )
                    }) { Text("−") }
                    Text(
                        text = "${options.weatherScheduleHours}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = PetPalette.TextPrimary,
                    )
                    TextButton(onClick = {
                        onChanged(
                            options.copy(
                                weatherScheduleHours = (options.weatherScheduleHours + 1).coerceIn(1, 12),
                            ),
                        )
                    }) { Text("+") }
                }
            }
            ScheduleRadio(
                text = stringResource(R.string.weather_schedule_daily_at, options.weatherScheduleAt),
                selected = mode == "dailyAt",
            ) { onChanged(options.copy(weatherScheduleMode = "dailyAt")) }
            if (mode == "dailyAt") {
                TextButton(onClick = { pickTime = true }) {
                    Text(stringResource(R.string.weather_schedule_pick_time))
                }
            }
            HintText(stringResource(R.string.weather_schedule_hint))
        }
    }
    if (pickTime) {
        var draft by remember { mutableStateOf(options.weatherScheduleAt) }
        AlertDialog(
            onDismissRequest = { pickTime = false },
            title = { Text(stringResource(R.string.weather_schedule_pick_time)) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(5) },
                    singleLine = true,
                    label = { Text("HH:mm") },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val clock = com.bigfish.dshpet.weather.WeatherSchedule.parseClock(draft)
                    if (clock != null) {
                        onChanged(
                            options.copy(weatherScheduleAt = "%02d:%02d".format(clock.first, clock.second)),
                        )
                        pickTime = false
                    }
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { pickTime = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun ScheduleRadio(text: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = PetPalette.TextPrimary,
        )
    }
}
