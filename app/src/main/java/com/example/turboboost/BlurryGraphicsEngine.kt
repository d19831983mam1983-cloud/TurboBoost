package com.example.turboboost

import android.content.Context
import java.util.Locale

/**
 * Мыльная графика (аналог Texture Detail / Lite Mode из Zayon):
 * снижает внутренний масштаб рендера игры и переключает графический профиль
 * строго на пакет, указанный в приложении, через Shizuku (без Root).
 */
object BlurryGraphicsEngine {

    data class Level(
        val id: Int,
        val label: String,
        val downscale: Float,
        val description: String
    )

    val LEVELS = listOf(
        Level(0, "Оригинал", 0f, "Стандартная графика игры"),
        Level(1, "Лёгкое мыло", 0.70f, "Мягкое снижение нагрузки, чёткий UI"),
        Level(2, "Среднее мыло", 0.55f, "Баланс мыльной графики и FPS"),
        Level(3, "Сильное мыло", 0.42f, "Максимально лёгкий рендер (как Kotak)"),
        Level(4, "Экстрим-мыло", 0.30f, "Ультра-мыльная графика для слабых GPU")
    )

    fun levelName(id: Int): String = LEVELS.getOrElse(id) { LEVELS[0] }.label

    fun apply(
        ctx: Context,
        pkgRaw: String,
        levelId: Int,
        targetHz: Int = 120,
        useAngle: Boolean = false,
        restartGame: Boolean = false
    ): String {
        val pkg = SystemReader.sanitizeArg(pkgRaw)
        if (pkg.isBlank() || !pkg.contains(".")) return "Укажи корректный пакет игры в поле «ИГРА»"
        if (!SystemReader.isReady()) return "Нужен доступ Shizuku"

        val lvl = LEVELS.getOrElse(levelId.coerceIn(0, LEVELS.lastIndex)) { LEVELS[0] }
        if (lvl.id == 0) return reset(ctx, pkg, restartGame)

        val caps = DeviceCompatMatrix.probe(ctx)
        val factorStr = String.format(Locale.US, "%.2f", lvl.downscale)
        val hz = targetHz.coerceIn(60, 240)

        val sb = StringBuilder()
        // 1. Game Mode Performance + Downscale (Android 12-16)
        sb.append("cmd game mode performance $pkg 2>/dev/null; ")
        sb.append("cmd game set --mode performance --downscale $factorStr --fps $hz $pkg 2>/dev/null; ")
        sb.append("cmd game set --downscale $factorStr $pkg 2>/dev/null; ")

        // 2. device_config game_overlay (универсально для Samsung, Xiaomi, Realme, Pixel, Vivo, Tecno и др.)
        if (caps.hasDeviceConfig) {
            val overlaySpec = "mode=2,downscaleFactor=$factorStr,fps=$hz:mode=3,downscaleFactor=$factorStr"
            sb.append("cmd device_config put game_overlay $pkg $overlaySpec 2>/dev/null; ")
            sb.append("device_config put game_overlay $pkg $overlaySpec 2>/dev/null; ")
        }

        // 3. Облегчённый рендер без тяжёлого MSAA
        sb.append("setprop debug.egl.force_msaa false 2>/dev/null; ")
        sb.append("setprop debug.hwui.render_ahead 1 2>/dev/null; ")

        // 4. ANGLE (Vulkan-бэкенд для GLES) если включён и поддерживается
        if (useAngle && caps.hasAngleSupport) {
            sb.append("settings put global angle_gl_driver_selection_pkgs $pkg; ")
            sb.append("settings put global angle_gl_driver_selection_values angle; ")
        }

        if (restartGame) {
            sb.append("am force-stop $pkg 2>/dev/null; ")
        }

        SystemReader.read(sb.toString(), 8000L)

        // Включаем игровой графический драйвер для данного пакета
        try {
            DeviceInfo(ctx).setDriverMode(pkg, 1)
        } catch (_: Throwable) {}

        val prefs = AppPrefs(ctx)
        prefs.setBlurryLevel(lvl.id)
        prefs.setBlurryPkg(pkg)
        OpLog.log("Мыльная графика: ${lvl.label} ($factorStr) -> $pkg")

        val note = if (restartGame) " · перезапусти игру" else ""
        return "Графика: ${lvl.label} ($factorStr) -> $pkg$note"
    }

    fun reset(ctx: Context, pkgRaw: String, restartGame: Boolean = false): String {
        val prefs = AppPrefs(ctx)
        val pkg = SystemReader.sanitizeArg(pkgRaw.ifBlank { prefs.getBlurryPkg() })
        if (pkg.isBlank()) {
            prefs.setBlurryLevel(0)
            prefs.setBlurryPkg("")
            return "Графика: оригинал"
        }
        if (!SystemReader.isReady()) return "Нужен доступ Shizuku"

        val sb = StringBuilder()
        sb.append("cmd game set --downscale disable $pkg 2>/dev/null; ")
        sb.append("cmd game mode standard $pkg 2>/dev/null; ")
        sb.append("cmd device_config delete game_overlay $pkg 2>/dev/null; ")
        sb.append("device_config delete game_overlay $pkg 2>/dev/null; ")
        sb.append("settings delete global angle_gl_driver_selection_pkgs 2>/dev/null; ")
        sb.append("settings delete global angle_gl_driver_selection_values 2>/dev/null; ")
        if (restartGame) {
            sb.append("am force-stop $pkg 2>/dev/null; ")
        }
        SystemReader.read(sb.toString(), 8000L)

        prefs.setBlurryLevel(0)
        prefs.setBlurryPkg("")
        OpLog.log("Мыльная графика: сброшена ($pkg)")
        return "Графика: оригинал ($pkg)"
    }
}
