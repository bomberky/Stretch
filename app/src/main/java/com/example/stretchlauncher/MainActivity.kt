package com.example.stretchlauncher

import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Matrix
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.IBinder
import android.view.Gravity
import android.view.InputEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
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
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        HiddenApiBypass.addHiddenApiExemptions("")
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
