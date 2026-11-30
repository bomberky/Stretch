package com.example.stretchlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

class KbService : AccessibilityService() {

    companion object {
        @Volatile var instance: KbService? = null
        @Volatile var onField: (() -> Unit)? = null
        @Volatile var vdId = -1
    }

    private var lastTrigger = 0L
    private var pending: String? = null
    private var pendingTime = 0L

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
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
        pending = null
        onField?.invoke()
    }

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
        if (n == null || depth > 14 || cnt[0] > 400) return null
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
        private fun currentText(node: AccessibilityNodeInfo): String {
        val now = System.currentTimeMillis()
        val p = pending
        if (p != null && now - pendingTime < 800) return p
        if (Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) return ""
        return node.text?.toString() ?: ""
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        val args = Bundle()
        args.putCharSequence(
            AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (ok) {
            pending = text
            pendingTime = System.currentTimeMillis()
            val sel = Bundle()
            sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, text.length)
            sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, text.length)
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
        }
        return ok
    }

    fun typeText(add: String): Boolean {
        val node = focusedField() ?: return false
        return setNodeText(node, currentText(node) + add)
    }

    fun backspace(): Boolean {
        val node = focusedField() ?: return false
        val cur = currentText(node)
        if (cur.isEmpty()) return true
        return setNodeText(node, cur.dropLast(1))
    }

    fun enter(): Boolean {
        val node = focusedField() ?: return false
        pending = null
        if (Build.VERSION.SDK_INT >= 30) {
            return node.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return false
    }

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
