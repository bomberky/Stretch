package com.example.stretchlauncher

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Matrix
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.view.Gravity
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.util.concurrent.Executors

const val GAME_PACKAGE = "com.grand.launcher"

const val VD_W = 1440
const val VD_H = 1080
const val VD_DPI = 420
class MainActivity : AppCompatActivity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var btn: Button
    private var virtualDisplay: VirtualDisplay? = null
    private var displayId = -1
    private var stretched = false
    private var gameLaunched = false
    private var errShown = false
    private var dmPatched = false
    private var imeLocal = true
    private val io = Executors.newSingleThreadExecutor()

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
        }
        root.addView(btn, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))

        val kb = Button(this).apply {
            text = "Клавиатура"
            alpha = 0.5f
            setOnClickListener {
                imeLocal = !imeLocal
                setImePolicy(if (imeLocal) 0 else 1)
                toast(if (imeLocal) "Клавиатура: внутри игры" else "Клавиатура: поверх экрана")
            }
        }
        root.addView(kb, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))

        val inp = Button(this).apply {
            text = "Ввод"
            alpha = 0.5f
            setOnClickListener { showTextDialog() }
        }
        root.addView(inp, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        setContentView(root)

        surfaceView.setOnTouchListener { v, ev -> forwardTouch(v, ev); true }
        root.post { applyMode() }

        if (!Shizuku.pingBinder()) {
            toast("Запустите Shizuku (беспроводная отладка) и откройте приложение снова")
        } else if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(0)
        }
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
        if (!gameLaunched && displayId > 0) {
            gameLaunched = true
            setImePolicy(0)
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
            val trusted = 1 shl 10
            val ownGroup = 1 shl 11
            val unlocked = 1 shl 12
            val ownFocus = 1 shl 14
            val deviceGroup = 1 shl 15
            val sets = listOf(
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
        private fun setImePolicy(policy: Int) {
        if (displayId <= 0) return
        io.execute {
            try {
                val binder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService("window"))
                val stub = Class.forName("android.view.IWindowManager\$Stub")
                val wm = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!
                Class.forName("android.view.IWindowManager")
                    .getMethod("setDisplayImePolicy",
                        Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                    .invoke(wm, displayId, policy)
            } catch (e: Throwable) {
                runOnUiThread { toast("Ошибка клавиатуры: ${e.cause ?: e}") }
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
                val m = Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java, Array<String>::class.java, String::class.java)
                m.isAccessible = true
                val p = m.invoke(null,
                    arrayOf("sh", "-c", "am start --display $displayId -n $comp"),
                    null, null) as Process
                p.waitFor()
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

    private fun inject(ev: InputEvent) {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
            .invoke(ev, displayId)
        inputManager.javaClass.getMethod(
            "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            .invoke(inputManager, ev, 0)
    }

    private fun forwardTouch(v: View, ev: MotionEvent) {
        if (displayId <= 0 || v.width == 0) return
        val matrix = Matrix().apply {
            setScale(VD_W.toFloat() / v.width, VD_H.toFloat() / v.height)
        }
        val copy = MotionEvent.obtain(ev)
        copy.transform(matrix)
        io.execute {
            try {
                inject(copy)
            } catch (e: Throwable) {
                if (!errShown) {
                    errShown = true
                    runOnUiThread { toast("Ошибка касаний: ${e.cause ?: e}") }
                }
            } finally {
                copy.recycle()
            }
        }
    }

    private fun showTextDialog() {
        val et = EditText(this)
        et.hint = "Текст для игры"
        et.setSingleLine()
        val dialog = AlertDialog.Builder(this)
            .setTitle("Ввод в игру")
            .setView(et)
            .setPositiveButton("Отправить + Enter") { _, _ -> sendText(et.text.toString(), true) }
            .setNeutralButton("Только вставить") { _, _ -> sendText(et.text.toString(), false) }
            .setNegativeButton("Отмена", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        et.requestFocus()
    }

    private fun sendText(text: String, enter: Boolean) {
        if (displayId <= 0 || text.isEmpty()) return
        val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("t", text))
        io.execute {
            try {
                Thread.sleep(200)
                sendKey(KeyEvent.KEYCODE_PASTE)
                if (enter) {
                    Thread.sleep(150)
                    sendKey(KeyEvent.KEYCODE_ENTER)
                }
            } catch (e: Throwable) {
                runOnUiThread { toast("Ошибка ввода: ${e.cause ?: e}") }
            }
        }
    }

    private fun sendKey(code: Int) {
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val now = SystemClock.uptimeMillis()
            inject(KeyEvent(now, now, action, code, 0))
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        virtualDisplay?.release()
        io.shutdown()
        super.onDestroy()
    }
}
