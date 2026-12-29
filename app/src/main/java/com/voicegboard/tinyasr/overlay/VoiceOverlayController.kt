package com.voicegboard.tinyasr.overlay

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.DisplayMetrics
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
    private val context: Context,
    private val onInsertText: (String) -> Boolean
) : DictationListener {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val app = VoiceGboardApp.instance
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

    fun canDrawOverlay(): Boolean = Settings.canDrawOverlays(context)

    fun isBubbleShowing(): Boolean = bubbleView != null

    @SuppressLint("ClickableViewAccessibility", "InflateParams")
    fun showBubble() {
        if (!canDrawOverlay()) return
        if (bubbleView != null) {
            refreshBadge()
            return
        }

        val view = LayoutInflater.from(context).inflate(R.layout.overlay_mic_bubble, null)
        bubbleIcon = view.findViewById(R.id.bubbleIcon)
        bubbleBadge = view.findViewById(R.id.bubbleBadge)

        val dm = getDisplayMetrics()
        val defaultX = dm.widthPixels - dp(70)
        val defaultY = (dm.heightPixels * 0.56f).toInt()
        val savedX = prefs.bubbleX
        val savedY = prefs.bubbleY

        val params = WindowManager.LayoutParams(
            dp(54),
            dp(54),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedX != Int.MIN_VALUE) savedX.coerceIn(0, dm.widthPixels - dp(54)) else defaultX
            y = if (savedY != Int.MIN_VALUE) savedY.coerceIn(dp(24), dm.heightPixels - dp(70)) else defaultY
        }

        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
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
                        val metrics = getDisplayMetrics()
                        params.x = (startX + dx).coerceIn(0, metrics.widthPixels - dp(54))
                        params.y = (startY + dy).coerceIn(dp(24), metrics.heightPixels - dp(70))
                        try {
                            wm.updateViewLayout(view, params)
                        } catch (_: Exception) {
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

        try {
            wm.addView(view, params)
            bubbleView = view
            bubbleParams = params
            refreshBadge()
        } catch (_: Exception) {
        }
    }

    fun hideBubble() {
        if (engine.isActive()) return
        bubbleView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        bubbleView = null
        bubbleParams = null
        bubbleIcon = null
        bubbleBadge = null
    }

    fun hideAll() {
        engine.stopDictation(cancel = true)
        DictationForegroundService.stop(context)
        hidePill()
        bubbleView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        bubbleView = null
        bubbleParams = null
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

        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            Toast.makeText(
                context,
                "Grant Microphone permission in VoiceGboard first",
                Toast.LENGTH_SHORT
            ).show()
            return
        }

        cancelPendingPillHide()
        showPill()
        DictationForegroundService.start(context)
        engine.startDictation(this)
    }

    @SuppressLint("InflateParams")
    private fun showPill() {
        if (!canDrawOverlay()) return
        if (pillView != null) {
            resetPillUi()
            return
        }

        val view = LayoutInflater.from(context).inflate(R.layout.overlay_preview_pill, null)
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
            // If currently listening, restart cleanly in the new language mode
            if (engine.isActive()) {
                engine.stopDictation(cancel = true)
                mainHandler.postDelayed({
                    if (!engine.isActive() && pillView != null) {
                        DictationForegroundService.start(context)
                        engine.startDictation(this)
                    }
                }, 180)
            }
        }

        btnCancel.setOnClickListener {
            vibrateShort()
            engine.stopDictation(cancel = true)
            DictationForegroundService.stop(context)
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
                copyToClipboard(txt)
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                hidePill()
            }
        }

        val dm = getDisplayMetrics()
        val horizontalMargin = dp(16)
        val pillWidth = dm.widthPixels - horizontalMargin * 2

        val params = WindowManager.LayoutParams(
            pillWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(48)
        }

        try {
            wm.addView(view, params)
            pillView = view
            pillParams = params
            resetPillUi()
        } catch (_: Exception) {
        }
    }

    private fun resetPillUi() {
        lastFinalFallbackText = null
        btnCopyFallback?.visibility = View.GONE
        levelBar?.progress = 0
        langChip?.text = prefs.langMode.chipLabel
        statusLabel?.text = "Starting offline TinyASR..."
        previewText?.text = "Speak in Persian or English..."
        previewText?.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
    }

    private fun hidePill() {
        cancelPendingPillHide()
        pillView?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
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
                DictationForegroundService.stop(context)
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
                ForegroundColorSpan(ContextCompat.getColor(context, R.color.text_primary)),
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
                ForegroundColorSpan(ContextCompat.getColor(context, R.color.text_partial)),
                start,
                ssb.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        tv.text = ssb
    }

    override fun onFinalResult(finalText: String, detectedLang: String?) {
        DictationForegroundService.stop(context)
        if (finalText.isBlank()) {
            statusLabel?.text = "No speech detected"
            schedulePillHide(1200)
            return
        }

        val inserted = onInsertText(finalText)
        if (inserted) {
            vibrateShort()
            statusLabel?.text = "Inserted (${detectedLang?.uppercase() ?: "OK"})"
            previewText?.setTextColor(ContextCompat.getColor(context, R.color.accent_success))
            previewText?.text = finalText
            schedulePillHide(750)
        } else {
            // Clipboard fallback so user never loses dictation
            copyToClipboard(finalText)
            lastFinalFallbackText = finalText
            statusLabel?.text = "Copied — tap paste in app"
            previewText?.setTextColor(ContextCompat.getColor(context, R.color.accent_warning))
            previewText?.text = finalText
            btnCopyFallback?.visibility = View.VISIBLE
            schedulePillHide(4500)
        }
    }

    override fun onError(error: String) {
        DictationForegroundService.stop(context)
        statusLabel?.text = error
        previewText?.setTextColor(ContextCompat.getColor(context, R.color.accent_recording))
        schedulePillHide(2200)
    }

    private fun schedulePillHide(delayMs: Long) {
        cancelPendingPillHide()
        val r = Runnable { hidePill() }
        autoHidePillRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun copyToClipboard(text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("VoiceGboard", text))
    }

    @Suppress("DEPRECATION")
    private fun vibrateShort() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            } else {
                context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(18, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                vibrator.vibrate(18)
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun getDisplayMetrics(): DisplayMetrics {
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        return dm
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()
}
