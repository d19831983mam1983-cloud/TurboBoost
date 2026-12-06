package com.example.turboboost

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class MainActivity : AppCompatActivity() {

    companion object {
        private val appHandler = Handler(Looper.getMainLooper())
        private val resRevertToken = Any()
    }

    lateinit var ui: OptimizerUI
    lateinit var info: DeviceInfo
    lateinit var prefs: AppPrefs
    val ex = Executors.newFixedThreadPool(4)
    val main = Handler(Looper.getMainLooper())
    var busy = false
    var uiBuilt = false
    var lastSlow = 0L
    var loopStarted = false
    var destroyed = false
    var currentScreen = ""
    private var enteredMain = false

    fun bg(b: () -> Unit) {
        try { ex.execute { try { b() } catch (e: Throwable) { Log.e("TurboBoost", "bg", e) } } } catch (_: RejectedExecutionException) {}
    }

    val store by lazy { AccountStore(this) }
    val pickAvatar = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> if (uri != null) saveProfileImage(uri, true) }
    val pickBanner = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> if (uri != null) saveProfileImage(uri, false) }
    val pickBackup = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? -> if (uri != null) bg { val r = BackupRestore.importJson(this, uri); main.post { Toast.makeText(this, r, Toast.LENGTH_LONG).show() } } }

    val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            Toast.makeText(this, "Загрузка фона...", Toast.LENGTH_SHORT).show()
            bg {
                try {
                    val dm = resources.displayMetrics
                    val bmp = decodeSampledBitmap(uri, dm.widthPixels, dm.heightPixels)
                    if (bmp != null) {
                        saveBgToInternal(bmp)
                        main.post { if (!destroyed && uiBuilt) { ui.setBackgroundBitmap(bmp); Toast.makeText(this, "Фон установлен", Toast.LENGTH_SHORT).show() } }
                    } else main.post { Toast.makeText(this, "Не удалось загрузить", Toast.LENGTH_SHORT).show() }
                } catch (e: Throwable) { main.post { Toast.makeText(this, "Ошибка: ${e.message}", Toast.LENGTH_SHORT).show() } }
            }
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        // Гарантированный тёмный фон окна — полностью исключает белый экран на светлой теме
        window.setBackgroundDrawable(ColorDrawable(Color.parseColor("#05070A")))
        window.statusBarColor = Color.parseColor("#05070A")
        window.navigationBarColor = Color.parseColor("#05070A")

        info = DeviceInfo(this)
        prefs = AppPrefs(this)
        ui = OptimizerUI(this)
        ui.maxHz = info.supportedHz().maxOrNull() ?: 60

        OpLog.init(this)
        try { ShizukuHelper.init(this) } catch (_: Throwable) {}
        ShizukuHelper.onBinderReceived = { main.post { if (!destroyed) syncShizukuState(autoRequest = false) } }
        ShizukuHelper.onPermissionResult = { granted ->
            main.post {
                if (destroyed) return@post
                if (granted) ShizukuHelper.bindService()
                syncShizukuState(autoRequest = false)
            }
        }
        ShizukuHelper.onServiceReady = { ready ->
            main.post {
                if (destroyed) return@post
                if (uiBuilt) {
                    ui.setShizukuBanner(ready || SystemReader.isReady(), ShizukuHelper.isAvailable())
                    if (ready) ui.setStatus("Shizuku подключён ✓")
                }
            }
        }

        // Быстрый неблокирующий сплэш -> всегда входим на главный экран без зависаний
        val splash = SplashScreen(this)
        setContentView(splash as View)
        splash.start { enterMainOnce() }
        // Аварийный watchdog на случай прерывания системным диалогом
        main.postDelayed({ enterMainOnce() }, 1200L)

        showPendingCrash()
    }

    private fun enterMainOnce() {
        if (destroyed || enteredMain) return
        enteredMain = true
        buildMain()
        syncShizukuState(autoRequest = true)
        // Запрос уведомлений ПОСЛЕ входа в интерфейс, чтобы не ломать старт
        main.postDelayed({
            if (destroyed || isFinishing) return@postDelayed
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                try { ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2001) } catch (_: Throwable) {}
            }
        }, 700L)
    }

    override fun onResume() {
        super.onResume()
        if (enteredMain && !destroyed) {
            syncShizukuState(autoRequest = false)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (currentScreen.isNotEmpty() && currentScreen != "main") {
            when (currentScreen) {
                "admin" -> openProfile()
                "sense_finder" -> {
                    try { requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } catch (_: Throwable) {}
                    buildMain()
                }
                else -> buildMain()
            }
            return
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onDestroy() {
        destroyed = true
        main.removeCallbacksAndMessages(null)
        ShizukuHelper.onBinderReceived = null
        ShizukuHelper.onPermissionResult = null
        ShizukuHelper.onServiceReady = null
        try { ex.shutdownNow() } catch (_: Throwable) {}
        super.onDestroy()
    }

    fun syncShizukuState(autoRequest: Boolean) {
        val avail = ShizukuHelper.isAvailable()
        val perm = ShizukuHelper.hasPermission()
        if (avail && perm) {
            ShizukuHelper.bindService()
            if (uiBuilt) {
                ui.setShizukuBanner(true, true)
                if (ui.lastStatus == "Готов к работе" || ui.lastStatus.contains("Shizuku")) {
                    ui.setStatus("Shizuku подключён ✓")
                }
            }
        } else {
            if (autoRequest && avail && !perm) {
                ShizukuHelper.requestPermission()
            }
            if (uiBuilt) {
                ui.setShizukuBanner(false, avail)
            }
        }
    }

    private fun showPendingCrash() {
        val log = CrashHandler.pending(this) ?: return
        CrashHandler.clear(this)
        try {
            val pathHint = CrashHandler.externalPath(this)?.let { "\n\nФайл также сохранён:\n$it" } ?: ""
            val fullText = "Отправьте этот лог разработчику, чтобы исправить вылет.$pathHint\n\n$log"
            val scroll = android.widget.ScrollView(this)
            val tv = android.widget.TextView(this).apply {
                text = fullText; setTextIsSelectable(true); setTextColor(Color.parseColor("#E0E0E0"))
                textSize = 12f; typeface = android.graphics.Typeface.MONOSPACE; setPadding(40, 30, 40, 30)
            }
            scroll.addView(tv)
            AlertDialog.Builder(this)
                .setTitle("Прошлый запуск завершился ошибкой")
                .setView(scroll)
                .setPositiveButton("Копировать") { _, _ ->
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("TurboBoost crash", log))
                    Toast.makeText(this, "Лог скопирован", Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton("Поделиться") { _, _ ->
                    try {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"; putExtra(Intent.EXTRA_SUBJECT, "TurboBoost Crash Log"); putExtra(Intent.EXTRA_TEXT, log)
                        }
                        startActivity(Intent.createChooser(send, "Отправить краш-лог"))
                    } catch (_: Throwable) {}
                }
                .setNegativeButton("Закрыть", null).show()
        } catch (_: Throwable) {}
    }

    fun ready(): Boolean {
        if (!SystemReader.isReady()) {
            val avail = ShizukuHelper.isAvailable()
            if (avail && !ShizukuHelper.hasPermission()) {
                ShizukuHelper.requestPermission()
                Toast.makeText(this, "Выдайте разрешение Shizuku", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "Запустите Shizuku и подключите доступ", Toast.LENGTH_SHORT).show()
            }
            if (uiBuilt) ui.setShizukuBanner(false, avail)
            return false
        }
        return true
    }

    fun hasUsageAccess(): Boolean = try {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            appOps.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName)
        }
        mode == android.app.AppOpsManager.MODE_ALLOWED
    } catch (_: Throwable) { false }

    fun hasOverlayPermission(): Boolean = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)

    fun isServiceRunning(clazz: Class<*>): Boolean = try {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        @Suppress("DEPRECATION") am.getRunningServices(Int.MAX_VALUE).any { it.service.className == clazz.name }
    } catch (_: Throwable) { false }

    fun decodeSampledBitmap(uri: Uri, reqWidth: Int, reqHeight: Int): Bitmap? {
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            options.inSampleSize = calculateInSampleSize(options, reqWidth, reqHeight)
            options.inJustDecodeBounds = false
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        } catch (_: Throwable) { null }
    }

    fun calculateInSampleSize(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val (height, width) = options.outHeight to options.outWidth
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2; val halfWidth = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) inSampleSize *= 2
        }
        return inSampleSize
    }

    fun saveBgToInternal(bmp: Bitmap) { try { java.io.File(filesDir, "bg_custom.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (_: Throwable) {} }
    fun loadBgFromInternal(): Bitmap? = try { val f = java.io.File(filesDir, "bg_custom.png"); if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null } catch (_: Throwable) { null }

    fun saveProfileImage(uri: Uri, avatar: Boolean) {
        val acc = store.current() ?: return
        Toast.makeText(this, "Загрузка...", Toast.LENGTH_SHORT).show()
        bg {
            try {
                val raw = if (avatar) decodeSampledBitmap(uri, 512, 512) else decodeSampledBitmap(uri, 1280, 720)
                if (raw != null) {
                    val f: java.io.File
                    if (avatar) {
                        val side = Math.min(raw.width, raw.height)
                        var sq = Bitmap.createBitmap(raw, (raw.width - side) / 2, (raw.height - side) / 2, side, side)
                        if (side > 512) sq = Bitmap.createScaledBitmap(sq, 512, 512, true)
                        f = java.io.File(filesDir, "avatar_" + acc.id + ".png")
                        f.outputStream().use { sq.compress(Bitmap.CompressFormat.PNG, 95, it) }
                    } else {
                        f = java.io.File(filesDir, "banner_" + acc.id + ".png")
                        f.outputStream().use { raw.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    }
                    store.setImage(acc.id, avatar, f.absolutePath)
                    main.post { if (!destroyed) openProfile() }
                } else main.post { Toast.makeText(this, "Не удалось открыть картинку", Toast.LENGTH_SHORT).show() }
            } catch (e: Throwable) { Log.e("TurboBoost", "profile image", e) }
        }
    }

    fun scheduleResRevert(appCtx: Context, delayMs: Long) {
        appHandler.removeCallbacksAndMessages(resRevertToken)
        val rev = Runnable {
            Thread {
                try {
                    if (ShizukuBridge.ensure(appCtx, 3000L)) {
                        DisplayStretchEngine.revert(appCtx)
                    }
                } catch (_: Throwable) {}
                appHandler.post {
                    try { Toast.makeText(appCtx, "Разрешение возвращено", Toast.LENGTH_SHORT).show() } catch (_: Throwable) {}
                }
            }.start()
        }
        appHandler.postAtTime(rev, resRevertToken, android.os.SystemClock.uptimeMillis() + delayMs)
    }

    fun manualResetRes() {
        appHandler.removeCallbacksAndMessages(resRevertToken)
        if (!ready()) return
        bg { val r = DisplayStretchEngine.revert(this); main.post { if (uiBuilt && !destroyed) ui.setStatus(r) } }
    }
}

fun MainActivity.openShizuku() {
    val pkg = "moe.shizuku.privileged.api"
    try {
        val i = packageManager.getLaunchIntentForPackage(pkg)
        startActivity(i ?: Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
    } catch (_: Throwable) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/RikkaApps/Shizuku/releases"))) } catch (_: Throwable) {}
    }
}

fun MainActivity.openProfile() {
    currentScreen = "profile"
    val screen = ProfileScreen(this, store, prefs.getSavedGames().size)
    screen.onBack = { buildMain() }
    screen.onPickAvatar = { pickAvatar.launch("image/*") }
    screen.onPickBanner = { pickBanner.launch("image/*") }
    screen.onOpenAdmin = { openAdminPanel() }
    screen.onRefresh = { openProfile() }
    screen.onIdClick = { showAdminUnlock() }
    setContentView(screen.build())
}

fun MainActivity.showAdminUnlock() {
    val me = store.current() ?: return
    if (me.isAdmin) {
        try {
            AlertDialog.Builder(this).setTitle("Админ-доступ")
                .setItems(arrayOf("Открыть админ-панель", "Выйти из админки")) { _, which ->
                    if (which == 0) openAdminPanel() else { store.revokeAdmin(me.id); openProfile() }
                }.setNegativeButton("Закрыть", null).show()
        } catch (_: Throwable) {}
        return
    }
    val pad = (20 * resources.displayMetrics.density).toInt()
    val box = android.widget.LinearLayout(this)
    box.orientation = android.widget.LinearLayout.VERTICAL; box.setPadding(pad, pad / 2, pad, 0)
    val idInput = android.widget.EditText(this).apply { hint = "ID админа"; isSingleLine = true }
    val passInput = android.widget.EditText(this).apply { hint = "Пароль"; isSingleLine = true; inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
    box.addView(idInput); box.addView(passInput)
    try {
        AlertDialog.Builder(this).setTitle("Вход для админов").setView(box)
            .setPositiveButton("Войти") { _, _ ->
                bg {
                    val r = AdminAuth.verify(this, idInput.text.toString(), passInput.text.toString())
                    main.post {
                        if (destroyed) return@post
                        when (r) {
                            1, 2 -> { store.grantAdmin(me.id, r); Toast.makeText(this, "Админ-доступ открыт", Toast.LENGTH_SHORT).show(); openProfile() }
                            -1 -> Toast.makeText(this, "Слишком много попыток. Подожди пару минут", Toast.LENGTH_LONG).show()
                            else -> Toast.makeText(this, "Неверный ID или пароль", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.setNegativeButton("Отмена", null).show()
    } catch (_: Throwable) {}
}

fun MainActivity.openAdminPanel() {
    val me = store.current()
    if (me == null || !me.isAdmin) { Toast.makeText(this, "Нет доступа", Toast.LENGTH_SHORT).show(); return }
    currentScreen = "admin"
    val panel = AdminPanelScreen(this, store, me.id)
    panel.onBack = { openProfile() }
    panel.onRefresh = { openAdminPanel() }
    setContentView(panel.build())
}

fun MainActivity.openSenseFinder() {
    currentScreen = "sense_finder"
    val finder = SenseFinderScreen(this)
    finder.onBack = {
        try { requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED } catch (_: Throwable) {}
        buildMain()
    }
    finder.onResult = { sens, scope, accel -> OpLog.log("Подбор сенсы"); Toast.makeText(this, String.format(java.util.Locale.US, "Сенса: %.2f / %.2f / %.2f", sens, scope, accel), Toast.LENGTH_LONG).show() }
    setContentView(finder.build())
}

fun MainActivity.openSenseCustom() {
    currentScreen = "sense_custom"
    val screen = SenseCustomScreen(this, prefs)
    screen.onBack = { buildMain() }
    screen.onApply = {
        if (ready()) {
            bg {
                val r = info.applyCustomSense(prefs.getPointerSpeed(), prefs.getSenseTouchRate(), prefs.isTouchPredictionOff(), prefs.isTouchBlockingZero(), prefs.isMotionAggregationOff())
                info.applyAnimationScale(prefs.getAnimScale())
                if (info.isGtGpuTunerSupported()) info.applyGtGpuTuner(prefs.isGtGpuTuner())
                prefs.setSenseLevel(-1)
                main.post { Toast.makeText(this, r, Toast.LENGTH_SHORT).show(); buildMain(); ui.setStatus(r) }
            }
        }
    }
    screen.onReset = {
        if (ready()) {
            bg {
                val r = info.resetCustomSense(); info.resetAnimationScale()
                if (info.isGtGpuTunerSupported()) info.resetGameTurbo()
                prefs.setPointerSpeed(0); prefs.setSenseTouchRate(0); prefs.setTouchPredictionOff(false); prefs.setTouchBlockingZero(false); prefs.setMotionAggregationOff(false); prefs.setAnimScale(100); prefs.setGtGpuTuner(false)
                main.post { Toast.makeText(this, r, Toast.LENGTH_SHORT).show() }
            }
        }
    }
    setContentView(screen.build())
}

fun MainActivity.openSettings() {
    currentScreen = "settings"
    val settings = SettingsScreen(this)
    settings.setFeatureStates(prefs.isAutoSession(), prefs.isOverlayEnabled(), hasUsageAccess(), prefs.isGameOverlay())
    settings.onBack = { buildMain() }
    settings.onThemeSelected = { idx -> prefs.setThemeIndex(idx); buildMain() }
    settings.onGameSelected = { id -> prefs.setSelectedGame(id); openSettings() }
    settings.onPickBackground = { pickImage.launch("image/*") }
    settings.onResetBackground = { ui.setBackgroundBitmap(null); try { java.io.File(filesDir, "bg_custom.png").delete() } catch (_: Throwable) {} }
    settings.onAutoSessionToggle = { on -> prefs.setAutoSession(on); if (on) { if (!hasUsageAccess()) { Toast.makeText(this, "Выдайте доступ к статистике", Toast.LENGTH_LONG).show(); try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Throwable) {} }; if (prefs.isActive()) alive(true) } }
    settings.onOverlayToggle = { on -> prefs.setOverlayEnabled(on); if (on) { if (hasOverlayPermission()) try { startService(Intent(this, MonitorOverlayService::class.java)) } catch (_: Throwable) {} else { try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (_: Throwable) {} } } else try { startService(Intent(this, MonitorOverlayService::class.java).setAction("STOP")) } catch (_: Throwable) {} }
    settings.onRequestUsageAccess = { try { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } catch (_: Throwable) {} }
    settings.onExportBackup = { bg { val f = BackupRestore.exportJson(this); main.post { if (f != null) BackupRestore.share(this, f) else Toast.makeText(this, "Ошибка бэкапа", Toast.LENGTH_SHORT).show() } } }
    settings.onImportBackup = { pickBackup.launch("application/json") }
    settings.onShowLog = { showLogDialog() }
    settings.onGameOverlayToggle = { on -> prefs.setGameOverlay(on); if (on) { if (hasOverlayPermission()) try { startService(Intent(this, GameOverlayService::class.java)) } catch (_: Throwable) {} else { try { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) } catch (_: Throwable) {} } } else try { startService(Intent(this, GameOverlayService::class.java).setAction("STOP")) } catch (_: Throwable) {} }
    setContentView(settings.build())
}

fun MainActivity.showLogDialog() {
    try {
        val items = OpLog.entries(); val text = if (items.isEmpty()) "Журнал пуст" else items.joinToString("\n")
        val scroll = android.widget.ScrollView(this); val tv = android.widget.TextView(this).apply { this.text = text; setTextIsSelectable(true); setTextColor(Color.parseColor("#E0E0E0")); textSize = 12f; typeface = android.graphics.Typeface.MONOSPACE; setPadding(40, 30, 40, 30) }
        scroll.addView(tv)
        AlertDialog.Builder(this).setTitle("Журнал операций").setView(scroll).setPositiveButton("ОК", null).setNegativeButton("Очистить") { _, _ -> OpLog.clear() }.show()
    } catch (_: Throwable) {}
}

fun MainActivity.openLauncher() {
    currentScreen = "launcher"
    val saved = prefs.getSavedGames(); val pm = packageManager
    val list = mutableListOf<Pair<String, String>>()
    for (pkg in saved) { try { list.add(pkg to pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()) } catch (_: Throwable) {} }
    val launcher = LauncherScreen(this)
    launcher.onBack = { buildMain() }
    launcher.onAddGame = { showAppPicker() }
    launcher.onRemoveGame = { pkg -> prefs.removeGame(pkg); openLauncher() }
    launcher.onGameClick = { pkg, autoOpt -> prefs.setLastPackage(pkg); ui.setPackageText(pkg); if (autoOpt && !prefs.isActive()) toggle() }
    setContentView(launcher.build(list))
}

fun MainActivity.showAppPicker() {
    bg {
        val pm = packageManager; val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
        val list = mutableListOf<Pair<String, String>>()
        for (a in apps) { if (pm.getLaunchIntentForPackage(a.packageName) == null) continue; list.add(a.packageName to pm.getApplicationLabel(a).toString()) }
        val sorted = list.sortedBy { it.second.lowercase() }
        main.post {
            if (isFinishing || destroyed) return@post
            AlertDialog.Builder(this).setTitle("Выберите игру").setItems(sorted.map { it.second }.toTypedArray()) { _, idx -> prefs.saveGame(sorted[idx].first); openLauncher() }.setNegativeButton("Отмена", null).show()
        }
    }
}

fun MainActivity.launchStretch() {
    val preset = prefs.getStretchPreset()
    if (preset == DisplayStretchEngine.PRESET_STANDARD) {
        manualResetRes()
        Toast.makeText(this, "Стандарт: разрешение сброшено", Toast.LENGTH_SHORT).show()
        return
    }
    if (!ready()) return
    val (pkg, delay) = DisplayStretchEngine.resolveTargetPackage(prefs)
    val launch = DisplayStretchEngine.getLaunchIntent(this, pkg)
    if (launch == null) {
        Toast.makeText(this, "Игра не установлена: $pkg", Toast.LENGTH_LONG).show()
        return
    }
    ui.setStatus("Растяг ${DisplayStretchEngine.presetName(preset)} для $pkg…")
    bg {
        val dims = DisplayStretchEngine.computePresetDims(this, preset)
        if (dims == null) {
            main.post { if (uiBuilt && !destroyed) ui.setStatus("Ошибка чтения экрана (wm size)") }
            return@bg
        }
        val r = DisplayStretchEngine.applyResolution(this, dims.first, dims.second)
        main.post {
            if (destroyed) return@post
            if (uiBuilt) ui.setStatus(r)
            try { startActivity(launch) } catch (_: Throwable) {}
            scheduleResRevert(applicationContext, delay)
            Toast.makeText(this, "$r · возврат через ${delay / 1000} сек", Toast.LENGTH_SHORT).show()
        }
    }
}

fun MainActivity.applyBlurryGraphics(levelId: Int, restartGame: Boolean) {
    if (!ready()) return
    val pkg = prefs.getLastPackage().trim()
    if (pkg.isBlank() || !pkg.contains(".")) {
        Toast.makeText(this, "Сначала укажи пакет игры в поле «ИГРА»", Toast.LENGTH_LONG).show()
        return
    }
    ui.setStatus("Применяю мыльную графику на $pkg…")
    bg {
        val r = BlurryGraphicsEngine.apply(
            ctx = this,
            pkgRaw = pkg,
            levelId = levelId,
            targetHz = prefs.getTargetHz(),
            useAngle = prefs.isBlurryAngle(),
            restartGame = restartGame
        )
        main.post {
            if (destroyed || !uiBuilt) return@post
            ui.setBlurryLevel(prefs.getBlurryLevel())
            ui.setStatus(r)
            Toast.makeText(this, r, Toast.LENGTH_SHORT).show()
            if (restartGame && levelId > 0) {
                DisplayStretchEngine.getLaunchIntent(this, pkg)?.let {
                    try { startActivity(it) } catch (_: Throwable) {}
                }
            }
        }
    }
}

fun MainActivity.async(b: () -> String) { bg { val r = b(); main.post { try { if (uiBuilt && !destroyed) ui.setStatus(r) } catch (_: Throwable) {} } } }

fun MainActivity.games(g: List<Pair<String, String>>) {
    if (g.isEmpty()) { Toast.makeText(this, "Игры не найдены", Toast.LENGTH_SHORT).show(); return }
    ui.showGlassList("Выберите игру", g.map { it.second }) { w ->
        val p = g[w].first
        ui.setPackageText(p)
        prefs.setLastPackage(p)
        if (SystemReader.isReady()) async { info.compilePackage(p) }
    }
}

fun MainActivity.buildMain() {
    currentScreen = "main"
    try {
        uiBuilt = true; busy = false
        ui.setThemeIndexBeforeBuild(prefs.getThemeIndex())
        setContentView(ui.build())
    } catch (e: Throwable) {
        Log.e("TurboBoost", "buildMain", e)
        uiBuilt = false
        return
    }

    ui.setShizukuBanner(SystemReader.isReady(), ShizukuHelper.isAvailable())
    ui.onConnectShizuku = {
        if (ShizukuHelper.isAvailable()) ShizukuHelper.requestPermission()
        else openShizuku()
    }
    ui.onRecheckShizuku = { syncShizukuState(autoRequest = true) }

    ui.setHz(info.clampHz(prefs.getTargetHz()))
    val sl = prefs.getSenseLevel(); if (sl >= 0 || sl == -1) ui.setSenseLevel(sl)
    bg { val savedBg = loadBgFromInternal(); if (savedBg != null) main.post { if (!destroyed && uiBuilt) ui.setBackgroundBitmap(savedBg) } }

    ui.onSettingsClick = { openSettings() }
    ui.onSenseFinder = { openSenseFinder() }
    ui.onSenseCustom = { openSenseCustom() }
    ui.onPingTest = { ui.setStatus("Проверяю пинг..."); async { info.pingTest() } }
    ui.onShowLauncher = { openLauncher() }
    ui.onShowProfile = { openProfile() }

    val ap = prefs.getActiveProfilePkg()
    ui.setPackageText(if (ap.isNotBlank()) ap else prefs.getLastPackage())
    ui.onPackageChanged = { prefs.setLastPackage(it) }
    ui.setMode(prefs.getPerfMode())

    ui.setBgLimitState(prefs.isBackgroundLimit())
    ui.setStatus(if (SystemReader.isReady()) "Shizuku подключён ✓" else "Готов · подключи Shizuku")
    ui.onGameSpace = { if (info.openGameSpace() == "Не найден") Toast.makeText(this, "Игровой режим не найден", Toast.LENGTH_LONG).show() }

    // Мыльная графика (Zayon style)
    ui.setBlurryLevel(prefs.getBlurryLevel())
    ui.setBlurryAngleState(prefs.isBlurryAngle())
    ui.onBlurrySelected = { lvl -> applyBlurryGraphics(lvl, restartGame = false) }
    ui.onBlurryApplyRestart = {
        val lvl = prefs.getBlurryLevel().let { if (it <= 0) 3 else it }
        applyBlurryGraphics(lvl, restartGame = true)
    }
    ui.onBlurryReset = { applyBlurryGraphics(0, restartGame = false) }
    ui.onBlurryAngleToggle = {
        val next = !prefs.isBlurryAngle()
        prefs.setBlurryAngle(next)
        ui.setBlurryAngleState(next)
        if (prefs.getBlurryLevel() > 0) applyBlurryGraphics(prefs.getBlurryLevel(), restartGame = false)
    }

    initEngines()

    ui.onDiagnostics = { diag() }
    ui.onModeSelected = { m ->
        prefs.setPerfMode(m)
        if (prefs.isActive() && SystemReader.isReady()) bg {
            val r = info.activateMaxPerformance(prefs.getTargetHz(), m, prefs.getLastPackage())
            main.post { if (!destroyed && uiBuilt) ui.setStatus(r) }
        }
    }
    ui.onHzSelected = { hz ->
        prefs.setTargetHz(hz); ui.setHz(hz)
        if (prefs.isActive() && SystemReader.isReady()) bg {
            val r = info.activateMaxPerformance(hz, prefs.getPerfMode(), prefs.getLastPackage())
            main.post { if (!destroyed && uiBuilt) ui.setStatus(r) }
        }
    }
    ui.onSenseSelected = {
        prefs.setSenseLevel(it)
        if (ready()) async { info.applySense(it) }
    }
    ui.onBgLimitToggle = {
        val e = !prefs.isBackgroundLimit(); prefs.setBackgroundLimit(e); ui.setBgLimitState(e)
        if (prefs.isActive() && SystemReader.isReady()) bg {
            val r = info.activateMaxPerformance(prefs.getTargetHz(), prefs.getPerfMode(), prefs.getLastPackage())
            main.post { if (!destroyed && uiBuilt) ui.setStatus(r) }
        }
    }
    ui.onShowGames = { bg { val g = info.listGames(); main.post { if (!destroyed && uiBuilt) games(g) } } }
    ui.onShowProfiles = { profiles() }
    ui.setStretchPreset(prefs.getStretchPreset())
    ui.onStretchPreset = { preset -> prefs.setStretchPreset(preset); ui.setStatus("Растяг: ${DisplayStretchEngine.presetName(preset)}") }
    ui.onLaunchStretch = { launchStretch() }
    ui.onResetCustomResolution = { manualResetRes() }
    ui.setCustomResolution(prefs.getCustomW(), prefs.getCustomH())
    ui.onApplyCustomResolution = { w, h ->
        if (ready()) {
            prefs.setCustomW(w); prefs.setCustomH(h)
            bg {
                val r = DisplayStretchEngine.applyResolution(this, w, h)
                main.post { if (uiBuilt && !destroyed) ui.setStatus(r) }
            }
        }
    }
    ui.onToggle = { if (!busy) toggle() }

    ui.setActive(prefs.isActive())
    if (prefs.isActive()) alive(true)
    if (prefs.isOverlayEnabled() && hasOverlayPermission() && !isServiceRunning(MonitorOverlayService::class.java)) try { startService(Intent(this, MonitorOverlayService::class.java)) } catch (_: Throwable) {}
    if (prefs.isGameOverlay() && hasOverlayPermission() && !isServiceRunning(GameOverlayService::class.java)) try { startService(Intent(this, GameOverlayService::class.java)) } catch (_: Throwable) {}
    refresh(); loop()
}

fun MainActivity.initEngines() {
    val keys = listOf("fps", "gpu", "internet", "launch", "ram", "touch", "ui")
    val enabled = listOf(prefs.isFpsEngine(), prefs.isGpuEngine(), prefs.isInternetEngine(), prefs.isLaunchEngine(), prefs.isRamEngine(), prefs.isTouchEngine(), prefs.isUiEngine())
    for (i in keys.indices) {
        val key = keys[i]; val isOn = enabled[i]; val score = prefs.getEngineScore(key)
        ui.setEngineState(key, isOn, score)
        if (isOn && score.isBlank() && SystemReader.isReady()) applyEngine(key)
    }
    ui.onEngineToggle = { key -> handleEngineToggle(key) }
}

fun MainActivity.handleEngineToggle(key: String) {
    if (!ready()) {
        val cur = when (key) { "fps" -> prefs.isFpsEngine(); "gpu" -> prefs.isGpuEngine(); "internet" -> prefs.isInternetEngine(); "launch" -> prefs.isLaunchEngine(); "ram" -> prefs.isRamEngine(); "touch" -> prefs.isTouchEngine(); "ui" -> prefs.isUiEngine(); else -> false }
        ui.setEngineState(key, cur, prefs.getEngineScore(key))
        return
    }
    val isCurrentlyOn = when (key) { "fps" -> prefs.isFpsEngine(); "gpu" -> prefs.isGpuEngine(); "internet" -> prefs.isInternetEngine(); "launch" -> prefs.isLaunchEngine(); "ram" -> prefs.isRamEngine(); "touch" -> prefs.isTouchEngine(); "ui" -> prefs.isUiEngine(); else -> false }
    if (isCurrentlyOn) restoreEngine(key) else applyEngine(key)
}

fun MainActivity.applyEngine(key: String) {
    ui.setEngineScoreLoading(key)
    bg {
        val result = try {
            when (key) {
                "fps" -> FpsEngine.apply(); "gpu" -> GpuEngine.apply(); "internet" -> InternetEngine.apply()
                "launch" -> LaunchEngine.apply(prefs.getLastPackage()); "ram" -> RamEngine.apply()
                "touch" -> TouchEngine.apply(); "ui" -> UiEngine.apply(); else -> EngineResult(0, 0)
            }
        } catch (_: Throwable) { EngineResult(0, 0) }
        main.post {
            if (!uiBuilt || destroyed) return@post
            when (key) { "fps" -> prefs.setFpsEngine(true); "gpu" -> prefs.setGpuEngine(true); "internet" -> prefs.setInternetEngine(true); "launch" -> prefs.setLaunchEngine(true); "ram" -> prefs.setRamEngine(true); "touch" -> prefs.setTouchEngine(true); "ui" -> prefs.setUiEngine(true) }
            prefs.setEngineScore(key, result.score)
            ui.setEngineState(key, true, result.score)
            ui.setStatus("Модуль $key: ${result.score}")
            val engineName = when (key) { "fps" -> "ZNAK FPS"; "gpu" -> "ZNAK GPU"; "internet" -> "ZNAK INTERNET"; "launch" -> "ZNAK LAUNCH"; "ram" -> "ZNAK RAM"; "touch" -> "ZNAK TOUCH"; "ui" -> "ZNAK UI"; else -> "TurboBoost" }
            val msg = if (key == "launch") "${result.score} functions applied. ART & Standby optimized." else "${result.score} functions applied."
            ShellNotify.send(engineName, msg)
        }
    }
}

fun MainActivity.restoreEngine(key: String) {
    bg {
        try { when (key) { "fps" -> FpsEngine.restore(); "gpu" -> GpuEngine.restore(); "internet" -> InternetEngine.restore(); "launch" -> LaunchEngine.restore(); "ram" -> RamEngine.restore(); "touch" -> TouchEngine.restore(); "ui" -> UiEngine.restore() } } catch (_: Throwable) {}
        main.post {
            if (!uiBuilt || destroyed) return@post
            when (key) { "fps" -> prefs.setFpsEngine(false); "gpu" -> prefs.setGpuEngine(false); "internet" -> prefs.setInternetEngine(false); "launch" -> prefs.setLaunchEngine(false); "ram" -> prefs.setRamEngine(false); "touch" -> prefs.setTouchEngine(false); "ui" -> prefs.setUiEngine(false) }
            prefs.setEngineScore(key, "")
            ui.setEngineState(key, false, "")
            ui.setStatus("Модуль $key: отключен")
            val engineName = when (key) { "fps" -> "ZNAK FPS"; "gpu" -> "ZNAK GPU"; "internet" -> "ZNAK INTERNET"; "launch" -> "ZNAK LAUNCH"; "ram" -> "ZNAK RAM"; "touch" -> "ZNAK TOUCH"; "ui" -> "ZNAK UI"; else -> "TurboBoost" }
            ShellNotify.send(engineName, "Settings restored successfully.")
        }
    }
}

fun MainActivity.diag() {
    bg {
        val a = prefs.isActive()
        val caps = DeviceCompatMatrix.probe(this)
        val mode = when {
            SystemReader.service != null -> "Shizuku (UserService)"
            SystemReader.directMode && ShizukuHelper.hasPermission() -> "Shizuku (Direct)"
            else -> "Не подключён"
        }
        val t = "Режим: $mode\nГотов: ${if (SystemReader.isReady()) "✓" else "✗"}\nOEM: ${caps.oem.title}\nТип: ${if (caps.isTablet) "Планшет" else "Смартфон"} (${String.format(java.util.Locale.US, "%.1f", caps.diagonalInches)}″)\nAndroid API: ${caps.sdk}\nGame API / Overlay: ${if (caps.hasCmdGame || caps.hasDeviceConfig) "есть" else "ограничен"}\nANGLE Vulkan: ${if (caps.hasAngleSupport) "есть" else "нет"}\nОптимизация: ${if (a) "вкл" else "выкл"}\nМыльная графика: ${BlurryGraphicsEngine.levelName(prefs.getBlurryLevel())}${if (prefs.getBlurryPkg().isNotBlank()) " (${prefs.getBlurryPkg()})" else ""}\nТема: ${ThemePalette.get(prefs.getThemeIndex()).name}\nЧип: ${info.chipName()}\nGPU: ${info.gpuName()}\nКласс: ${info.tierName()}\nПоддержка Hz: ${info.supportedHz().joinToString("/")}\nТемпература: ${"%.0f".format(info.cpuTemp())}°C\nБатарея: ${info.batteryLevel()}%${if (info.isCharging()) " ⚡" else ""}\n\nZNAK Engine Scores:\nFPS: ${prefs.getEngineScore("fps").ifBlank { "—" }}\nGPU: ${prefs.getEngineScore("gpu").ifBlank { "—" }}\nInternet: ${prefs.getEngineScore("internet").ifBlank { "—" }}\nLaunch: ${prefs.getEngineScore("launch").ifBlank { "—" }}\nRAM: ${prefs.getEngineScore("ram").ifBlank { "—" }}\nTouch: ${prefs.getEngineScore("touch").ifBlank { "—" }}\nUI: ${prefs.getEngineScore("ui").ifBlank { "—" }}"
        main.post { if (!isFinishing && !destroyed) try { AlertDialog.Builder(this).setTitle("Диагностика").setMessage(t).setPositiveButton("ОК", null).show() } catch (_: Throwable) {} }
    }
}

fun MainActivity.profiles() {
    val p = prefs.getLastPackage()
    if (p.isBlank()) { Toast.makeText(this, "Сначала выберите игру", Toast.LENGTH_SHORT).show(); return }
    val ps = prefs.getProfiles(); val items = mutableListOf("Сохранить профиль для текущей игры")
    if (ps.isNotEmpty()) { items.add("Удалить профиль текущей игры"); items.add("── Профили ──"); items.addAll(ps.map { it.pkg }) }
    ui.showGlassList("Профили", items) { w ->
        val c = items[w]
        when {
            c.startsWith("Сохранить") -> { prefs.saveProfile(GameProfile(p, prefs.getPerfMode(), prefs.getSenseLevel(), 0, false, prefs.getTargetHz(), false, prefs.isBackgroundLimit())); Toast.makeText(this, "Сохранён", Toast.LENGTH_SHORT).show() }
            c.startsWith("Удалить") -> { prefs.deleteProfile(p); Toast.makeText(this, "Удалён", Toast.LENGTH_SHORT).show() }
            c.startsWith("──") -> {}
            else -> ps.firstOrNull { it.pkg == c }?.let { applyProfile(it) }
        }
    }
}

fun MainActivity.applyProfile(p: GameProfile) {
    prefs.setPerfMode(p.mode); prefs.setSenseLevel(p.sense); prefs.setTargetHz(p.hz)
    prefs.setBackgroundLimit(p.bgLimit)
    prefs.setLastPackage(p.pkg); prefs.setActiveProfilePkg(p.pkg)
    ui.setMode(p.mode)
    if (p.sense >= 0) ui.setSenseLevel(p.sense)
    ui.setHz(info.clampHz(p.hz))
    ui.setBgLimitState(p.bgLimit)
    ui.setPackageText(p.pkg)
    if (SystemReader.isReady()) {
        bg {
            if (p.sense >= 0) info.applySense(p.sense) else info.applyCustomSense(prefs.getPointerSpeed(), prefs.getSenseTouchRate(), prefs.isTouchPredictionOff(), prefs.isTouchBlockingZero(), prefs.isMotionAggregationOff())
            if (prefs.isActive()) info.activateMaxPerformance(p.hz, p.mode, p.pkg)
        }
    }
}

fun MainActivity.toggle() {
    if (!ready() || busy) return
    busy = true
    val timeoutRunnable = Runnable { if (busy) { busy = false; if (uiBuilt && !destroyed) ui.setStatus("Готово (таймаут)") } }
    main.postDelayed(timeoutRunnable, 30000)
    if (!prefs.isActive() && info.batteryLevel() <= 10) { Toast.makeText(this, "Заряд ≤ 10%", Toast.LENGTH_SHORT).show(); busy = false; main.removeCallbacks(timeoutRunnable); return }
    val on = !prefs.isActive(); val p = prefs.getLastPackage(); val m = prefs.getPerfMode(); val hz = prefs.getTargetHz()
    if (on) {
        if (uiBuilt) ui.setStatus("Оптимизация...")
        bg {
            try {
                val r = info.activateMaxPerformance(hz, m, p)
                if (p.isNotBlank()) info.unlockGameFps(p, hz)
                info.runFstrim()
                if (prefs.isFeat("adv_auto_aot") && p.isNotBlank()) { try { info.compilePackageSpeedProfile(p) } catch (_: Throwable) {} }
                info.optimizePing()
                val senseLv = prefs.getSenseLevel()
                if (senseLv == -1) {
                    info.applyCustomSense(prefs.getPointerSpeed(), prefs.getSenseTouchRate(), prefs.isTouchPredictionOff(), prefs.isTouchBlockingZero(), prefs.isMotionAggregationOff())
                    info.applyAnimationScale(prefs.getAnimScale())
                    if (info.isGtGpuTunerSupported()) info.applyGtGpuTuner(prefs.isGtGpuTuner())
                } else if (senseLv >= 0) info.applySense(senseLv)
                if (info.isXiaomi()) info.restrictPowerKeeper()
                info.cleanupDozeWhitelist(); info.restrictGms()
                if (prefs.getBlurryLevel() > 0 && p.isNotBlank()) {
                    BlurryGraphicsEngine.apply(this, p, prefs.getBlurryLevel(), hz, prefs.isBlurryAngle(), restartGame = false)
                }
                OpLog.log("Турбо: включено (пакет: ${if (p.isBlank()) "—" else p})")
                main.removeCallbacks(timeoutRunnable)
                main.post { busy = false; prefs.setActive(true); alive(true); if (uiBuilt && !destroyed) { ui.setActive(true); ui.setStatus(r); refresh() } }
            } catch (e: Throwable) { main.removeCallbacks(timeoutRunnable); main.post { busy = false; if (uiBuilt && !destroyed) ui.setStatus("Ошибка: ${e.message ?: "неизвестно"}") } }
        }
    } else {
        if (uiBuilt) ui.setStatus("Отключение...")
        bg {
            try {
                val r = info.revertAll(p, prefs)
                OpLog.log("Турбо: выключено")
                main.removeCallbacks(timeoutRunnable)
                main.post { busy = false; alive(false); if (uiBuilt && !destroyed) { ui.setActive(false); ui.setBlurryLevel(0); ui.setStatus(r); refresh() } }
            } catch (e: Throwable) { main.removeCallbacks(timeoutRunnable); main.post { busy = false; if (uiBuilt && !destroyed) ui.setStatus("Ошибка: ${e.message ?: "неизвестно"}") } }
        }
    }
}

fun MainActivity.alive(start: Boolean) {
    try { val i = Intent(this, KeepAliveService::class.java); if (start) { if (Build.VERSION.SDK_INT >= 26) ContextCompat.startForegroundService(this, i) else startService(i) } else stopService(i) } catch (e: Throwable) { Log.e("TurboBoost", "alive($start)", e) }
}

fun MainActivity.loop() {
    if (loopStarted) return
    loopStarted = true
    main.postDelayed(object : Runnable { override fun run() { if (destroyed) return; try { if (uiBuilt) refresh() } catch (e: Throwable) { Log.e("TurboBoost", "refresh", e) }; main.postDelayed(this, 3000) } }, 300)
}

fun MainActivity.refresh() {
    if (!uiBuilt) return
    val now = System.currentTimeMillis(); val slow = now - lastSlow >= 15000L; if (slow) lastSlow = now
    bg {
        try {
            val bat = info.batteryLevel(); val temp = info.cpuTemp(); val active = prefs.isActive()
            if (slow) {
                main.post { try { if (uiBuilt && !destroyed) ui.setAppliedState(active, active) } catch (e: Throwable) { Log.e("TurboBoost", "slow ui", e) } }
            }
            main.post {
                try {
                    if (!uiBuilt || destroyed) return@post
                    if (temp > 75f) ui.setOverheat(true, false) else ui.setOverheat(false, false)
                    ui.setBatteryLowBlock(bat <= 10)
                    if (active && bat <= 10) {
                        busy = true
                        bg {
                            info.revertAll(prefs.getLastPackage(), prefs)
                            main.post {
                                if (!destroyed && uiBuilt) {
                                    ui.setActive(false); ui.setAppliedState(false, false)
                                    ui.setStatus("Автоотключение: батарея ≤ 10% — всё откачено")
                                }
                                busy = false; alive(false)
                            }
                        }
                    }
                } catch (e: Throwable) { Log.e("TurboBoost", "ui", e) }
            }
        } catch (e: Throwable) { Log.e("TurboBoost", "exec", e) }
    }
}
