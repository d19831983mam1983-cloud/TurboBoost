package com.example.turboboost

import android.content.Context
import android.os.Build
import kotlin.math.hypot

/**
 * Универсальная матрица совместимости для 10M+ Android 8–16 смартфонов и планшетов:
 * поддержка всех OEM-оболочек (OneUI, HyperOS/MIUI, ColorOS/RealmeUI/OxygenOS, Funtouch/OriginOS,
 * EMUI/MagicOS, HiOS/XOS, Pixel/AOSP, MyUX/HelloUI, ROG UI, RedMagic OS, Nothing OS и др.),
 * всех GPU (Adreno, Mali/Immortalis, Xclipse, PowerVR) и планшетной геометрии.
 */
object DeviceCompatMatrix {

    enum class OemFamily(val title: String) {
        XIAOMI("Xiaomi / Redmi / POCO"),
        SAMSUNG("Samsung OneUI"),
        OPPO_REALME("Realme / OPPO / OnePlus"),
        VIVO_IQOO("Vivo / iQOO"),
        HUAWEI_HONOR("Huawei / Honor"),
        TRANSSION("Tecno / Infinix / itel"),
        GOOGLE("Google Pixel"),
        MOTOROLA("Motorola"),
        ASUS("ASUS ROG / Zenfone"),
        NUBIA_ZTE("Nubia / RedMagic / ZTE"),
        NOTHING("Nothing"),
        SONY("Sony Xperia"),
        LENOVO("Lenovo"),
        MEIZU("Meizu"),
        NOKIA("Nokia / HMD"),
        RUGGED("Doogee / Ulefone / Blackview"),
        GENERIC("Android Universal")
    }

    data class Capabilities(
        val oem: OemFamily,
        val isTablet: Boolean,
        val diagonalInches: Double,
        val sdk: Int,
        val hasCmdGame: Boolean,
        val hasDeviceConfig: Boolean,
        val hasAngleSupport: Boolean,
        val hasUpdatableDriver: Boolean
    )

    @Volatile private var cachedCaps: Capabilities? = null

    fun clearCache() {
        cachedCaps = null
    }

    fun detectOem(): OemFamily {
        val m = "${Build.MANUFACTURER} ${Build.BRAND} ${Build.PRODUCT}".lowercase()
        return when {
            m.contains("xiaomi") || m.contains("redmi") || m.contains("poco") || m.contains("blackshark") -> OemFamily.XIAOMI
            m.contains("samsung") -> OemFamily.SAMSUNG
            m.contains("realme") || m.contains("oppo") || m.contains("oneplus") -> OemFamily.OPPO_REALME
            m.contains("vivo") || m.contains("iqoo") -> OemFamily.VIVO_IQOO
            m.contains("huawei") || m.contains("honor") -> OemFamily.HUAWEI_HONOR
            m.contains("tecno") || m.contains("infinix") || m.contains("itel") || m.contains("transsion") -> OemFamily.TRANSSION
            m.contains("google") || m.contains("pixel") -> OemFamily.GOOGLE
            m.contains("motorola") || m.contains("moto") -> OemFamily.MOTOROLA
            m.contains("asus") || m.contains("rog") -> OemFamily.ASUS
            m.contains("nubia") || m.contains("zte") || m.contains("redmagic") -> OemFamily.NUBIA_ZTE
            m.contains("nothing") || m.contains("cmf") -> OemFamily.NOTHING
            m.contains("sony") -> OemFamily.SONY
            m.contains("lenovo") -> OemFamily.LENOVO
            m.contains("meizu") -> OemFamily.MEIZU
            m.contains("nokia") || m.contains("hmd") -> OemFamily.NOKIA
            m.contains("doogee") || m.contains("ulefone") || m.contains("blackview") || m.contains("oukitel") || m.contains("cubot") -> OemFamily.RUGGED
            else -> OemFamily.GENERIC
        }
    }

    fun probe(ctx: Context): Capabilities {
        cachedCaps?.let { return it }
        val dm = ctx.resources.displayMetrics
        val xdpi = if (dm.xdpi > 40f) dm.xdpi else dm.densityDpi.toFloat().coerceAtLeast(160f)
        val ydpi = if (dm.ydpi > 40f) dm.ydpi else dm.densityDpi.toFloat().coerceAtLeast(160f)
        val diag = hypot((dm.widthPixels / xdpi).toDouble(), (dm.heightPixels / ydpi).toDouble())
        val swDp = ctx.resources.configuration.smallestScreenWidthDp
        val isTablet = swDp >= 600 || diag >= 7.2

        val probeOut = if (SystemReader.isReady()) {
            SystemReader.read(
                "echo @g; cmd game help 2>&1 | head -n 2; " +
                "echo @d; cmd device_config help 2>&1 | head -n 1; " +
                "echo @a; getprop ro.gfx.angle.supported"
            )
        } else ""

        val hasCmdGame = Build.VERSION.SDK_INT >= 31 &&
            (probeOut.contains("Game manager", true) || probeOut.contains("downscale", true) || probeOut.contains("mode", true))
        val hasDeviceConfig = Build.VERSION.SDK_INT >= 29 && !probeOut.contains("Can't find service: device_config", true)
        val hasAngle = probeOut.contains("@a\ntrue", true) || probeOut.contains("@a\n1", true)
        val hasDriver = Build.VERSION.SDK_INT >= 29

        val caps = Capabilities(
            oem = detectOem(),
            isTablet = isTablet,
            diagonalInches = diag,
            sdk = Build.VERSION.SDK_INT,
            hasCmdGame = hasCmdGame,
            hasDeviceConfig = hasDeviceConfig,
            hasAngleSupport = hasAngle,
            hasUpdatableDriver = hasDriver
        )
        if (SystemReader.isReady()) cachedCaps = caps
        return caps
    }

    fun refreshRateCommands(oem: OemFamily, hz: Int): String {
        val sb = StringBuilder()
        sb.append("settings put system peak_refresh_rate $hz; ")
        sb.append("settings put system min_refresh_rate $hz; ")
        when (oem) {
            OemFamily.XIAOMI -> {
                sb.append("settings put secure miui_refresh_rate $hz; ")
                sb.append("settings put secure user_refresh_rate $hz; ")
            }
            OemFamily.SAMSUNG -> {
                sb.append("settings put secure refresh_rate_mode ${if (hz > 60) 1 else 0}; ")
            }
            OemFamily.OPPO_REALME -> {
                val modeVal = when {
                    hz >= 120 -> 3
                    hz >= 90 -> 1
                    else -> 2
                }
                sb.append("settings put secure oplus_customize_screen_refresh_rate $modeVal; ")
            }
            OemFamily.VIVO_IQOO -> {
                sb.append("settings put global vivo_screen_refresh_rate_mode $hz; ")
            }
            OemFamily.HUAWEI_HONOR -> {
                sb.append("settings put secure hw_refresh_rate $hz; ")
            }
            OemFamily.TRANSSION -> {
                sb.append("settings put system transsion_refresh_rate $hz; ")
            }
            OemFamily.NUBIA_ZTE -> {
                sb.append("settings put global db_screen_rate $hz; ")
            }
            else -> {}
        }
        return sb.toString()
    }

    fun touchRateCommands(oem: OemFamily, rateHz: Int): String {
        if (rateHz <= 0) return "settings delete system touch_sampling_rate; "
        val sb = StringBuilder("settings put system touch_sampling_rate $rateHz; ")
        when (oem) {
            OemFamily.SAMSUNG -> sb.append("settings put system auto_adjust_touch 1; ")
            OemFamily.OPPO_REALME -> sb.append("settings put secure oplus_touch_sampling_rate $rateHz; ")
            OemFamily.XIAOMI -> sb.append("settings put secure game_touch_response_level 3; ")
            else -> {}
        }
        return sb.toString()
    }

    val gameSpacePackages = listOf(
        "com.miui.securitycenter",
        "com.samsung.android.game.gamehome",
        "com.coloros.gamespace",
        "com.coloros.gamespaceui",
        "com.oplus.games",
        "com.vivo.gamecube",
        "com.huawei.gameassistant",
        "com.hihonor.gameassistant",
        "com.transsion.game",
        "com.transsion.gamemode",
        "com.asus.gamewidget",
        "cn.nubia.gamelauncher",
        "com.motorola.gametime",
        "com.sonymobile.gameenhancer",
        "com.lenovo.legionzone"
    )
}
