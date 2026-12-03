package com.example.stretchlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import java.util.concurrent.atomic.AtomicBoolean

class KbService : AccessibilityService() {

    companion object {
        @Volatile var instance: KbService? = null
        @Volatile var onField: (() -> Unit)? = null
        @Volatile var vdId = -1
    }

    private val lock = Any()
    private var lastTrigger = 0L
    private var buffer: String? = null
    private var node: AccessibilityNodeInfo? = null
    private var lastTypeTime = 0L
    private var dirty = false
    private val flushQueued = AtomicBoolean(false)
    private var thread: HandlerThread? = null
    private var worker: Handler? = null
    private val flushRunnable = Runnable { flush() }

    override fun onServiceConnected() {
        instance = this
        val t = HandlerThread("kbflush")
        t.start()
        thread = t
        worker = Handler(t.looper)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        thread?.quit()
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.packageName?.toString() == packageName) return
        if (e.eventType != AccessibilityEvent.TYPE_VIEW_FOCUSED &&
            e.eventType != AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED) return
        val isEdit = e.className?.toString()?.contains("EditText") == true ||
                e.source?.isEditable == true
        if (!isEdit) return
        val now = System.currentTimeMillis()
        if (now - lastTrigger < 1000) return
        lastTrigger = now
        synchronized(lock) {
            buffer = null
            node = null
            dirty = false
        }
        onField?.invoke()
    }

    // ---------- Поиск поля ----------

    private fun vdWindows(): List<AccessibilityWindowInfo> {
        val out = ArrayList<AccessibilityWindowInfo>()
        if (Build.VERSION.SDK_INT < 30) return out
        val all = windowsOnAllDisplays
        for (i in 0 until all.size()) {
            val d = all.keyAt(i)
            if (d == 0) continue
            if (vdId > 0 && d != vdId) continue
            out.addAll(all.valueAt(i))
        }
        return out
    }

    private fun scan(n: AccessibilityNodeInfo?, depth: Int, cnt: IntArray): AccessibilityNodeInfo? {
        if (n == null || depth > 10 || cnt[0] > 150) return null
        cnt[0]++
        if (n.isEditable && n.isFocused) return n
        for (i in 0 until n.childCount) {
            val r = scan(n.getChild(i), depth + 1, cnt)
            if (r != null) return r
        }
        return null
    }

    private fun focusedField(): AccessibilityNodeInfo? {
        for (w in vdWindows()) {
            val root = w.root ?: continue
            val n = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (n != null) return n
            val s = scan(root, 0, intArrayOf(0))
            if (s != null) return s
        }
        return null
    }

    fun hasInputFocus(): Boolean {
        val n = focusedField() ?: return false
        return n.isEditable || n.className?.toString()?.contains("EditText") == true
    }

    // ---------- Быстрый ввод через локальный буфер ----------

    private fun readText(n: AccessibilityNodeInfo): String {
        if (Build.VERSION.SDK_INT >= 26 && n.isShowingHintText) return ""
        return n.text?.toString() ?: ""
    }

    private fun ensureBuffer(): Boolean {
        val now = System.currentTimeMillis()
        if (buffer != null && node != null && now - lastTypeTime < 4000) {
            lastTypeTime = now
            return true
        }
        val n = focusedField() ?: return false
        node = n
        buffer = readText(n)
        lastTypeTime = now
        return true
    }

    private fun scheduleFlush() {
        if (flushQueued.compareAndSet(false, true)) {
            val w = worker
            if (w != null) w.post(flushRunnable) else flush()
        }
    }

    private fun setNodeText(n: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        val ok = n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            val sel = Bundle()
            sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, text.length)
            sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, text.length)
            n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        }
        return ok
    }

    private fun flush() {
        flushQueued.set(false)
        var text: String? = null
        var n: AccessibilityNodeInfo? = null
        synchronized(lock) {
            if (dirty) {
                dirty = false
                text = buffer
                n = node
            }
        }
        val t = text ?: return
        var ok = false
        val cached = n
        if (cached != null) ok = setNodeText(cached, t)
        if (!ok) {
            val fresh = focusedField()
            if (fresh != null) {
                synchronized(lock) { node = fresh }
                ok = setNodeText(fresh, t)
            }
        }
        if (!ok) {
            synchronized(lock) {
                buffer = null
                node = null
            }
        }
        val again = synchronized(lock) { dirty }
        if (again) scheduleFlush()
    }

    fun typeText(add: String): Boolean {
        synchronized(lock) {
            if (!ensureBuffer()) return false
            buffer = (buffer ?: "") + add
            dirty = true
        }
        scheduleFlush()
        return true
    }

    fun backspace(): Boolean {
        synchronized(lock) {
            if (!ensureBuffer()) return false
            val cur = buffer ?: ""
            if (cur.isEmpty()) return true
            buffer = cur.dropLast(1)
            dirty = true
        }
        scheduleFlush()
        return true
    }

    fun enter(): Boolean {
        flush()
        val n = synchronized(lock) { node } ?: focusedField() ?: return false
        synchronized(lock) {
            buffer = null
            node = null
            dirty = false
        }
        if (Build.VERSION.SDK_INT >= 30) {
            return n.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return false
    }

    // ---------- Диагностика ----------

    fun dump(): String {
        val sb = StringBuilder("service: подключена, sdk=${Build.VERSION.SDK_INT}, vdId=$vdId\n")
        if (Build.VERSION.SDK_INT >= 30) {
            val all = windowsOnAllDisplays
            for (i in 0 until all.size()) {
                val d = all.keyAt(i)
                for (w in all.valueAt(i)) {
                    val r = w.root
                    sb.append("d").append(d).append(" ").append(r?.packageName)
                        .append(" type=").append(w.type).append('\n')
                    if (d != 0) {
                        val cnt = intArrayOf(0)
                        dumpNode(r, 0, sb, cnt)
                    }
                }
            }
        } else {
            sb.append("sdk < 30: окна других дисплеев недоступны\n")
        }
        return sb.toString()
    }

    private fun dumpNode(n: AccessibilityNodeInfo?, depth: Int, sb: StringBuilder, cnt: IntArray) {
        if (n == null || depth > 12 || cnt[0] > 70) return
        cnt[0]++
        val cls = n.className?.toString()?.substringAfterLast('.') ?: "?"
        val txt = n.text?.toString()?.take(18) ?: ""
        sb.append(" ".repeat(depth)).append(cls)
            .append(if (n.isEditable) " [edit]" else "")
            .append(if (n.isFocused) " [focus]" else "")
            .append(if (txt.isNotEmpty()) " \"$txt\"" else "")
            .append('\n')
        for (i in 0 until n.childCount) dumpNode(n.getChild(i), depth + 1, sb, cnt)
    }
}
