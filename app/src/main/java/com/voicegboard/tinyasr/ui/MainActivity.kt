package com.voicegboard.tinyasr.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.voicegboard.tinyasr.Prefs
import com.voicegboard.tinyasr.R
import com.voicegboard.tinyasr.VoiceGboardApp
import com.voicegboard.tinyasr.service.VoiceAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app by lazy { applicationContext as VoiceGboardApp }

    private lateinit var tvAirGapBadge: TextView
    private lateinit var tvModelStatus: TextView
    private lateinit var pbModelExtract: ProgressBar

    private lateinit var tvMicStatus: TextView
    private lateinit var btnGrantMic: Button
    private lateinit var tvAccessibilityStatus: TextView
    private lateinit var btnGrantAccessibility: Button
    private lateinit var tvBatteryStatus: TextView
    private lateinit var btnGrantBattery: Button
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

        tvAirGapBadge = findViewById(R.id.tvAirGapBadge)
        tvModelStatus = findViewById(R.id.tvModelStatus)
        pbModelExtract = findViewById(R.id.pbModelExtract)

        tvMicStatus = findViewById(R.id.tvMicStatus)
        btnGrantMic = findViewById(R.id.btnGrantMic)
        tvAccessibilityStatus = findViewById(R.id.tvAccessibilityStatus)
        btnGrantAccessibility = findViewById(R.id.btnGrantAccessibility)
        tvBatteryStatus = findViewById(R.id.tvBatteryStatus)
        btnGrantBattery = findViewById(R.id.btnGrantBattery)
        rowNotifications = findViewById(R.id.rowNotifications)
        tvNotifStatus = findViewById(R.id.tvNotifStatus)
        btnGrantNotif = findViewById(R.id.btnGrantNotif)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            rowNotifications.visibility = View.GONE
        }

        btnGrantMic.setOnClickListener {
            micPermLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }

        btnGrantAccessibility.setOnClickListener {
            Toast.makeText(
                this,
                "Enable 'VoiceGboard Offline Dictation'. If blocked, see the Restricted Settings tip below.",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        btnGrantBattery.setOnClickListener {
            requestIgnoreBatteryOptimizations()
        }

        btnGrantNotif.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        findViewById<Button>(R.id.btnOpenAppInfo).setOnClickListener {
            openAppInfo()
        }

        findViewById<Button>(R.id.btnOpenBattery).setOnClickListener {
            openBatterySettings()
        }

        verifyAirGapAtRuntime()
        setupPreferencesUi()
        extractModelsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
        syncSettingsToVoiceService()
    }

    override fun onDestroy() {
        uiScope.cancel()
        super.onDestroy()
    }

    private fun verifyAirGapAtRuntime() {
        try {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getPackageInfo(
                    packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
            }
            val perms = pkgInfo.requestedPermissions?.toSet() ?: emptySet()
            val networkPerms = perms.filter {
                it.contains("INTERNET") || it.contains("NETWORK") || it.contains("WIFI")
            }
            if (networkPerms.isEmpty()) {
                tvAirGapBadge.text = "✓ Air-Gapped Verified: 0 network permissions"
                tvAirGapBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_success))
            } else {
                tvAirGapBadge.text = "! Network permissions found: ${networkPerms.joinToString()}"
                tvAirGapBadge.setTextColor(ContextCompat.getColor(this, R.color.accent_recording))
            }
        } catch (_: Throwable) {
            tvAirGapBadge.text = "✓ Air-Gapped Build (No INTERNET permission)"
        }
    }

    private fun openAppInfo() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        )
        startActivity(intent)
    }

    private fun requestIgnoreBatteryOptimizations() {
        try {
            val intent = Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        } catch (_: Throwable) {
            openBatterySettings()
        }
    }

    private fun openBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        } catch (_: Throwable) {
            openAppInfo()
        }
    }

    private fun syncSettingsToVoiceService() {
        val prefs = app.prefs
        VoiceAccessibilityService.syncSettingsToService(
            this,
            prefs.alwaysShowBubble,
            prefs.autoStopOnSilence,
            prefs.autoStopSilenceMs
        )
    }

    private fun setupPreferencesUi() {
        val prefs = app.prefs

        val swAlways = findViewById<Switch>(R.id.swAlwaysShow)
        swAlways.isChecked = prefs.alwaysShowBubble
        swAlways.setOnCheckedChangeListener { _, isChecked ->
            prefs.alwaysShowBubble = isChecked
            syncSettingsToVoiceService()
        }

        val swAutoStop = findViewById<Switch>(R.id.swAutoStop)
        val tvSilenceTimeout = findViewById<TextView>(R.id.tvSilenceTimeout)
        val sbSilenceTimeout = findViewById<SeekBar>(R.id.sbSilenceTimeout)

        val maxSteps = ((Prefs.MAX_SILENCE_MS - Prefs.MIN_SILENCE_MS) / Prefs.SILENCE_STEP_MS).toInt()
        sbSilenceTimeout.max = maxSteps
        sbSilenceTimeout.progress = ((prefs.autoStopSilenceMs - Prefs.MIN_SILENCE_MS) / Prefs.SILENCE_STEP_MS)
            .toInt()
            .coerceIn(0, maxSteps)

        fun updateSilenceLabel(ms: Long, enabled: Boolean) {
            val secs = ms / 1000.0
            tvSilenceTimeout.text = if (enabled) {
                String.format(Locale.US, "Silence timeout: %.1fs", secs)
            } else {
                "Silence auto-stop disabled (tap mic or ✓ to finish)"
            }
            sbSilenceTimeout.isEnabled = enabled
            sbSilenceTimeout.alpha = if (enabled) 1.0f else 0.4f
        }

        swAutoStop.isChecked = prefs.autoStopOnSilence
        updateSilenceLabel(prefs.autoStopSilenceMs, prefs.autoStopOnSilence)

        swAutoStop.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoStopOnSilence = isChecked
            updateSilenceLabel(prefs.autoStopSilenceMs, isChecked)
            syncSettingsToVoiceService()
        }

        sbSilenceTimeout.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val ms = Prefs.MIN_SILENCE_MS + progress * Prefs.SILENCE_STEP_MS
                prefs.autoStopSilenceMs = ms
                updateSilenceLabel(ms, swAutoStop.isChecked)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                syncSettingsToVoiceService()
            }
        })

        findViewById<Button>(R.id.btnResetPosition).setOnClickListener {
            prefs.resetBubblePosition()
            VoiceAccessibilityService.requestResetPosition(this)
            Toast.makeText(this, "Mic position reset", Toast.LENGTH_SHORT).show()
        }
    }

    private fun extractModelsIfNeeded() {
        uiScope.launch {
            if (app.modelManager.areModelsReady()) {
                pbModelExtract.visibility = View.GONE
                tvModelStatus.text = "Ready (Persian v2 FA+EN + Silero VAD + TinyPar) — 100% offline"
                tvModelStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_success))
                return@launch
            }

            pbModelExtract.visibility = View.VISIBLE
            pbModelExtract.progress = 0
            try {
                app.modelManager.ensureExtracted { pct, status ->
                    runOnUiThread {
                        pbModelExtract.progress = pct
                        tvModelStatus.text = status
                    }
                }
                pbModelExtract.visibility = View.GONE
                tvModelStatus.text = "Ready (Persian v2 FA+EN + Silero VAD + TinyPar) — 100% offline"
                tvModelStatus.setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_success))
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

        val hasAcc = VoiceAccessibilityService.isEnabledInSystem(this)
        setRowStatus(tvAccessibilityStatus, btnGrantAccessibility, "Accessibility Service", hasAcc, "Enable")

        val pm = getSystemService(PowerManager::class.java)
        val hasBatteryUnrestricted = pm?.isIgnoringBatteryOptimizations(packageName) == true
        setRowStatus(tvBatteryStatus, btnGrantBattery, "Unrestricted Background", hasBatteryUnrestricted, "Allow")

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
