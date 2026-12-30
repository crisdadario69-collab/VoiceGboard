package com.voicegboard.tinyasr.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.voicegboard.tinyasr.VoiceGboardApp
import com.voicegboard.tinyasr.overlay.VoiceOverlayController

class VoiceAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var overlay: VoiceOverlayController? = null
    private var lastFocusedEditable: AccessibilityNodeInfo? = null
    private var pendingHideRunnable: Runnable? = null

    private val app: VoiceGboardApp
        get() = applicationContext as VoiceGboardApp

    override fun onServiceConnected() {
        super.onServiceConnected()
        try {
            instance = this
            overlay = VoiceOverlayController(this) { text ->
                insertTextIntoFocusedField(text)
            }
            // Keep background RAM minimal (~15MB); models load lazily on mic tap and
            // auto-unload after 3 minutes idle.
            syncVisibilityNow()
        } catch (_: Throwable) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        try {
            val src = try {
                event.source
            } catch (_: Throwable) {
                null
            }
            if (src != null && src.isEditable) {
                lastFocusedEditable = src
            } else {
                val focused = findFocusedEditableNode()
                if (focused != null) {
                    lastFocusedEditable = focused
                }
            }
            syncVisibilityNow()
        } catch (_: Throwable) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (intent != null) {
                when (intent.action) {
                    ACTION_SYNC_SETTINGS -> {
                        val prefs = app.prefs
                        if (intent.hasExtra(EXTRA_ALWAYS_SHOW)) {
                            prefs.alwaysShowBubble = intent.getBooleanExtra(EXTRA_ALWAYS_SHOW, prefs.alwaysShowBubble)
                        }
                        if (intent.hasExtra(EXTRA_AUTO_STOP)) {
                            prefs.autoStopOnSilence = intent.getBooleanExtra(EXTRA_AUTO_STOP, prefs.autoStopOnSilence)
                        }
                        if (intent.hasExtra(EXTRA_SILENCE_MS)) {
                            prefs.autoStopSilenceMs = intent.getLongExtra(EXTRA_SILENCE_MS, prefs.autoStopSilenceMs)
                        }
                        refreshOverlaySettings()
                    }
                    ACTION_RESET_POSITION -> {
                        resetBubblePosition()
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Intentionally do NOT tear down the accessibility overlay when MainActivity's task closes
    }

    override fun onInterrupt() {
        try {
            overlay?.hideBubble()
        } catch (_: Throwable) {
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        try {
            cancelPendingHide()
            overlay?.hideAll()
            overlay = null
            lastFocusedEditable = null
        } catch (_: Throwable) {
        }
        if (instance === this) {
            instance = null
        }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        try {
            cancelPendingHide()
            overlay?.hideAll()
            overlay = null
            lastFocusedEditable = null
            app.engine.releaseModelsAsync()
        } catch (_: Throwable) {
        }
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun refreshOverlaySettings() {
        mainHandler.post {
            try {
                syncVisibilityNow()
            } catch (_: Throwable) {
            }
        }
    }

    fun resetBubblePosition() {
        mainHandler.post {
            try {
                overlay?.resetPosition()
            } catch (_: Throwable) {
            }
        }
    }

    private fun syncVisibilityNow() {
        val ov = overlay ?: return
        try {
            if (app.prefs.alwaysShowBubble) {
                cancelPendingHide()
                ov.showBubble()
                return
            }

            // Show floating mic strictly while the soft keyboard (IME / Gboard) is visible.
            // When Gboard is dismissed with Back even while a text box remains focused,
            // the IME window disappears and the floating mic hides immediately.
            if (isInputMethodWindowVisible()) {
                cancelPendingHide()
                ov.showBubble()
            } else {
                scheduleHide()
            }
        } catch (_: Throwable) {
        }
    }

    private fun isInputMethodWindowVisible(): Boolean {
        return try {
            val winList = windows ?: return false
            val bounds = Rect()
            winList.any { w ->
                if (w.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD) return@any false
                w.getBoundsInScreen(bounds)
                bounds.width() > 0 && bounds.height() > 0
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        try {
            val focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEditable) {
                return focused
            }
        } catch (_: Throwable) {
        }

        try {
            val root = rootInActiveWindow ?: return null
            val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focused != null && focused.isEditable) {
                return focused
            }
        } catch (_: Throwable) {
        }
        return null
    }

    private fun scheduleHide() {
        if (pendingHideRunnable != null) return
        val r = Runnable {
            pendingHideRunnable = null
            try {
                if (!app.prefs.alwaysShowBubble && !isInputMethodWindowVisible()) {
                    overlay?.hideBubble()
                }
            } catch (_: Throwable) {
            }
        }
        pendingHideRunnable = r
        mainHandler.postDelayed(r, 150)
    }

    private fun cancelPendingHide() {
        pendingHideRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingHideRunnable = null
    }

    private fun insertTextIntoFocusedField(textToInsert: String): Boolean {
        return try {
            val target = findFocusedEditableNode() ?: lastFocusedEditable?.also {
                try {
                    it.refresh()
                } catch (_: Throwable) {
                }
            } ?: return false

            // Strategy 1: Splice text at current cursor via ACTION_SET_TEXT (zero clipboard footprint)
            if (trySetTextAtCursor(target, textToInsert)) {
                return true
            }

            // Strategy 2: Sensitive temporary clipboard + ACTION_PASTE (for WebViews / custom editors)
            if (tryPasteFallback(target, textToInsert)) {
                return true
            }

            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun trySetTextAtCursor(node: AccessibilityNodeInfo, dictated: String): Boolean {
        return try {
            val rawExisting = node.text?.toString() ?: ""
            val hint = node.hintText?.toString()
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
        } catch (_: Throwable) {
            false
        }
    }

    private fun tryPasteFallback(node: AccessibilityNodeInfo, dictated: String): Boolean {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("VoiceGboard", dictated)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            cm.setPrimaryClip(clip)
            val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            if (pasted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                mainHandler.postDelayed({
                    try {
                        cm.clearPrimaryClip()
                    } catch (_: Throwable) {
                    }
                }, 400)
            }
            pasted
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        const val ACTION_SYNC_SETTINGS = "com.voicegboard.tinyasr.ACTION_SYNC_SETTINGS"
        const val ACTION_RESET_POSITION = "com.voicegboard.tinyasr.ACTION_RESET_POSITION"
        const val EXTRA_ALWAYS_SHOW = "always_show"
        const val EXTRA_AUTO_STOP = "auto_stop"
        const val EXTRA_SILENCE_MS = "silence_ms"

        @Volatile
        var instance: VoiceAccessibilityService? = null
            private set

        fun isEnabledInSystem(context: Context): Boolean {
            return try {
                val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
                    as android.view.accessibility.AccessibilityManager
                val enabled = am.getEnabledAccessibilityServiceList(
                    android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK
                )
                val targetPkg = context.packageName
                enabled.any { info ->
                    val si = info.resolveInfo?.serviceInfo
                    si != null && si.packageName == targetPkg &&
                        si.name.endsWith("VoiceAccessibilityService")
                }
            } catch (_: Throwable) {
                instance != null
            }
        }

        fun syncSettingsToService(
            context: Context,
            alwaysShow: Boolean,
            autoStop: Boolean,
            silenceMs: Long
        ) {
            if (!isEnabledInSystem(context)) return
            try {
                val intent = Intent(context, VoiceAccessibilityService::class.java).apply {
                    action = ACTION_SYNC_SETTINGS
                    putExtra(EXTRA_ALWAYS_SHOW, alwaysShow)
                    putExtra(EXTRA_AUTO_STOP, autoStop)
                    putExtra(EXTRA_SILENCE_MS, silenceMs)
                }
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }

        fun requestResetPosition(context: Context) {
            if (!isEnabledInSystem(context)) return
            try {
                val intent = Intent(context, VoiceAccessibilityService::class.java).apply {
                    action = ACTION_RESET_POSITION
                }
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }
    }
}
