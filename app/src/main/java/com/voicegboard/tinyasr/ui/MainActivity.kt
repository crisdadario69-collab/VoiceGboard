package com.voicegboard.tinyasr.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.voicegboard.tinyasr.LangMode
import com.voicegboard.tinyasr.R
import com.voicegboard.tinyasr.VoiceGboardApp
import com.voicegboard.tinyasr.service.VoiceAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app by lazy { VoiceGboardApp.instance }

    private lateinit var tvModelStatus: TextView
    private lateinit var pbModelExtract: ProgressBar

    private lateinit var tvMicStatus: TextView
    private lateinit var btnGrantMic: Button
    private lateinit var tvOverlayStatus: TextView
    private lateinit var btnGrantOverlay: Button
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var btnGrantAccessibility: Button
    private lateinit var rowNotifications: View
    private lateinit var tvNotifStatus: TextView
    private lateinit var btnGrantNotif: Button

    private val micPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStatuses() }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refreshStatuses() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvModelStatus = findViewById(R.id.tvModelStatus)
        pbModelExtract = findViewById(R.id.pbModelExtract)

        tvMicStatus = findViewById(R.id.tvMicStatus)
        btnGrantMic = findViewById(R.id.btnGrantMic)
        tvOverlayStatus = findViewById(R.id.tvOverlayStatus)
        btnGrantOverlay = findViewById(R.id.btnGrantOverlay)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        btnGrantAccessibility = findViewById(R.id.btnGrantAccessibility)
        rowNotifications = findViewById(R.id.rowNotifications)
        tvNotifStatus = findViewById(R.id.tvNotifStatus)
        btnGrantNotif = findViewById(R.id.btnGrantNotif)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            rowNotifications.visibility = View.GONE
        }

        btnGrantMic.setOnClickListener {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }

        btnGrantOverlay.setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        btnGrantAccessibility.setOnClickListener {
            Toast.makeText(
                this,
                "Enable 'VoiceGboard Offline Dictation' under Installed apps",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnGrantNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        setupPreferencesUi()
        extractModelsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun setupPreferencesUi() {
        val prefs = app.prefs
        val rg = findViewById<RadioGroup>(R.id.rgLangMode)
        when (prefs.langMode) {
            LangMode.MIXED_FA_EN -> rg.check(R.id.rbMixed)
            LangMode.ENGLISH -> rg.check(R.id.rbEnglish)
            LangMode.AUTO -> rg.check(R.id.rbAuto)
        }
        rg.setOnCheckedChangeListener { _, checkedId ->
            prefs.langMode = when (checkedId) {
                R.id.rbEnglish -> LangMode.ENGLISH
                R.id.rbAuto -> LangMode.AUTO
                else -> LangMode.MIXED_FA_EN
            }
            VoiceAccessibilityService.instance?.refreshOverlaySettings()
        }

        val swAlways = findViewById<Switch>(R.id.swAlwaysShow)
        swAlways.isChecked = prefs.alwaysShowBubble
        swAlways.setOnCheckedChangeListener { _, isChecked ->
            prefs.alwaysShowBubble = isChecked
            VoiceAccessibilityService.instance?.refreshOverlaySettings()
        }

        val swAutoStop = findViewById<Switch>(R.id.swAutoStop)
        swAutoStop.isChecked = prefs.autoStopOnSilence
        swAutoStop.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoStopOnSilence = isChecked
        }

        findViewById<Button>(R.id.btnResetPosition).setOnClickListener {
            prefs.resetBubblePosition()
            VoiceAccessibilityService.instance?.resetBubblePosition()
            Toast.makeText(this, "Mic position reset", Toast.LENGTH_SHORT).show()
        }
    }

    private fun extractModelsIfNeeded() {
        uiScope.launch {
            if (app.modelManager.areModelsReady()) {
                pbModelExtract.visibility = View.GONE
                tvModelStatus.text = "Ready (Persian v2 FA+EN, English, Silero VAD, TinyLID) — 100% offline"
                tvModelStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_success))
                app.engine.warmupAsync()
                return@launch
            }

            pbModelExtract.visibility = View.VISIBLE
            try {
                app.modelManager.ensureExtracted { status ->
                    runOnUiThread { tvModelStatus.text = status }
                }
                pbModelExtract.visibility = View.GONE
                tvModelStatus.text = "Ready (Persian v2 FA+EN, English, Silero VAD, TinyLID) — 100% offline"
                tvModelStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_success))
                app.engine.warmupAsync()
            } catch (e: Exception) {
                pbModelExtract.visibility = View.GONE
                tvModelStatus.text = "Error preparing models: ${e.message}"
                tvModelStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_recording))
            }
        }
    }

    private fun refreshStatuses() {
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        setRowStatus(tvMicStatus, btnGrantMic, "Microphone Permission", hasMic, "Grant")

        val hasOverlay = Settings.canDrawOverlays(this)
        setRowStatus(tvOverlayStatus, btnGrantOverlay, "Floating Overlay", hasOverlay, "Enable")

        val hasAcc = VoiceAccessibilityService.isRunning()
        setRowStatus(tvAccessibilityStatus, btnGrantAccessibility, "Accessibility Service", hasAcc, "Enable")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val hasNotif = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            setRowStatus(tvNotifStatus, btnGrantNotif, "Notifications", hasNotif, "Grant")
        }
    }

    private fun setRowStatus(tv: TextView, btn: Button, label: String, granted: Boolean, action: String) {
        if (granted) {
            tv.text = "✓ $label"
            tv.setTextColor(ContextCompat.getColor(this, R.color.accent_success))
            btn.text = "OK"
            btn.isEnabled = false
        } else {
            tv.text = "• $label"
            tv.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            btn.text = action
            btn.isEnabled = true
        }
    }
}
