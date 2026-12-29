package com.voicegboard.tinyasr.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.voicegboard.tinyasr.R
import com.voicegboard.tinyasr.VoiceGboardApp
import com.voicegboard.tinyasr.asr.DictationListener
import com.voicegboard.tinyasr.asr.DictationState
import com.voicegboard.tinyasr.service.DictationForegroundService
import kotlin.math.abs

class VoiceOverlayController(
    private val serviceContext: Context,
    private val onInsertText: (String) -> Boolean
) : DictationListener {

    // Use TYPE_ACCESSIBILITY_OVERLAY inside AccessibilityService so the floating mic
    // draws reliably above Gboard/IME on Android 11–15 and survives closing the main app.
    private val overlayType: Int = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    private val uiContext: Context = createSafeOverlayContext(serviceContext, overlayType)
    private var activeWm: WindowManager = uiContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val serviceWm: WindowManager = serviceContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val app = serviceContext.applicationContext as VoiceGboardApp
    private val prefs = app.prefs
    private val engine = app.engine
    private val mainHandler = Handler(Looper.getMainLooper())

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleIcon: ImageView? = null
    private var bubbleBadge: TextView? = null

    private var pillView: View? = null
    private var pillParams: WindowManager.LayoutParams? = null
    private var statusLabel: TextView? = null
    private var langChip: TextView? = null
    private var levelBar: ProgressBar? = null
    private var previewText: TextView? = null
    private var btnCopyFallback: ImageButton? = null

    private var lastFinalFallbackText: String? = null
    private var autoHidePillRunnable: Runnable? = null

    fun isBubbleShowing(): Boolean = bubbleView != null

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    fun showBubble() {
        try {
            if (bubbleView != null) {
                refreshBadge()
                return
            }

            val view = LayoutInflater.from(uiContext).inflate(R.layout.overlay_mic_bubble, null)
            bubbleIcon = view.findViewById(R.id.bubbleIcon)
            bubbleBadge = view.findViewById(R.id.bubbleBadge)

            val (screenW, screenH) = getScreenSize()
            val bubbleSize = dp(54)
            val defaultX = (screenW - dp(70)).coerceAtLeast(0)
            val defaultY = (screenH * 0.56f).toInt().coerceAtLeast(dp(24))
            val savedX = prefs.bubbleX
            val savedY = prefs.bubbleY

            val params = WindowManager.LayoutParams(
                bubbleSize,
                bubbleSize,
                resolveWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = if (savedX != Int.MIN_VALUE) {
                    savedX.coerceIn(0, (screenW - bubbleSize).coerceAtLeast(0))
                } else {
                    defaultX
                }
                y = if (savedY != Int.MIN_VALUE) {
                    savedY.coerceIn(dp(24), (screenH - dp(70)).coerceAtLeast(dp(24)))
                } else {
                    defaultY
                }
            }

            val touchSlop = ViewConfiguration.get(uiContext).scaledTouchSlop
            var startRawX = 0f
            var startRawY = 0f
            var startX = 0
            var startY = 0
            var dragging = false

            view.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        startRawX = event.rawX
                        startRawY = event.rawY
                        startX = params.x
                        startY = params.y
                        dragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = (event.rawX - startRawX).toInt()
                        val dy = (event.rawY - startRawY).toInt()
                        if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                            dragging = true
                        }
                        if (dragging) {
                            val (w, h) = getScreenSize()
                            params.x = (startX + dx).coerceIn(0, (w - bubbleSize).coerceAtLeast(0))
                            params.y = (startY + dy).coerceIn(dp(24), (h - dp(70)).coerceAtLeast(dp(24)))
                            try {
                                activeWm.updateViewLayout(view, params)
                            } catch (_: Throwable) {
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (dragging) {
                            prefs.bubbleX = params.x
                            prefs.bubbleY = params.y
                        } else {
                            onBubbleTapped()
                        }
                        true
                    }
                    else -> false
                }
            }

            addViewResilient(view, params)
            bubbleView = view
            bubbleParams = params
            refreshBadge()
        } catch (_: Throwable) {
        }
    }

    fun hideBubble() {
        if (engine.isActive()) return
        bubbleView?.let {
            try {
                activeWm.removeView(it)
            } catch (_: Throwable) {
            }
        }
        bubbleView = null
        bubbleParams = null
        bubbleIcon = null
        bubbleBadge = null
    }

    fun hideAll() {
        engine.stopDictation(cancel = true)
        DictationForegroundService.stop(serviceContext)
        hidePill()
        bubbleView?.let {
            try {
                activeWm.removeView(it)
            } catch (_: Throwable) {
            }
        }
        bubbleView = null
        bubbleParams = null
        bubbleIcon = null
        bubbleBadge = null
    }

    fun resetPosition() {
        prefs.resetBubblePosition()
        if (bubbleView != null) {
            hideBubble()
            showBubble()
        }
    }

    fun refreshBadge() {
        bubbleBadge?.text = prefs.langMode.badgeLabel
        langChip?.text = prefs.langMode.chipLabel
    }

    private fun onBubbleTapped() {
        vibrateShort()
        if (engine.isActive()) {
            engine.stopDictation(cancel = false)
            return
        }

        if (ContextCompat.checkSelfPermission(serviceContext, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(
                serviceContext,
                "Grant Microphone permission in VoiceGboard first",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        cancelPendingPillHide()
        showPill()
        DictationForegroundService.start(serviceContext)
        engine.startDictation(this)
    }

    @SuppressLint("InflateParams")
    private fun showPill() {
        try {
            if (pillView != null) {
                resetPillUi()
                return
            }

            val view = LayoutInflater.from(uiContext).inflate(R.layout.overlay_preview_pill, null)
            statusLabel = view.findViewById(R.id.statusLabel)
            langChip = view.findViewById(R.id.langChip)
            levelBar = view.findViewById(R.id.levelBar)
            previewText = view.findViewById(R.id.previewText)
            btnCopyFallback = view.findViewById(R.id.btnCopyFallback)

            val btnCancel = view.findViewById<ImageButton>(R.id.btnCancel)
            val btnDone = view.findViewById<ImageButton>(R.id.btnDone)

            langChip?.text = prefs.langMode.chipLabel
            langChip?.setOnClickListener {
                vibrateShort()
                prefs.langMode = prefs.langMode.next()
                refreshBadge()
                if (engine.isActive()) {
                    engine.stopDictation(cancel = true)
                    mainHandler.postDelayed({
                        if (!engine.isActive() && pillView != null) {
                            DictationForegroundService.start(serviceContext)
                            engine.startDictation(this)
                        }
                    }, 180)
                }
            }

            btnCancel.setOnClickListener {
                vibrateShort()
                engine.stopDictation(cancel = true)
                DictationForegroundService.stop(serviceContext)
                hidePill()
            }

            btnDone.setOnClickListener {
                vibrateShort()
                if (engine.isActive()) {
                    engine.stopDictation(cancel = false)
                } else {
                    hidePill()
                }
            }

            btnCopyFallback?.setOnClickListener {
                val txt = lastFinalFallbackText
                if (!txt.isNullOrBlank()) {
                    copyToClipboardSensitive(txt)
                    Toast.makeText(serviceContext, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                    hidePill()
                }
            }

            val (screenW, _) = getScreenSize()
            val horizontalMargin = dp(16)
            val pillWidth = (screenW - horizontalMargin * 2).coerceAtLeast(dp(220))

            val params = WindowManager.LayoutParams(
                pillWidth,
                WindowManager.LayoutParams.WRAP_CONTENT,
                resolveWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = dp(48)
            }

            addViewResilient(view, params)
            pillView = view
            pillParams = params
            resetPillUi()
        } catch (_: Throwable) {
        }
    }

    private fun resetPillUi() {
        lastFinalFallbackText = null
        btnCopyFallback?.visibility = View.GONE
        levelBar?.progress = 0
        langChip?.text = prefs.langMode.chipLabel
        statusLabel?.text = "Starting offline TinyASR..."
        previewText?.text = "Speak in Persian or English..."
        previewText?.setTextColor(ContextCompat.getColor(uiContext, R.color.text_secondary))
    }

    private fun hidePill() {
        cancelPendingPillHide()
        pillView?.let {
            try {
                activeWm.removeView(it)
            } catch (_: Throwable) {
            }
        }
        pillView = null
        pillParams = null
        statusLabel = null
        langChip = null
        levelBar = null
        previewText = null
        btnCopyFallback = null
    }

    private fun cancelPendingPillHide() {
        autoHidePillRunnable?.let { mainHandler.removeCallbacks(it) }
        autoHidePillRunnable = null
    }

    private fun setBubbleRecordingVisual(recording: Boolean) {
        bubbleView?.setBackgroundResource(
            if (recording) R.drawable.bg_mic_recording else R.drawable.bg_mic_idle
        )
        bubbleIcon?.setImageResource(
            if (recording) R.drawable.ic_stop else R.drawable.ic_mic
        )
    }

    override fun onStateChanged(state: DictationState, message: String) {
        statusLabel?.text = message
        when (state) {
            DictationState.LOADING -> setBubbleRecordingVisual(true)
            DictationState.LISTENING -> setBubbleRecordingVisual(true)
            DictationState.FINALIZING -> {
                levelBar?.progress = 0
                setBubbleRecordingVisual(false)
            }
            DictationState.IDLE -> {
                DictationForegroundService.stop(serviceContext)
                setBubbleRecordingVisual(false)
                levelBar?.progress = 0
            }
        }
    }

    override fun onAudioLevel(level0to100: Int) {
        levelBar?.progress = level0to100
    }

    override fun onPartialResult(committed: String, partial: String) {
        val tv = previewText ?: return
        if (committed.isEmpty() && partial.isEmpty()) return

        val ssb = SpannableStringBuilder()
        if (committed.isNotEmpty()) {
            val start = ssb.length
            ssb.append(committed)
            ssb.setSpan(
                ForegroundColorSpan(ContextCompat.getColor(uiContext, R.color.text_primary)),
                start,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        if (partial.isNotEmpty()) {
            if (ssb.isNotEmpty() && !ssb.last().isWhitespace()) {
                ssb.append(' ')
            }
            val start = ssb.length
            ssb.append(partial)
            ssb.setSpan(
                ForegroundColorSpan(ContextCompat.getColor(uiContext, R.color.text_partial)),
                start,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        tv.text = ssb
    }

    override fun onFinalResult(finalText: String, detectedLang: String?) {
        DictationForegroundService.stop(serviceContext)
        if (finalText.isBlank()) {
            statusLabel?.text = "No speech detected"
            schedulePillHide(1200)
            return
        }

        val inserted = onInsertText(finalText)
        if (inserted) {
            vibrateShort()
            statusLabel?.text = "Inserted (${detectedLang?.uppercase() ?: "OK"})"
            previewText?.setTextColor(ContextCompat.getColor(uiContext, R.color.accent_success))
            previewText?.text = finalText
            schedulePillHide(750)
        } else {
            copyToClipboardSensitive(finalText)
            lastFinalFallbackText = finalText
            statusLabel?.text = "Copied — tap paste in app"
            previewText?.setTextColor(ContextCompat.getColor(uiContext, R.color.accent_warning))
            previewText?.text = finalText
            btnCopyFallback?.visibility = View.VISIBLE
            schedulePillHide(4500)
        }
    }

    override fun onError(error: String) {
        DictationForegroundService.stop(serviceContext)
        statusLabel?.text = error
        previewText?.setTextColor(ContextCompat.getColor(uiContext, R.color.accent_recording))
        schedulePillHide(2200)
    }

    private fun schedulePillHide(delayMs: Long) {
        cancelPendingPillHide()
        val r = Runnable { hidePill() }
        autoHidePillRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun copyToClipboardSensitive(text: String) {
        try {
            val cm = serviceContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = ClipData.newPlainText("VoiceGboard", text)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
            cm.setPrimaryClip(clip)
        } catch (_: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    private fun vibrateShort() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (serviceContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                serviceContext.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator.vibrate(18)
            }
        } catch (_: Throwable) {
        }
    }

    private fun resolveWindowType(): Int {
        // TYPE_ACCESSIBILITY_OVERLAY works reliably in AccessibilityService above IME/Gboard
        // without needing SYSTEM_ALERT_WINDOW. If SYSTEM_ALERT_WINDOW is explicitly granted
        // and we ever need fallback, TYPE_ACCESSIBILITY_OVERLAY still takes priority.
        return overlayType
    }

    private fun addViewResilient(view: View, params: WindowManager.LayoutParams) {
        try {
            activeWm.addView(view, params)
            return
        } catch (_: Throwable) {
        }
        try {
            serviceWm.addView(view, params)
            activeWm = serviceWm
            return
        } catch (_: Throwable) {
        }
        if (Settings.canDrawOverlays(serviceContext)) {
            params.type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            serviceWm.addView(view, params)
            activeWm = serviceWm
        }
    }

    private fun getScreenSize(): Pair<Int, Int> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = activeWm.currentWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            }
            val dm = uiContext.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        } catch (_: Throwable) {
            val dm = serviceContext.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun dp(value: Int): Int =
        (value * uiContext.resources.displayMetrics.density).toInt()

    companion object {
        private fun createSafeOverlayContext(base: Context, windowType: Int): Context {
            return try {
                val displayCtx = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val dm = base.getSystemService(DisplayManager::class.java)
                    val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
                    if (display != null) {
                        val dc = base.createDisplayContext(display)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            dc.createWindowContext(windowType, null)
                        } else {
                            dc
                        }
                    } else {
                        base
                    }
                } else {
                    base
                }
                ContextThemeWrapper(displayCtx, R.style.Theme_VoiceGboard)
            } catch (_: Throwable) {
                ContextThemeWrapper(base, R.style.Theme_VoiceGboard)
            }
        }

        fun hasOverlayPermission(context: Context): Boolean = Settings.canDrawOverlays(context)
    }
}
