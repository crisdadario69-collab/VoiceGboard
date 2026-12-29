package com.voicegboard.tinyasr.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.voicegboard.tinyasr.VoiceGboardApp
import com.voicegboard.tinyasr.overlay.VoiceOverlayController

class VoiceAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var overlay: VoiceOverlayController
    private var lastFocusedEditable: AccessibilityNodeInfo? = null
    private var pendingHideRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        overlay = VoiceOverlayController(this) { text ->
            insertTextIntoFocusedField(text)
        }
        VoiceGboardApp.instance.engine.warmupAsync()
        syncVisibilityNow()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val src = event.source
        if (src != null && src.isEditable) {
            updateTrackedEditable(src)
        } else {
            val focused = findFocusedEditableNode()
            if (focused != null) {
                updateTrackedEditable(focused)
            }
        }

        syncVisibilityNow()
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        if (::overlay.isInitialized) {
            overlay.hideAll()
        }
        lastFocusedEditable = null
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun refreshOverlaySettings() {
        if (!::overlay.isInitialized) return
        overlay.refreshBadge()
        syncVisibilityNow()
    }

    fun resetBubblePosition() {
        if (!::overlay.isInitialized) return
        overlay.resetPosition()
    }

    private fun updateTrackedEditable(node: AccessibilityNodeInfo) {
        lastFocusedEditable = node
    }

    private fun syncVisibilityNow() {
        if (!::overlay.isInitialized) return
        val prefs = VoiceGboardApp.instance.prefs

        if (prefs.alwaysShowBubble) {
            cancelPendingHide()
            overlay.showBubble()
            return
        }

        val imeOpen = isInputMethodWindowVisible()
        val editableFocused = findFocusedEditableNode() != null

        if (imeOpen || editableFocused) {
            cancelPendingHide()
            overlay.showBubble()
        } else {
            scheduleHide()
        }
    }

    private fun isInputMethodWindowVisible(): Boolean {
        return try {
            windows?.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD } == true
        } catch (_: Exception) {
            false
        }
    }

    private fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        try {
            val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEditable) {
                return focused
            }
        } catch (_: Exception) {
        }

        try {
            val root = rootInActiveWindow ?: return null
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEditable) {
                return focused
            }
        } catch (_: Exception) {
        }
        return null
    }

    private fun scheduleHide() {
        if (pendingHideRunnable != null) return
        val r = Runnable {
            pendingHideRunnable = null
            if (!VoiceGboardApp.instance.prefs.alwaysShowBubble &&
                !isInputMethodWindowVisible() &&
                findFocusedEditableNode() == null
            ) {
                overlay.hideBubble()
            }
        }
        pendingHideRunnable = r
        mainHandler.postDelayed(r, 450)
    }

    private fun cancelPendingHide() {
        pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingHideRunnable = null
    }

    private fun insertTextIntoFocusedField(textToInsert: String): Boolean {
        val target = findFocusedEditableNode() ?: lastFocusedEditable?.also {
            try {
                it.refresh()
            } catch (_: Exception) {
            }
        } ?: return false

        // Strategy 1: Splice text at current cursor via ACTION_SET_TEXT (cleanest, preserves clipboard)
        if (trySetTextAtCursor(target, textToInsert)) {
            return true
        }

        // Strategy 2: Temporary clipboard + ACTION_PASTE (works in WebViews & custom chat editors)
        if (tryPasteFallback(target, textToInsert)) {
            return true
        }

        return false
    }

    private fun trySetTextAtCursor(node: AccessibilityNodeInfo, dictated: String): Boolean {
        return try {
            val rawExisting = node.text?.toString() ?: ""
            val hint = node.hintText?.toString()
            // Some EditTexts expose hint text as node.text when empty on older Android versions
            val existing = if (hint != null && rawExisting == hint && node.isShowingHintText) {
                ""
            } else {
                rawExisting
            }

            val selStart = node.textSelectionStart
            val selEnd = node.textSelectionEnd

            val start: Int
            val end: Int
            if (selStart >= 0 && selEnd >= 0 && selStart <= existing.length && selEnd <= existing.length) {
                start = minOf(selStart, selEnd)
                end = maxOf(selStart, selEnd)
            } else {
                start = existing.length
                end = existing.length
            }

            val before = existing.substring(0, start)
            val after = existing.substring(end)

            val needLeadingSpace = before.isNotEmpty() &&
                !before.last().isWhitespace() &&
                !dictated.first().isWhitespace()
            val needTrailingSpace = after.isNotEmpty() &&
                !after.first().isWhitespace() &&
                !dictated.last().isWhitespace()

            val sb = StringBuilder(existing.length + dictated.length + 2)
            sb.append(before)
            if (needLeadingSpace) sb.append(' ')
            sb.append(dictated)
            val newCursorPos = sb.length
            if (needTrailingSpace) sb.append(' ')
            sb.append(after)

            val args = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    sb.toString()
                )
            }
            val ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) {
                val selArgs = Bundle().apply {
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, newCursorPos)
                    putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, newCursorPos)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
            }
            ok
        } catch (_: Exception) {
            false
        }
    }

    private fun tryPasteFallback(node: AccessibilityNodeInfo, dictated: String): Boolean {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("VoiceGboard", dictated))
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        @Volatile
        var instance: VoiceAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }
}
