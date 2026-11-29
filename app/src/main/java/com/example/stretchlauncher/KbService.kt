package com.example.stretchlauncher

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class KbService : AccessibilityService() {

    companion object {
        @Volatile var instance: KbService? = null
        @Volatile var onField: (() -> Unit)? = null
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
        if (e.packageName?.toString() != GAME_PACKAGE) return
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

    private fun focusedField(): AccessibilityNodeInfo? {
        if (Build.VERSION.SDK_INT >= 30) {
            val all = windowsOnAllDisplays
            for (i in 0 until all.size()) {
                for (w in all.valueAt(i)) {
                    val root = w.root ?: continue
                    if (root.packageName?.toString() != GAME_PACKAGE) continue
                    val n = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                    if (n != null) return n
                }
            }
        }
        return rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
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
}
