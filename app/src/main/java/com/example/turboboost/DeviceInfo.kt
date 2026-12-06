package com.example.turboboost

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.provider.Settings

class DeviceInfo(private val ctx: Context) {

    @Volatile private var chipCache: String? = null
    @Volatile private var gpuCache: String? = null
    @Volatile private var tierCache: Int? = null

    fun oem(): DeviceCompatMatrix.OemFamily = DeviceCompatMatrix.detectOem()
    fun oemName(): String = oem().title
    fun isXiaomi(): Boolean = oem() == DeviceCompatMatrix.OemFamily.XIAOMI
    fun isRealme(): Boolean = oem() == DeviceCompatMatrix.OemFamily.OPPO_REALME

    fun isVendorGameCmdSupported(): Boolean {
        val c = DeviceCompatMatrix.probe(ctx)
        return c.hasCmdGame || c.hasDeviceConfig
    }

    fun isGtGpuTunerSupported(): Boolean = isXiaomi()
    fun isSenseTuningSupported(): Boolean = true
    fun isDownscaleSupported(): Boolean = isVendorGameCmdSupported()

    private fun chip(): String {
        chipCache?.let { return it }
        var v = ""
        if (Build.VERSION.SDK_INT >= 31) {
            try { v = Build.SOC_MODEL ?: "" } catch (_: Throwable) {}
        }
        if (v.isBlank() || v.equals("unknown", true)) v = Build.HARDWARE ?: ""
        if (v.isBlank()) v = Build.BOARD ?: "unknown"
        chipCache = v
        return v
    }

    private fun gpu(): String {
        gpuCache?.let { return it }
        val v = detectGpu()
        gpuCache = v
        return v
    }

    private fun tier(): Int {
        tierCache?.let { return it }
        val v = detectTierInternal()
        tierCache = v
        return v
    }

    private fun detectTierInternal(): Int {
        val chip = chip().lowercase()
        val gpu = gpu().lowercase()
        if (chip.contains("unisoc") || Regex("""(^|[^a-z])t[67]\d{2}""").containsMatchIn(chip) ||
            chip.contains("helio g") || chip.contains("helio p") || chip.contains("mt67") ||
            chip.contains("snapdragon 6") || chip.contains("snapdragon 4") || chip.contains("sm6") || chip.contains("sm4") ||
            chip.contains("exynos 8") || chip.contains("exynos 12") ||
            gpu.contains("mali-g52") || gpu.contains("mali-g57") || gpu.contains("mali-g3") || gpu.contains("powervr")) return 0
        if (chip.contains("snapdragon 8") || chip.contains("sm8") ||
            chip.contains("dimensity 9") || chip.contains("dimensity 8") ||
            chip.contains("kirin 9") || chip.contains("exynos 24") || chip.contains("exynos 25") ||
            chip.contains("tensor") ||
            gpu.contains("adreno 7") || gpu.contains("adreno 8") || gpu.contains("immortalis") || gpu.contains("xclipse")) return 2
        return 1
    }

    @Suppress("DEPRECATION")
    fun supportedHz(): List<Int> {
        val rates = ArrayList<Int>()
        try {
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            val d = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            if (d != null) {
                d.supportedModes.forEach { rates.add(Math.round(it.refreshRate)) }
                rates.add(Math.round(d.refreshRate))
            }
        } catch (_: Throwable) {}
        if (rates.isEmpty()) {
            try {
                val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
                rates.add(Math.round(wm.defaultDisplay.refreshRate))
            } catch (_: Throwable) {}
        }
        val l = rates.filter { it >= 30 }.distinct().sorted()
        return if (l.isEmpty()) listOf(60) else l
    }

    fun clampHz(hz: Int): Int {
        val l = supportedHz()
        return l.lastOrNull { it <= hz } ?: l.first()
    }

    @Suppress("DEPRECATION")
    fun currentRefreshRate(): Float {
        return try {
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as android.hardware.display.DisplayManager
            val d = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            d?.refreshRate ?: 60f
        } catch (_: Throwable) { 60f }
    }

    fun setRefreshRate(hz: Int): String {
        if (hz < 30) return "Некорректная частота"
        val safeHz = clampHz(hz)
        val hzStr = safeHz.toString()
        saveAndSet("system", "peak_refresh_rate", hzStr)
        saveAndSet("system", "min_refresh_rate", hzStr)
        SystemReader.read(DeviceCompatMatrix.refreshRateCommands(oem(), safeHz))
        return "Частота: ${safeHz} Гц (${oemName()})"
    }

    fun getTier(): Int = tier()
    fun tierName(): String = when (tier()) { 0 -> "Слабый"; 2 -> "Флагман"; else -> "Средний" }

    fun cpuTemp(): Float {
        if (!SystemReader.isReady()) return batteryTemp()
        val out = SystemReader.read("for z in /sys/class/thermal/thermal_zone*; do t=\$(cat \$z/temp 2>/dev/null); if [ -n \"\$t\" ]; then echo \"\$t\"; fi; done")
        if (out.isBlank()) return batteryTemp()
        var max = 0f
        for (line in out.lines()) {
            val raw = line.trim().toFloatOrNull() ?: continue
            val v = if (raw > 1000f) raw / 1000f else raw
            if (v > max && v < 150f) max = v
        }
        return if (max > 1f) max else batteryTemp()
    }

    fun batteryTemp(): Float {
        return try {
            val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 0f
            val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0)
            if (t > 0) t / 10f else 0f
        } catch (_: Throwable) { 0f }
    }

    fun batteryLevel(): Int {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return 100
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return 100
        return level * 100 / scale
    }

    fun isCharging(): Boolean {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return false
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    fun chipName(): String = chip()
    fun gpuName(): String = gpu()

    fun checkSystemState(): Boolean = ShizukuHelper.hasPermission() && SystemReader.isReady()

    fun detectGpu(): String {
        if (SystemReader.isReady()) {
            val sf = SystemReader.read("dumpsys SurfaceFlinger | grep -m1 -iE 'GLES|Vulkan|Adreno|Mali|Immortalis|Xclipse|PowerVR'")
            when {
                sf.contains("Adreno", true) -> return "Adreno"
                sf.contains("Immortalis", true) -> return "Immortalis"
                sf.contains("Xclipse", true) -> return "Xclipse"
                sf.contains("Mali", true) -> return "Mali"
                sf.contains("PowerVR", true) -> return "PowerVR"
            }
        }
        val c = chip().lowercase()
        return when {
            c.contains("sm") || c.contains("qcom") || c.contains("snapdragon") -> "Adreno"
            c.contains("exynos") -> "Mali / Xclipse"
            c.contains("mt") || c.contains("dimensity") || c.contains("helio") -> "Mali"
            else -> "GPU"
        }
    }

    fun activateMaxPerformance(hzRaw: Int, mode: Int, pkg: String): String {
        val hz = clampHz(hzRaw)
        val bgLimit = if (mode == 0) "96" else "64"
        val safePkg = SystemReader.sanitizeArg(pkg)
        val sb = StringBuilder()
        sb.append("settings put global activity_manager_constants max_cached_processes=$bgLimit; ")
        if (safePkg.isNotBlank()) {
            sb.append("cmd appops set $safePkg RUN_IN_BACKGROUND allow; cmd deviceidle whitelist +$safePkg; ")
        }
        SystemReader.read(sb.toString())
        val hzResult = setRefreshRate(hz)
        if (safePkg.isNotBlank()) compilePackageSpeedProfile(safePkg)
        applyMemoryTweaks(true)
        applyPowerTweaks(true)
        applyNotificationTweaks(true)
        return "Класс: ${tierName()} | $hzResult | AOT: да"
    }

    fun deactivateMaxPerformance(): String {
        SystemReader.read("settings delete global activity_manager_constants")
        resetSense()
        restoreAllSettings()
        applyMemoryTweaks(false)
        applyPowerTweaks(false)
        applyNotificationTweaks(false)
        return "Настройки возвращены"
    }

    fun foregroundPackage(): String {
        val out = SystemReader.read("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
        if (out.isBlank()) return ""
        val re = Regex("""u\d+\s+([A-Za-z0-9_.]+)/""")
        for (line in out.lines()) {
            if (line.contains("mCurrentFocus")) {
                val m = re.find(line)
                if (m != null) return m.groupValues[1]
            }
        }
        for (line in out.lines()) {
            val m = re.find(line)
            if (m != null) return m.groupValues[1]
        }
        return ""
    }

    fun restrictPowerKeeper(): String {
        val pkg = "com.miui.powerkeeper"
        if (!SystemReader.read("pm list packages $pkg").contains(pkg)) return "PowerKeeper не найден"
        SystemReader.read("appops set $pkg WRITE_SETTINGS deny; appops set $pkg GET_USAGE_STATS deny; appops set $pkg RUN_IN_BACKGROUND deny")
        return "PowerKeeper: ограничен"
    }

    fun restorePowerKeeper(): String {
        if (!isXiaomi()) return ""
        SystemReader.read("appops set com.miui.powerkeeper WRITE_SETTINGS allow; appops set com.miui.powerkeeper GET_USAGE_STATS allow; appops set com.miui.powerkeeper RUN_IN_BACKGROUND allow")
        return "PowerKeeper: восстановлен"
    }

    fun cleanupDozeWhitelist(): String {
        var count = 0
        for (pkg in listOf("com.facebook.katana", "com.facebook.orca", "com.instagram.android")) {
            if (SystemReader.read("pm list packages $pkg").contains(pkg)) {
                SystemReader.read("dumpsys deviceidle whitelist -$pkg")
                count++
            }
        }
        return if (count > 0) "Doze: очищен" else "Нечего чистить"
    }

    fun restrictGms(): String {
        if (!SystemReader.read("pm list packages com.google.android.gms").contains("com.google.android.gms")) return "GMS не найден"
        SystemReader.read("am set-standby-bucket com.google.android.gms rare")
        return "GMS: rare"
    }

    fun restoreGms(): String {
        SystemReader.read("am set-standby-bucket com.google.android.gms active")
        return "GMS: active"
    }

    private fun pingPrefs() = ctx.getSharedPreferences("turbo_ping", Context.MODE_PRIVATE)
    private fun devPrefs() = ctx.getSharedPreferences("turbo_devcfg", Context.MODE_PRIVATE)

    private fun saveAndSet(ns: String, key: String, value: String) {
        val p = pingPrefs()
        val pk = "prev|$ns|$key"
        if (!p.contains(pk)) {
            val prev = SystemReader.read("settings get $ns $key").trim()
            p.edit().putString(pk, if (prev.isEmpty() || prev == "null") "null" else prev).apply()
        }
        SystemReader.read("settings put $ns $key $value")
    }

    private fun saveAndSetDeviceConfig(name: String, key: String, value: String) {
        val p = devPrefs()
        val pk = "prev|$name|$key"
        if (!p.contains(pk)) {
            val prev = SystemReader.read("device_config get $name $key").trim()
            p.edit().putString(pk, if (prev.isBlank() || prev == "null") "null" else prev).apply()
        }
        SystemReader.read("device_config put $name $key $value")
    }

    fun applyGlobalSetting(ns: String, key: String, value: String): String {
        saveAndSet(ns, key, value)
        return "Применено"
    }

    fun revertSetting(ns: String, key: String): String {
        val p = pingPrefs()
        val pk = "prev|$ns|$key"
        val prev = p.getString(pk, null) ?: return "Нечего откатывать"
        if (prev == "null") SystemReader.read("settings delete $ns $key")
        else SystemReader.read("settings put $ns $key $prev")
        p.edit().remove(pk).apply()
        return "Возвращено"
    }

    fun applyDeviceConfig(name: String, key: String, value: String): String {
        saveAndSetDeviceConfig(name, key, value)
        return "Применено"
    }

    fun revertDeviceConfig(name: String, key: String): String {
        val p = devPrefs()
        val pk = "prev|$name|$key"
        val prev = p.getString(pk, null) ?: return "Нечего откатывать"
        if (prev == "null") SystemReader.read("device_config put $name $key null")
        else SystemReader.read("device_config put $name $key $prev")
        p.edit().remove(pk).apply()
        return "Возвращено"
    }

    fun applyMemoryTweaks(enable: Boolean): String {
        return if (enable) {
            saveAndSetDeviceConfig("activity_manager", "max_phantom_processes", "2147483647")
            saveAndSet("global", "settings_enable_monitor_phantom_procs", "false")
            SystemReader.read("cmd package trim-caches 1000M")
            "Память: твики применены"
        } else {
            "Память: твики возвращены"
        }
    }

    fun applyPowerTweaks(enable: Boolean): String {
        return if (enable) {
            saveAndSet("global", "low_power", "0")
            saveAndSet("global", "automatic_power_save_mode", "0")
            saveAndSet("global", "adaptive_battery_management_enabled", "0")
            saveAndSet("global", "app_standby_enabled", "0")
            saveAndSet("global", "cached_apps_freezer", "0")
            "Батарея: твики применены"
        } else {
            "Батарея: твики возвращены"
        }
    }

    fun applyNotificationTweaks(enable: Boolean): String {
        return if (enable) {
            saveAndSet("global", "heads_up_notifications_enabled", "0")
            "Уведомления: heads-up выключены"
        } else {
            "Уведомления: heads-up возвращены"
        }
    }

    fun optimizePing(): String {
        saveAndSet("global", "wifi_scan_always_enabled", "0")
        saveAndSet("global", "ble_scan_always_enabled", "0")
        saveAndSet("global", "wifi_networks_available_notification_on", "0")
        saveAndSet("global", "wifi_sleep_policy", "2")
        val p = pingPrefs()
        if (!p.getBoolean("ds_by_us", false)) {
            val st = SystemReader.read("cmd netpolicy get restrict-background")
            if (st.contains("disabled", ignoreCase = true)) {
                SystemReader.read("cmd netpolicy set restrict-background true")
                p.edit().putBoolean("ds_by_us", true).apply()
            }
        }
        val pkg = SystemReader.sanitizeArg(AppPrefs(ctx).getLastPackage())
        if (pkg.isNotBlank()) {
            SystemReader.read("cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow")
            SystemReader.read("am set-standby-bucket $pkg active")
        }
        return "Пинг: оптимизирован"
    }

    fun restoreAllSettings(): String {
        val ps = pingPrefs()
        val ep = ps.edit()
        for ((k, v) in ps.all) {
            if (!k.startsWith("prev|")) continue
            val parts = k.split("|")
            if (parts.size != 3) continue
            val value = v as? String ?: continue
            if (value == "null") SystemReader.read("settings delete ${parts[1]} ${parts[2]}")
            else SystemReader.read("settings put ${parts[1]} ${parts[2]} $value")
            ep.remove(k)
        }
        if (ps.getBoolean("ds_by_us", false)) {
            SystemReader.read("cmd netpolicy set restrict-background false")
            ep.remove("ds_by_us")
        }
        ep.apply()

        val pd = devPrefs()
        val ed = pd.edit()
        for ((k, v) in pd.all) {
            if (!k.startsWith("prev|")) continue
            val parts = k.split("|")
            if (parts.size != 3) continue
            val value = v as? String ?: continue
            if (value == "null") SystemReader.read("device_config put ${parts[1]} ${parts[2]} null")
            else SystemReader.read("device_config put ${parts[1]} ${parts[2]} $value")
            ed.remove(k)
        }
        ed.apply()

        val pkg = SystemReader.sanitizeArg(AppPrefs(ctx).getLastPackage())
        if (pkg.isNotBlank()) {
            SystemReader.read("cmd appops set $pkg RUN_ANY_IN_BACKGROUND default")
            SystemReader.read("am set-standby-bucket $pkg active")
        }
        return "Настройки возвращены"
    }

    fun pingTest(): String {
        val hosts = listOf("1.1.1.1", "8.8.8.8")
        val times = ArrayList<Long>()
        for (h in hosts) {
            for (i in 0 until 4) {
                val sock = java.net.Socket()
                try {
                    val t0 = System.nanoTime()
                    sock.connect(java.net.InetSocketAddress(h, 443), 1500)
                    times.add((System.nanoTime() - t0) / 1_000_000L)
                } catch (_: Throwable) {
                } finally {
                    try { sock.close() } catch (_: Throwable) {}
                }
            }
        }
        if (times.isEmpty()) return "Пинг: нет сети"
        val sorted = times.sorted()
        val med = sorted[sorted.size / 2]
        return "Пинг ~$med мс (мин ${sorted.first()}, макс ${sorted.last()})"
    }

    fun applyCustomResolution(width: Int, height: Int): String =
        DisplayStretchEngine.applyResolution(ctx, width, height)

    fun revertResolution(): String =
        DisplayStretchEngine.revert(ctx)

    fun getResRevertAt(): Long = DisplayStretchEngine.getRevertAt(ctx)

    fun setDownscale(pkg: String, factor: Float): String {
        val lvl = when {
            factor <= 0f -> 0
            factor <= 0.35f -> 4
            factor <= 0.48f -> 3
            factor <= 0.62f -> 2
            else -> 1
        }
        return BlurryGraphicsEngine.apply(ctx, pkg, lvl, AppPrefs(ctx).getTargetHz())
    }

    fun compilePackageSpeedProfile(pkg: String): String {
        val safe = SystemReader.sanitizeArg(pkg)
        if (safe.isBlank()) return "Введите пакет"
        return if (SystemReader.read("cmd package compile -m speed-profile -f $safe").isBlank()) "Компиляция запущена" else "Готово"
    }

    fun runFstrim(): String {
        SystemReader.read("sm fstrim")
        return "Fstrim: выполнен"
    }

    fun unlockGameFps(pkg: String, hzRaw: Int): String {
        val safePkg = SystemReader.sanitizeArg(pkg)
        if (safePkg.isBlank()) return "Пакет не указан"
        val safeHz = clampHz(hzRaw)
        SystemReader.read("cmd game mode performance $safePkg 2>/dev/null; cmd game set --fps $safeHz $safePkg 2>/dev/null; cmd device_config put game_overlay $safePkg mode=2,fps=$safeHz 2>/dev/null")
        return "FPS cap: $safeHz"
    }

    fun resetGameFps(pkg: String): String {
        val safePkg = SystemReader.sanitizeArg(pkg)
        if (safePkg.isBlank()) return "Пакет не указан"
        SystemReader.read("cmd game mode standard $safePkg 2>/dev/null; cmd device_config delete game_overlay $safePkg 2>/dev/null")
        return "standard"
    }

    fun applySense(level: Int): String {
        val lv = level.coerceIn(0, 3)
        val tier = tier()
        val longPress: Int
        val multiPress: Int
        val pointer: Int
        val touchRate: Int
        when (lv) {
            0 -> { longPress = 350; multiPress = 280; pointer = if (tier == 0) 2 else 3; touchRate = 120 }
            1 -> { longPress = 300; multiPress = 250; pointer = if (tier == 0) 3 else 5; touchRate = if (tier == 0) 120 else 180 }
            2 -> { longPress = 250; multiPress = 220; pointer = if (tier == 0) 5 else 6; touchRate = if (tier == 0) 180 else 240 }
            else -> { longPress = 200; multiPress = 200; pointer = 7; touchRate = if (tier == 0) 240 else 300 }
        }
        val sb = StringBuilder()
        sb.append("settings put secure long_press_timeout $longPress; ")
        sb.append("settings put secure multi_press_timeout $multiPress; ")
        sb.append("settings put system pointer_speed $pointer; ")
        sb.append(DeviceCompatMatrix.touchRateCommands(oem(), touchRate))
        if (lv == 3) {
            sb.append("settings put global low_power 0; ")
            sb.append("settings put global automatic_power_save_mode 0; ")
            sb.append("settings put system show_touches 0; settings put system pointer_location 0; ")
            sb.append("cmd power set-fixed-performance-mode-enabled true 2>/dev/null; ")
        } else {
            sb.append("cmd power set-fixed-performance-mode-enabled false 2>/dev/null; ")
        }
        SystemReader.read(sb.toString())
        val name = arrayOf("Средний", "Сильный", "Эксп.", "Макс")[lv]
        return "Сенса: $name (${touchRate} Гц)"
    }

    fun resetSense(): String {
        SystemReader.read("settings delete secure long_press_timeout; settings delete secure multi_press_timeout; settings delete system pointer_speed; settings delete system touch_sampling_rate; cmd power set-fixed-performance-mode-enabled false 2>/dev/null")
        return "Сенса: сброшена"
    }

    fun applyCustomSense(pointerSpeed: Int, touchRate: Int, predictionOff: Boolean, blockingZero: Boolean, aggregationOff: Boolean): String {
        val ps = pointerSpeed.coerceIn(-5, 5)
        val sb = StringBuilder()
        sb.append("settings put system pointer_speed $ps; ")
        sb.append(DeviceCompatMatrix.touchRateCommands(oem(), touchRate))
        if (predictionOff) sb.append("settings put secure touch_prediction_enabled 0; ")
        else sb.append("settings delete secure touch_prediction_enabled; ")
        if (blockingZero) sb.append("settings put secure touch_blocking_period 0; ")
        else sb.append("settings delete secure touch_blocking_period; ")
        if (aggregationOff) sb.append("settings put secure motion_event_observer_aggregation 0; ")
        else sb.append("settings delete secure motion_event_observer_aggregation; ")
        SystemReader.read(sb.toString())
        return "Сенса: кастом (PS $ps" + (if (touchRate > 0) ", $touchRate Гц" else "") + ")"
    }

    fun resetCustomSense(): String {
        SystemReader.read("settings put system pointer_speed 0; settings delete system touch_sampling_rate; settings delete secure touch_prediction_enabled; settings delete secure touch_blocking_period; settings delete secure motion_event_observer_aggregation")
        return "Сенса: кастом сброшена"
    }

    fun applyAnimationScale(scalePct: Int): String {
        val s = (scalePct.coerceIn(50, 100) / 100f).toString()
        SystemReader.read("settings put global window_animation_scale $s; settings put global transition_animation_scale $s; settings put global animator_duration_scale $s")
        return "Анимации: ${scalePct}%"
    }

    fun resetAnimationScale(): String {
        SystemReader.read("settings put global window_animation_scale 1.0; settings put global transition_animation_scale 1.0; settings put global animator_duration_scale 1.0")
        return "Анимации: 100%"
    }

    fun applyLongPress(ms: Int): String {
        SystemReader.read("settings put secure long_press_timeout ${ms.coerceIn(200, 700)}")
        return "Удержание: $ms мс"
    }

    fun applyGtGpuTuner(enable: Boolean): String {
        if (!isGtGpuTunerSupported()) return "Только Xiaomi"
        return if (enable) {
            SystemReader.read("settings put global GPUTUNER_SWITCH true")
            "Game Turbo: GPU Tuner включён"
        } else {
            SystemReader.read("settings put global GPUTUNER_SWITCH false")
            "Game Turbo: GPU Tuner выключен"
        }
    }

    fun resetGameTurbo(): String {
        if (!isGtGpuTunerSupported()) return "Только Xiaomi"
        SystemReader.read("settings delete global GPUTUNER_SWITCH")
        return "Game Turbo: GPU Tuner сброшен"
    }

    fun compilePackage(pkg: String): String {
        val safe = SystemReader.sanitizeArg(pkg)
        if (safe.isBlank()) return "Введите пакет"
        return if (SystemReader.read("cmd package compile -m speed -f $safe").isBlank()) "Запущена" else "Готово"
    }

    fun trimCaches(): String {
        SystemReader.read("cmd package trim-caches 1000M")
        return "Кэш очищен"
    }

    fun listGames(): List<Pair<String, String>> {
        val pm = ctx.packageManager
        val result = mutableListOf<Pair<String, String>>()
        for (a in pm.getInstalledApplications(PackageManager.GET_META_DATA)) {
            if (pm.getLaunchIntentForPackage(a.packageName) == null) continue
            val label = pm.getApplicationLabel(a).toString()
            result.add(a.packageName to label)
        }
        return result.sortedBy { it.second.lowercase() }
    }

    fun openGameSpace(): String {
        for (pkg in DeviceCompatMatrix.gameSpacePackages) {
            try {
                val i = ctx.packageManager.getLaunchIntentForPackage(pkg)
                if (i != null) {
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    return "Открыт"
                }
            } catch (_: Throwable) {}
        }
        return "Не найден"
    }

    fun openDeveloperOptions() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun readPkgList(key: String): MutableSet<String> {
        val raw = SystemReader.read("settings get global $key").trim()
        if (raw.isBlank() || raw == "null") return mutableSetOf()
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
    }

    private fun writePkgList(key: String, set: MutableSet<String>) {
        if (set.isEmpty()) SystemReader.read("settings delete global $key")
        else SystemReader.read("settings put global $key ${set.joinToString(",")}")
    }

    fun getDriverMode(pkg: String): Int {
        val safe = SystemReader.sanitizeArg(pkg)
        if (safe.isBlank()) return 0
        if (readPkgList("updatable_driver_production_opt_out_apps").contains(safe)) return 0
        if (readPkgList("updatable_driver_prerelease_opt_in_apps").contains(safe)) return 2
        if (readPkgList("updatable_driver_production_opt_in_apps").contains(safe)) return 1
        return 0
    }

    fun setDriverMode(pkg: String, mode: Int): String {
        val safe = SystemReader.sanitizeArg(pkg)
        if (safe.isBlank()) return "Пакет не указан"
        val optIn = readPkgList("updatable_driver_production_opt_in_apps")
        val optOut = readPkgList("updatable_driver_production_opt_out_apps")
        val pre = readPkgList("updatable_driver_prerelease_opt_in_apps")
        optIn.remove(safe)
        optOut.remove(safe)
        pre.remove(safe)
        when (mode) {
            0 -> optOut.add(safe)
            1 -> optIn.add(safe)
            2 -> pre.add(safe)
            else -> return "Неверный режим"
        }
        writePkgList("updatable_driver_production_opt_in_apps", optIn)
        writePkgList("updatable_driver_production_opt_out_apps", optOut)
        writePkgList("updatable_driver_prerelease_opt_in_apps", pre)
        return when (mode) {
            0 -> "Системный драйвер для $safe"
            1 -> "Игровой драйвер для $safe"
            2 -> "Prerelease драйвер для $safe"
            else -> ""
        }
    }

    fun revertAll(pkg: String, prefs: AppPrefs): String {
        deactivateMaxPerformance()
        resetCustomSense()
        resetAnimationScale()
        applyLongPress(400)
        if (isGtGpuTunerSupported()) resetGameTurbo()
        val safePkg = SystemReader.sanitizeArg(pkg)
        if (safePkg.isNotBlank()) {
            resetGameFps(safePkg)
            SystemReader.read("cmd deviceidle whitelist -$safePkg")
            SystemReader.read("cmd appops set $safePkg RUN_ANY_IN_BACKGROUND default")
            SystemReader.read("am set-standby-bucket $safePkg active")
        }
        if (prefs.getBlurryLevel() > 0) {
            BlurryGraphicsEngine.reset(ctx, safePkg, false)
        }
        restoreGms()
        restorePowerKeeper()
        if (prefs.isDisplayTweaked()) DisplayStretchEngine.revert(ctx)
        prefs.setActive(false)
        OpLog.log("Полный откат${if (safePkg.isNotBlank()) " ($safePkg)" else ""}")
        return "Всё возвращено к исходному"
    }
}
