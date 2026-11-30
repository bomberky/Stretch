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
        surfaceView.holder.setFixedSize(VD_W, VD_H)
        surfaceView.holder.addCallback(this)
        root.addView(surfaceView, FrameLayout.LayoutParams(1, 1))

        btn = Button(this).apply {
            text = "Полный экран"
            alpha = 0.5f
            setOnClickListener { stretched = !stretched; applyMode() }
            setOnLongClickListener { showDiag(); true }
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
            lp.width = h * VD_W / VD_H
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
            dm.createVirtualDisplay("StretchVD", VD_W, VD_H, VD_DPI, holder.surface, flags)
        }
        virtualDisplay = vd
        displayId = vd?.display?.displayId ?: -1
        KbService.vdId = displayId
        if (!gameLaunched && displayId > 0) {
            gameLaunched = true
            launchGame()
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
                        "StretchVD", VD_W, VD_H, VD_DPI, surface, flags)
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
            f.setOnClickListener { k.onClick() }
            val lg = k.onLong
            if (lg != null) f.setOnLongClickListener { lg(); true }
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
