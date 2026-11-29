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
import android.view.Gravity
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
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
    private var imePolicy = 0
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
                imePolicy = if (imePolicy == 0) 1 else 0
                setImePolicy(imePolicy)
                toast(if (imePolicy == 0) "Клавиатура: внутри игры" else "Клавиатура: поверх экрана")
            }
            setOnLongClickListener { dumpIme(); true }
        }
        root.addView(kb, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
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
            setImePolicy(imePolicy)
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

    private fun shellProcess(cmd: String): Process {
        val m = Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java, Array<String>::class.java, String::class.java)
        m.isAccessible = true
        return m.invoke(null, arrayOf("sh", "-c", cmd), null, null) as Process
    }

        private fun dumpIme() {
        io.execute {
            val text = try {
                val cmd = "dumpsys input_method | grep -E 'mCurFocusedWindow|mInputShown|mCurId|mShowRequested|mCurTokenDisplayId|mVisibleBound|mCurClient'; " +
                        "echo ---; dumpsys window displays | grep -iE 'imePolicy|mCurrentFocus|mFocusedApp|Display: mDisplayId'"
                val p = shellProcess(cmd)
                val lines = p.inputStream.bufferedReader().readLines()
                p.waitFor()
                "displayId=$displayId policy=$imePolicy\n" +
                        lines.take(60).joinToString("\n") { it.trim() }
            } catch (e: Throwable) {
                "Ошибка: ${e.cause ?: e}"
            }
            runOnUiThread {
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ime", text))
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
    private fun launchGame() {
        val comp = packageManager.getLaunchIntentForPackage(GAME_PACKAGE)
            ?.component?.flattenToShortString()
        if (comp == null) {
            toast("Игра $GAME_PACKAGE не найдена. Проверьте GAME_PACKAGE")
            return
        }
        io.execute {
            try {
                val p = shellProcess("am start --display $displayId -n $comp")
                p.waitFor()
                Thread.sleep(1500)
                setImePolicy(imePolicy)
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

    private fun forwardTouch(v: View, ev: MotionEvent) {
        if (displayId <= 0 || v.width == 0) return
        val matrix = Matrix().apply {
            setScale(VD_W.toFloat() / v.width, VD_H.toFloat() / v.height)
        }
        val copy = MotionEvent.obtain(ev)
        copy.transform(matrix)
        io.execute {
            try {
                MotionEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
                    .invoke(copy, displayId)
                inputManager.javaClass.getMethod(
                    "injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
                    .invoke(inputManager, copy, 0)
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

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onDestroy() {
        virtualDisplay?.release()
        io.shutdown()
        super.onDestroy()
    }
}
