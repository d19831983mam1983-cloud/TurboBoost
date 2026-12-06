package com.example.turboboost

import android.content.Context
import android.content.Intent
import kotlin.math.max
import kotlin.math.min

/**
 * Рабочий растяг экрана через Shizuku (без Root) для смартфонов и планшетов:
 * - Вычисляет корректные пропорции от реального Physical size устройства
 * - Предварительно сбрасывает display_size_forced
 * - Поддерживает кастомные W×H и автовозврат после запуска указанного пакета
 */
object DisplayStretchEngine {

    const val PRESET_STANDARD = 0
    const val PRESET_4_3 = 1
    const val PRESET_5_4 = 2
    const val PRESET_1_1 = 3
    const val PRESET_750P = 4

    fun presetName(preset: Int): String = when (preset) {
        PRESET_4_3 -> "4:3"
        PRESET_5_4 -> "5:4"
        PRESET_1_1 -> "1:1"
        PRESET_750P -> "750p"
        else -> "Стандарт"
    }

    private fun even(v: Int): Int = (v / 2) * 2
    private fun resPrefs(ctx: Context) = ctx.getSharedPreferences("turbo_res", Context.MODE_PRIVATE)

    data class PhysicalDisplay(val width: Int, val height: Int, val density: Int)

    fun readPhysical(ctx: Context): PhysicalDisplay? {
        val p = resPrefs(ctx)
        if (p.getBoolean("saved", false)) {
            val ow = p.getInt("ow", 0)
            val oh = p.getInt("oh", 0)
            val od = p.getInt("od", -1)
            if (ow > 0 && oh > 0) return PhysicalDisplay(ow, oh, od)
        }
        val sizeOut = SystemReader.read("wm size")
        val m = Regex("""Physical size:\s*(\d+)x(\d+)""").find(sizeOut) ?: return null
        val w = m.groupValues[1].toIntOrNull() ?: return null
        val h = m.groupValues[2].toIntOrNull() ?: return null
        val densOut = SystemReader.read("wm density")
        val d = Regex("""Physical density:\s*(\d+)""").find(densOut)?.groupValues?.get(1)?.toIntOrNull() ?: -1
        p.edit().putInt("ow", w).putInt("oh", h).putInt("od", d).putBoolean("saved", true).apply()
        return PhysicalDisplay(w, h, d)
    }

    fun computePresetDims(ctx: Context, preset: Int): Pair<Int, Int>? {
        if (preset == PRESET_STANDARD) return null
        val phys = readPhysical(ctx) ?: return null
        val landscapeNative = phys.width > phys.height
        val shortSide = min(phys.width, phys.height)
        val longSide = max(phys.width, phys.height)

        val (newShort, newLong) = when (preset) {
            PRESET_4_3 -> shortSide to even((shortSide * 4.0 / 3.0).toInt())
            PRESET_5_4 -> shortSide to even((shortSide * 5.0 / 4.0).toInt())
            PRESET_1_1 -> shortSide to shortSide
            PRESET_750P -> {
                val s = 750
                val l = even((s * longSide.toDouble() / shortSide.toDouble()).toInt()).coerceIn(960, 2200)
                s to l
            }
            else -> return null
        }

        val w = even(if (landscapeNative) newLong else newShort).coerceIn(480, 4320)
        val h = even(if (landscapeNative) newShort else newLong).coerceIn(480, 4320)
        return w to h
    }

    fun applyResolution(ctx: Context, width: Int, height: Int): String {
        if (!SystemReader.isReady()) return "Нужен доступ Shizuku"
        if (width < 480 || height < 480) return "Минимум 480×480"
        if (width > 4320 || height > 4320) return "Максимум 4320×4320"

        val phys = readPhysical(ctx) ?: return "Не удалось прочитать Physical size"
        val w = even(width)
        val h = even(height)

        val oldShort = min(phys.width, phys.height)
        val newShort = min(w, h)

        val sb = StringBuilder()
        sb.append("settings delete global display_size_forced 2>/dev/null; ")
        sb.append("wm size ${w}x${h}")
        if (phys.density > 0) {
            val nd = max(120, (phys.density * newShort.toFloat() / oldShort.toFloat()).toInt()).coerceIn(120, 720)
            sb.append("; wm density $nd")
        }

        SystemReader.read(sb.toString(), 6000L)
        AppPrefs(ctx).setDisplayTweaked(true)
        resPrefs(ctx).edit().putLong("revert_at", System.currentTimeMillis() + 25_000L).apply()
        OpLog.log("Растяг применён: ${w}x${h}")
        return "Растяг: ${w}×${h}"
    }

    fun revert(ctx: Context): String {
        if (!SystemReader.isReady()) return "Нужен доступ Shizuku"
        val p = resPrefs(ctx)
        val sb = StringBuilder()
        sb.append("settings delete global display_size_forced 2>/dev/null; ")
        sb.append("wm size reset; wm density reset")
        SystemReader.read(sb.toString(), 6000L)
        p.edit().clear().apply()
        AppPrefs(ctx).setDisplayTweaked(false)
        OpLog.log("Разрешение сброшено")
        return "Экран: исходное разрешение"
    }

    fun getRevertAt(ctx: Context): Long = resPrefs(ctx).getLong("revert_at", 0L)

    fun resolveTargetPackage(prefs: AppPrefs): Pair<String, Long> {
        val customPkg = prefs.getLastPackage().trim()
        if (customPkg.isNotBlank() && customPkg.contains(".")) {
            val delay = when {
                customPkg.contains("pubg", true) || customPkg == "com.tencent.ig" -> 9_000L
                customPkg.contains("oxide", true) -> 27_000L
                else -> 22_000L
            }
            return customPkg to delay
        }
        return when (prefs.getSelectedGame()) {
            "pubg" -> "com.tencent.ig" to 9_000L
            "oxide" -> "com.catsbit.oxidesurvivalisland" to 27_000L
            else -> "com.axlebolt.standoff2" to 22_000L
        }
    }

    fun getLaunchIntent(ctx: Context, pkg: String): Intent? = try {
        ctx.packageManager.getLaunchIntentForPackage(pkg)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
    } catch (_: Throwable) {
        null
    }
}
