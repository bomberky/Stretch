package com.example.stretchlauncher

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

const val GAME_PACKAGE = "com.grand.launcher"

const val VD_W = 1440
const val VD_H = 1080
const val VD_DPI = 420

class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var btn: Button
    private lateinit var kbPanel: LinearLayout
    private var virtualDisplay: VirtualDisplay? = null
    private var displayId = -1
    private var stretched = false
    private var gameLaunched = false
    private var errShown = false
    private var dmPatched = false
    private var ruLang = true
    private var page = 0
    private var shiftState = 0
    private var lastShiftTap = 0L
    private var lastNoField = 0L
    private var autoOpened = false
    private var batchHas = false
    private var lastCheck = 0L
    private var downTime = 0L
    private var downX = 0f
    private var downY = 0f
    private val pendingMove = AtomicReference<MotionEvent?>(null)
    private val moveQueued = AtomicBoolean(false)
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY)
            r.run()
        }
    }
    private val bg = Executors.newSingleThreadExecutor()
    private val kbx = Executors.newSingleThreadExecutor()
    private var vdW = VD_W
    private var vdH = VD_H
    private var vdDpi = VD_DPI
    private var kbAuto = true
    private val touchMatrix = Matrix()
    private val prefs by lazy { getSharedPreferences("cfg", MODE_PRIVATE) }
    private val ui = Handler(Looper.getMainLooper())

    private val ru = listOf("йцукенгшщзх", "фывапролджэ", "ячсмитьбю")
    private val en = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    private val cBg = Color.rgb(31, 32, 37)
    private val cKey = Color.rgb(58, 59, 64)
    private val cSpecial = Color.rgb(63, 68, 88)
    private val cPressed = Color.rgb(88, 90, 108)
    private val cText = Color.rgb(227, 228, 234)
    private val cHint = Color.rgb(190, 192, 200)
    private val cLock = Color.rgb(138, 180, 248)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HiddenApiBypass.addHiddenApiExemptions("")
        loadCfg()

        if (Build.VERSION.SDK_INT >= 28) {
            val attrs = window.attributes
            attrs.layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30)
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            else
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            window.attributes = attrs
        }

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surfaceView = SurfaceView(this)
        surfaceView.holder.setFixedSize(vdW, vdH)
        surfaceView.holder.addCallback(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(1, 1))

        btn = Button(this).apply {
            text = "Полный экран"
            alpha = 0.5f
            setOnClickListener { stretched = !stretched; applyMode() }
            setOnLongClickListener { showMenu(); true }
        }
        root.addView(btn, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))

        kbPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(cBg)
            setPadding(dp(36), dp(4), dp(36), 0)
            visibility = View.GONE
            isClickable = true
        }
        root.addView(kbPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        buildKeyboard()
        setContentView(root)

        KbService.onField = { runOnUiThread { showKb() } }

        surfaceView.setOnTouchListener { v, ev ->
            forwardTouch(v, ev)
            trackTap(ev)
            true
        }
        root.post { applyMode() }

        if (!Shizuku.pingBinder()) {
            toast("Запустите Shizuku (беспроводная отладка) и откройте приложение снова")
        } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(0)
        }
    }

    override fun onResume() {
        super.onResume()
        if (KbService.instance == null && Shizuku.pingBinder()) enableAccessibility()
    }

    private fun applyMode() {
        val root = surfaceView.parent as View
        val w = root.width
        val h = root.height
        if (w == 0 || h == 0) return
        val lp = surfaceView.layoutParams as FrameLayout.LayoutParams
        if (stretched) {
            lp.width = w; lp.height = h
        } else {
            lp.height = h
            lp.width = h * vdW / vdH
        }
        lp.gravity = Gravity.CENTER
        surfaceView.layoutParams = lp
        btn.text = if (stretched) "С полосами" else "Полный экран"
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val shizukuOk = Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        val vd: VirtualDisplay? = if (shizukuOk) {
            enableAccessibility()
            createDisplayShell(holder.surface)
        } else {
            val dm = getSystemService(DISPLAY_SERVICE) as DisplayManager
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                    (1 shl 6)
            toast("Нет доступа к Shizuku: запущен обычный режим")
            dm.createVirtualDisplay("StretchVD", vdW, vdH, vdDpi, holder.surface, flags)
        }
        virtualDisplay = vd
        displayId = vd?.display?.displayId ?: -1
        KbService.vdId = displayId
        if (!gameLaunched && displayId > 0) {
            gameLaunched = true
            if (supportsSecondary()) launchGame() else showUnsupported()
        }
    }

    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        virtualDisplay?.release()
        virtualDisplay = null
    }

    private fun createDisplayShell(surface: Surface): VirtualDisplay? {
        val errors = StringBuilder()
        try {
            if (!dmPatched) {
                val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
                val dmg = dmgClass.getMethod("getInstance").invoke(null)
                val f = dmgClass.getDeclaredField("mDm")
                f.isAccessible = true
                val stub = Class.forName("android.hardware.display.IDisplayManager\$Stub")
                val wrapped = ShizukuBinderWrapper(SystemServiceHelper.getSystemService("display"))
                f.set(dmg, stub.getMethod("asInterface", IBinder::class.java).invoke(null, wrapped))
                dmPatched = true
            }
            val ctor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            ctor.isAccessible = true
            val dm = ctor.newInstance(FakeContext(this)) as DisplayManager

            val base = 1 or 8 or (1 shl 6) or (1 shl 8)
            val decor = 1 shl 9
            val trusted = 1 shl 10
            val ownGroup = 1 shl 11
            val unlocked = 1 shl 12
            val ownFocus = 1 shl 14
            val deviceGroup = 1 shl 15
            val sets = listOf(
                base or trusted or ownGroup or unlocked or ownFocus or deviceGroup or decor,
                base or trusted or unlocked or ownFocus or decor,
                base or trusted or ownGroup or unlocked or ownFocus or deviceGroup,
                base or trusted or unlocked or ownFocus,
                base or trusted,
                base
            )
            for (flags in sets) {
                try {
                    val vd = dm.createVirtualDisplay(
                        "StretchVD", vdW, vdH, vdDpi, surface, flags)
                    if (vd != null) return vd
                } catch (e: Throwable) {
                    errors.append(e.cause?.message ?: e.message).append(" | ")
                }
            }
        } catch (e: Throwable) {
            errors.append(e.cause?.message ?: e.message)
        }
        toast("Не удалось создать дисплей: $errors")
        return null
    }

    // ---------- Клавиатура: вид ----------

    private class K(
        val label: String = "",
        val icon: Int = 0,
        val w: Float = 1f,
        val special: Boolean = false,
        val pill: Boolean = false,
        val hint: String = "",
        val spacer: Boolean = false,
        val tint: Int = 0,
        val repeat: Boolean = false,
        val onLong: (() -> Unit)? = null,
        val onClick: () -> Unit = {}
    )

    private fun keyBg(color: Int, radiusDp: Int): StateListDrawable {
        val normal = GradientDrawable()
        normal.setColor(color)
        normal.cornerRadius = dp(radiusDp).toFloat()
        val pressed = GradientDrawable()
        pressed.setColor(cPressed)
        pressed.cornerRadius = dp(radiusDp).toFloat()
        val sl = StateListDrawable()
        sl.addState(intArrayOf(android.R.attr.state_pressed), pressed)
        sl.addState(intArrayOf(), normal)
        return sl
    }

    private fun buildKey(k: K): View {
        val f = FrameLayout(this)
        val lp = LinearLayout.LayoutParams(0, dp(36), k.w)
        lp.setMargins(dp(2), dp(3), dp(2), dp(3))
        f.layoutParams = lp
        if (k.spacer) return f
        f.background = keyBg(if (k.special) cSpecial else cKey, if (k.pill) 18 else 7)

        if (k.icon != 0) {
            val iv = ImageView(this)
            iv.setImageResource(k.icon)
            if (k.tint != 0) iv.setColorFilter(k.tint)
            f.addView(iv, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        } else {
            val tv = TextView(this)
            tv.text = k.label
            tv.setTextColor(cText)
            tv.textSize = if (k.label.length > 2) 14f else 20f
            tv.gravity = Gravity.CENTER
            f.addView(tv, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT))
        }

        if (k.hint.isNotEmpty()) {
            val h = TextView(this)
            h.text = k.hint
            h.textSize = 10f
            h.setTextColor(cHint)
            val hlp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END)
            hlp.setMargins(0, dp(1), dp(5), 0)
            f.addView(h, hlp)
        }

        f.isClickable = true
        if (k.repeat) {
            val rep = object : Runnable {
                override fun run() {
                    k.onClick()
                    ui.postDelayed(this, 60)
                }
            }
            f.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        k.onClick()
                        ui.postDelayed(rep, 400)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        ui.removeCallbacks(rep)
                    }
                }
                true
            }
        } else {
            val state = booleanArrayOf(false)
            val longRun = Runnable {
                state[0] = true
                k.onLong?.invoke()
            }
            f.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        state[0] = false
                        if (k.onLong != null) ui.postDelayed(longRun, 350)
                    }
                    MotionEvent.ACTION_UP -> {
                        v.isPressed = false
                        ui.removeCallbacks(longRun)
                        val inside = e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height
                        if (!state[0] && inside) k.onClick()
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        v.isPressed = false
                        ui.removeCallbacks(longRun)
                    }
                }
                true
            }
        }
        return f
    }

    private fun rowOf(vararg ks: K) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        ks.forEach { row.addView(buildKey(it)) }
        kbPanel.addView(row, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun symKeys(s: String): Array<K> =
        s.map { c -> K(label = c.toString(), onClick = { typeChar(c.toString()) }) }.toTypedArray()

    private fun cs(s: String) = if (shiftState > 0) s.uppercase() else s

    private fun letterKey(c: String, hint: String, w: Float): K {
        val extra = if (ruLang) mapOf("е" to "ё", "ь" to "ъ")[c] else null
        return K(
            label = cs(c),
            w = w,
            hint = hint,
            onLong = {
                val x = extra ?: hint
                if (x.isNotEmpty()) typeChar(cs(x))
            },
            onClick = {
                typeChar(cs(c))
                if (shiftState == 1) {
                    shiftState = 0
                    buildKeyboard()
                }
            }
        )
    }

    private fun backspaceKey() = K(
        icon = R.drawable.ic_backspace,
        w = 1.5f,
        special = true,
        repeat = true,
        onClick = { doBackspace() }
    )

    private fun enterKey() = K(
        icon = R.drawable.ic_enter,
        w = 1.5f,
        special = true,
        pill = true,
        onClick = { doEnter() }
    )

    private fun spaceLabel() = if (ruLang) "Русский" else "QWERTY"

    private fun buildKeyboard() {
        kbPanel.removeAllViews()
        when (page) {
            0 -> buildLetters()
            1 -> buildSym1()
            else -> buildSym2()
        }
        buildBottomBar()
    }

    private fun buildLetters() {
        val rows = if (ruLang) ru else en
        val digits = "1234567890"

        rowOf(*rows[0].mapIndexed { i, c ->
            letterKey(c.toString(), if (i < 10) digits[i].toString() else "", 1f)
        }.toTypedArray())

        if (ruLang) {
            rowOf(*rows[1].map { letterKey(it.toString(), "", 1f) }.toTypedArray())
        } else {
            val list = mutableListOf(K(spacer = true, w = 0.5f))
            rows[1].forEach { list.add(letterKey(it.toString(), "", 1f)) }
            list.add(K(spacer = true, w = 0.5f))
            rowOf(*list.toTypedArray())
        }

        val sw = if (ruLang) 1.2f else 1.5f
        val lw = if (ruLang) 0.95f else 1f
        val third = mutableListOf<K>()
        third.add(K(
            icon = if (shiftState == 0) R.drawable.ic_shift else R.drawable.ic_shift_filled,
            w = sw,
            special = true,
            tint = if (shiftState == 2) cLock else 0,
            onClick = {
                val now = SystemClock.uptimeMillis()
                shiftState = if (shiftState == 2) 0
                else if (shiftState == 1 && now - lastShiftTap < 400) 2
                else if (shiftState == 1) 0
                else 1
                lastShiftTap = now
                buildKeyboard()
            }
        ))
        rows[2].forEach { third.add(letterKey(it.toString(), "", lw)) }
        third.add(K(
            icon = R.drawable.ic_backspace,
            w = sw,
            special = true,
            repeat = true,
            onClick = { doBackspace() }
        ))
        rowOf(*third.toTypedArray())

        rowOf(
            K(label = "?123", w = 1.5f, special = true, pill = true,
                onClick = { page = 1; buildKeyboard() }),
            K(label = ",", special = true, onClick = { typeChar(",") }),
            K(icon = R.drawable.ic_globe,
                onClick = { ruLang = !ruLang; shiftState = 0; buildKeyboard() }),
            K(label = spaceLabel(), w = 4.2f, onClick = { typeChar(" ") }),
            K(label = ".", special = true, onClick = { typeChar(".") }),
            enterKey()
        )
    }

    private fun symBottomRow() {
        rowOf(
            K(label = "ABC", w = 1.5f, special = true, pill = true,
                onClick = { page = 0; buildKeyboard() }),
            K(label = ",", special = true, onClick = { typeChar(",") }),
            K(label = spaceLabel(), w = 5.2f, onClick = { typeChar(" ") }),
            K(label = ".", special = true, onClick = { typeChar(".") }),
            enterKey()
        )
    }

    private fun buildSym1() {
        rowOf(*symKeys("1234567890"))
        rowOf(*symKeys("@#\$_&-+()/"))
        rowOf(
            K(label = "=\\<", w = 1.5f, special = true,
                onClick = { page = 2; buildKeyboard() }),
            *symKeys("*\"':;!?"),
            backspaceKey()
        )
        symBottomRow()
    }

    private fun buildSym2() {
        rowOf(*symKeys("~`|•√π÷×<>"))
        rowOf(*symKeys("£¢€¥^°={}\\"))
        rowOf(
            K(label = "?123", w = 1.5f, special = true,
                onClick = { page = 1; buildKeyboard() }),
            *symKeys("%©®™✓[]"),
            backspaceKey()
        )
        symBottomRow()
    }

    private fun buildBottomBar() {
        val bar = FrameLayout(this)
        val chev = ImageView(this)
        chev.setImageResource(R.drawable.ic_chevron)
        chev.setPadding(dp(6), dp(4), dp(6), dp(4))
        chev.setOnClickListener { hideKb() }
        bar.addView(chev, FrameLayout.LayoutParams(
            dp(40), dp(28), Gravity.START or Gravity.CENTER_VERTICAL))

        val gl = ImageView(this)
        gl.setImageResource(R.drawable.ic_globe)
        gl.setPadding(dp(6), dp(4), dp(6), dp(4))
        gl.setOnClickListener {
            ruLang = !ruLang
            shiftState = 0
            page = 0
            buildKeyboard()
        }
        bar.addView(gl, FrameLayout.LayoutParams(
            dp(40), dp(28), Gravity.END or Gravity.CENTER_VERTICAL))

        kbPanel.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(28)))
    }

    // ---------- Автооткрытие ----------

    private fun showKb() {
        kbPanel.visibility = View.VISIBLE
        autoOpened = true
    }

    private fun hideKb() {
        kbPanel.visibility = View.GONE
        autoOpened = false
    }

    private fun trackTap(ev: MotionEvent) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTime = ev.eventTime
                downX = ev.x
                downY = ev.y
            }
            MotionEvent.ACTION_UP -> {
                val dist = Math.hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble())
                val now = SystemClock.uptimeMillis()
                if (ev.eventTime - downTime < 350 && dist < dp(30) && now - lastCheck > 1500) {
                    lastCheck = now
                    scheduleChecks()
                }
            }
        }
    }

    private fun scheduleChecks() {
        if (!kbAuto) return
        batchHas = false
        ui.postDelayed({ tapCheck(false) }, 350)
        ui.postDelayed({ tapCheck(true) }, 1000)
    }

    private fun tapCheck(last: Boolean) {
        bg.execute {
            val has = try {
                KbService.instance?.hasInputFocus() ?: false
            } catch (e: Throwable) {
                false
            }
            runOnUiThread {
                if (has) {
                    batchHas = true
                    if (kbPanel.visibility != View.VISIBLE) showKb()
                }
                if (last && !batchHas && autoOpened) hideKb()
            }
        }
    }

    private fun loadCfg() {
        when (prefs.getInt("q", 0)) {
            1 -> { vdW = 1280; vdH = 960 }
            2 -> { vdW = 1080; vdH = 810 }
            3 -> { vdW = 960; vdH = 720 }
            else -> { vdW = VD_W; vdH = VD_H }
        }
        vdDpi = VD_DPI * vdH / VD_H
        kbAuto = prefs.getBoolean("kbauto", true)
    }

    private val qNames = arrayOf(
        "Высокое 1440×1080 (как сейчас)",
        "Баланс 1280×960",
        "Быстро 1080×810",
        "Очень быстро 960×720"
    )

    private fun showMenu() {
        val cur = prefs.getInt("q", 0)
        val items = arrayOf(
            "Качество: " + qNames[cur].substringBefore(' '),
            "Умная клавиатура: " + (if (kbAuto) "ВКЛ" else "ВЫКЛ"),
            "Диагностика"
        )
        AlertDialog.Builder(this)
            .setTitle("Настройки")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pickQuality(cur)
                    1 -> toggleKbAuto()
                    2 -> showDiag()
                }
            }
            .show()
    }

    private fun pickQuality(cur: Int) {
        AlertDialog.Builder(this)
            .setTitle("Качество картинки")
            .setSingleChoiceItems(qNames, cur) { d, which ->
                prefs.edit().putInt("q", which).apply()
                d.dismiss()
                toast("Применится после перезапуска: закройте лаунчер полностью и откройте снова")
            }
            .show()
    }

    private fun toggleKbAuto() {
        kbAuto = !kbAuto
        prefs.edit().putBoolean("kbauto", kbAuto).apply()
        toast(if (kbAuto) "Умная клавиатура включена. Перезапустите лаунчер"
        else "Умная клавиатура выключена. Перезапустите лаунчер")
        if (!kbAuto) disableAccessibility()
    }

    private fun disableAccessibility() {
        if (!Shizuku.pingBinder()) return
        bg.execute {
            try {
                val me = "$packageName/${KbService::class.java.name}"
                val p1 = shellProcess("settings get secure enabled_accessibility_services")
                val cur = p1.inputStream.bufferedReader().readText().trim()
                p1.waitFor()
                val others = cur.split(":").filter { it.isNotEmpty() && it != "null" && it != me }
                if (others.isEmpty()) {
                    shellProcess("settings delete secure enabled_accessibility_services").waitFor()
                } else {
                    shellProcess("settings put secure enabled_accessibility_services " +
                            others.joinToString(":")).waitFor()
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun supportsSecondary(): Boolean =
        packageManager.hasSystemFeature("android.software.activities_on_secondary_displays")

    private fun deviceInfo(): String {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        return "Android ${Build.VERSION.RELEASE} (sdk ${Build.VERSION.SDK_INT}), " +
                "${Build.MANUFACTURER} ${Build.MODEL}\n" +
                "Приложения на втором экране: ${if (supportsSecondary()) "да" else "НЕТ"}\n" +
                "Слабое устройство (Go): ${if (am.isLowRamDevice) "да" else "нет"}"
    }

    private fun showUnsupported() {
        val info = deviceInfo()
        runOnUiThread {
            AlertDialog.Builder(this)
                .setTitle("Телефон не поддерживает растяжку")
                .setMessage("Система этого телефона не умеет запускать приложения на втором экране, " +
                        "поэтому игра откроется обычным способом, без растяжки.\n\n$info")
                .setPositiveButton("Закрыть", null)
                .setNegativeButton("Всё равно запустить") { _, _ -> launchGame() }
                .show()
        }
    }

    private fun shellOut(cmd: String): String {
        return try {
            val p = shellProcess(cmd)
            val t = p.inputStream.bufferedReader().readLines()
                .take(14).joinToString("\n") { it.trim() }
            p.waitFor()
            t
        } catch (e: Throwable) {
            "shell: ${e.cause ?: e}"
        }
    }

    private fun showDiag() {
        bg.execute {
            val sb = StringBuilder()
            sb.append("displayId=").append(displayId).append('\n')
            sb.append(deviceInfo()).append('\n')
            sb.append("enabled=").append(
                shellOut("settings get secure enabled_accessibility_services")).append('\n')
            sb.append(shellOut(
                "dumpsys input_method | grep -E 'mCurFocusedWindow|mInputShown|mCurTokenDisplayId|mShowRequested'"
            )).append('\n')
            sb.append(shellOut(
                "dumpsys window | grep -E 'topFocusedDisplayId|mFocusedApp'"
            )).append('\n')
            val s = KbService.instance
            if (s == null) sb.append("service: НЕ подключена\n") else sb.append(s.dump())
            val text = sb.toString()
            runOnUiThread {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("diag", text))
                val tv = TextView(this)
                tv.text = text
                tv.textSize = 11f
                tv.setPadding(32, 32, 32, 32)
                tv.setTextIsSelectable(true)
                val sv = ScrollView(this)
                sv.addView(tv)
                AlertDialog.Builder(this)
                    .setTitle("Диагностика (скопировано)")
                    .setView(sv)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    // ---------- Ввод ----------

    private fun noField() {
        val now = System.currentTimeMillis()
        if (now - lastNoField < 3000) return
        lastNoField = now
        val msg = if (KbService.instance == null)
            "Служба ввода не запущена. Зажмите «Полный экран» для диагностики"
        else
            "Поле ввода в игре не найдено. Зажмите «Полный экран» для диагностики"
        runOnUiThread { toast(msg) }
    }

    private fun typeChar(ch: String) {
        kbx.execute {
            val ok = KbService.instance?.typeText(ch) ?: false
            if (!ok && !injectChar(ch)) noField()
        }
    }

    private fun injectChar(ch: String): Boolean {
        return try {
            val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            val evs = kcm.getEvents(ch.toCharArray())
            if (evs == null) {
                false
            } else {
                evs.forEach { inject(it) }
                true
            }
        } catch (e: Throwable) {
            false
        }
    }

    private fun doBackspace() {
        kbx.execute {
            val ok = KbService.instance?.backspace() ?: false
            if (!ok) {
                try { sendKey(KeyEvent.KEYCODE_DEL) } catch (e: Throwable) { noField() }
            }
        }
    }

    private fun doEnter() {
        kbx.execute {
            val ok = KbService.instance?.enter() ?: false
            if (!ok) {
                try { sendKey(KeyEvent.KEYCODE_ENTER) } catch (e: Throwable) { noField() }
            }
            runOnUiThread { hideKb() }
        }
    }

    private fun sendKey(code: Int) {
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val now = SystemClock.uptimeMillis()
            inject(KeyEvent(now, now, action, code, 0))
        }
    }

    // ---------- Система ----------

    private fun shellProcess(cmd: String): Process {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        return m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
    }

    private fun enableAccessibility() {
        if (!kbAuto) return
        if (!Shizuku.pingBinder()) return
        bg.execute {
            try {
                if (KbService.instance != null) return@execute
                val me = "$packageName/${KbService::class.java.name}"
                val p1 = shellProcess("settings get secure enabled_accessibility_services")
                val cur = p1.inputStream.bufferedReader().readText().trim()
                p1.waitFor()
                val others = cur.split(":").filter { it.isNotEmpty() && it != "null" && it != me }
                if (others.isEmpty()) {
                    shellProcess("settings delete secure enabled_accessibility_services").waitFor()
                } else {
                    shellProcess("settings put secure enabled_accessibility_services " +
                            others.joinToString(":")).waitFor()
                }
                Thread.sleep(400)
                val all = (others + me).joinToString(":")
                shellProcess("settings put secure enabled_accessibility_services $all").waitFor()
                shellProcess("settings put secure accessibility_enabled 1").waitFor()
            } catch (e: Throwable) {
                runOnUiThread { toast("Не удалось включить службу: ${e.cause ?: e}") }
            }
        }
    }

    private fun launchGame() {
        val comp = packageManager.getLaunchIntentForPackage(GAME_PACKAGE)
            ?.component?.flattenToShortString()
        if (comp == null) {
            toast("Игра $GAME_PACKAGE не найдена. Проверьте GAME_PACKAGE")
            return
        }
        io.execute {
            try {
                shellProcess("am force-stop $GAME_PACKAGE").waitFor()
                Thread.sleep(700)
                val p = shellProcess("am start --display $displayId -n $comp 2>&1")
                val out = p.inputStream.bufferedReader().readText().trim()
                p.waitFor()
                if (out.contains("Error", ignoreCase = true) ||
                    out.contains("Exception", ignoreCase = true)) {
                    runOnUiThread { toast("Игра не запустилась на дисплее: ${out.take(160)}") }
                }
            } catch (e: Throwable) {
                runOnUiThread { toast("Не удалось запустить игру: ${e.message}") }
            }
        }
    }

    private val inputManager: Any by lazy {
        val binder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService("input"))
        val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
        stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
    }

    private val setDisplayM by lazy {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    private val injectM by lazy {
        inputManager.javaClass.getMethod(
            "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    }

    private fun inject(ev: InputEvent) {
        setDisplayM.invoke(ev, displayId)
        injectM.invoke(inputManager, ev, 0)
    }

    private fun sendTouch(ev: MotionEvent) {
        try {
            inject(ev)
        } catch (e: Throwable) {
            if (!errShown) {
                errShown = true
                runOnUiThread { toast("Ошибка касаний: ${e.cause ?: e}") }
            }
        } finally {
            ev.recycle()
        }
    }

    private fun drainMove() {
        val m = pendingMove.getAndSet(null) ?: return
        sendTouch(m)
    }

    private fun forwardTouch(v: View, ev: MotionEvent) {
        if (displayId <= 0 || v.width == 0) return
        touchMatrix.setScale(vdW.toFloat() / v.width, vdH.toFloat() / v.height)
        val copy = MotionEvent.obtain(ev)
        copy.transform(touchMatrix)
        if (ev.actionMasked == MotionEvent.ACTION_MOVE) {
            pendingMove.getAndSet(copy)?.recycle()
            if (moveQueued.compareAndSet(false, true)) {
                io.execute {
                    moveQueued.set(false)
                    drainMove()
                }
            }
        } else {
            io.execute {
                drainMove()
                sendTouch(copy)
            }
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        KbService.onField = null
        ui.removeCallbacksAndMessages(null)
        virtualDisplay?.release()
        io.shutdown()
        bg.shutdown()
        kbx.shutdown()
        super.onDestroy()
    }
}
