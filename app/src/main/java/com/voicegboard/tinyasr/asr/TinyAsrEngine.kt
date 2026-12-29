package com.voicegboard.tinyasr.asr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import com.voicegboard.tinyasr.LangMode
import com.voicegboard.tinyasr.Prefs
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.sqrt

interface DictationListener {
    fun onStateChanged(state: DictationState, message: String)
    fun onAudioLevel(level0to100: Int)
    fun onPartialResult(committed: String, partial: String)
    fun onFinalResult(finalText: String, detectedLang: String?)
    fun onError(error: String)
}

enum class DictationState {
    IDLE,
    LOADING,
    LISTENING,
    FINALIZING
}

class TinyAsrEngine(
    private val context: Context,
    private val modelManager: ModelManager,
    private val prefs: Prefs
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    // Dedicated single native worker thread pinned to big cores for TinyASR
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "TinyAsrWorker").apply {
            priority = Thread.MAX_PRIORITY - 1
        }
    }

    private var bigCoresPinned = false
    private var threadsToUse = 2

    private var loadedModelKey: String? = null
    private var loadedModelHandle: Long = 0L
    private var lidHandle: Long = 0L

    private val isRecording = AtomicBoolean(false)
    private val isCancelled = AtomicBoolean(false)

    private val idleUnloadRunnable = Runnable {
        if (!isRecording.get()) {
            worker.execute {
                if (!isRecording.get()) {
                    unloadModelsInternal()
                }
            }
        }
    }

    fun isActive(): Boolean = isRecording.get()

    fun releaseModelsAsync() {
        mainHandler.removeCallbacks(idleUnloadRunnable)
        worker.execute {
            if (!isRecording.get()) {
                unloadModelsInternal()
            }
        }
    }

    fun startDictation(listener: DictationListener) {
        if (!isRecording.compareAndSet(false, true)) {
            return
        }
        mainHandler.removeCallbacks(idleUnloadRunnable)
        isCancelled.set(false)

        val mode = prefs.langMode
        val autoStop = prefs.autoStopOnSilence
        val silenceTimeoutMs = prefs.autoStopSilenceMs

        postState(listener, DictationState.LOADING, "Loading offline model...")

        worker.execute {
            runDictationLoop(mode, autoStop, silenceTimeoutMs, listener)
        }
    }

    fun stopDictation(cancel: Boolean = false) {
        if (cancel) {
            isCancelled.set(true)
        }
        isRecording.set(false)
    }

    private fun scheduleIdleUnload() {
        mainHandler.removeCallbacks(idleUnloadRunnable)
        mainHandler.postDelayed(idleUnloadRunnable, IDLE_UNLOAD_MS)
    }

    private fun unloadModelsInternal() {
        if (loadedModelHandle != 0L) {
            try {
                TinyAsrNative.nativeFreeModel(loadedModelHandle)
            } catch (_: Throwable) {
            }
            loadedModelHandle = 0L
            loadedModelKey = null
        }
        if (lidHandle != 0L) {
            try {
                TinyAsrNative.nativeFreeLid(lidHandle)
            } catch (_: Throwable) {
            }
            lidHandle = 0L
        }
    }

    private fun ensurePinned() {
        if (!bigCoresPinned) {
            val big = try {
                TinyAsrNative.nativePinBigCores()
            } catch (_: Throwable) {
                2
            }
            threadsToUse = if (big in 1..4) big else 2
            bigCoresPinned = true
        }
    }

    private fun ensureModelLoaded(key: String): Long {
        if (loadedModelKey == key && loadedModelHandle != 0L) {
            return loadedModelHandle
        }
        if (loadedModelHandle != 0L) {
            TinyAsrNative.nativeFreeModel(loadedModelHandle)
            loadedModelHandle = 0L
            loadedModelKey = null
        }
        val files = modelManager.getModelFiles()
        val asrFile = if (key == "en") files.enModel else files.faModel
        val handle = TinyAsrNative.nativeLoadModel(
            asrFile.absolutePath,
            files.vadModel.absolutePath,
            files.paraModel.absolutePath,
            threadsToUse
        )
        if (handle != 0L) {
            loadedModelHandle = handle
            loadedModelKey = key
        }
        return handle
    }

    private fun ensureLidLoaded(): Long {
        if (lidHandle != 0L) return lidHandle
        val files = modelManager.getModelFiles()
        lidHandle = TinyAsrNative.nativeLoadLid(
            files.lidModel.absolutePath,
            files.vadModel.absolutePath,
            threadsToUse
        )
        return lidHandle
    }

    @SuppressLint("MissingPermission")
    private fun runDictationLoop(
        mode: LangMode,
        autoStopOnSilence: Boolean,
        silenceTimeoutMs: Long,
        listener: DictationListener
    ) {
        var audioRecord: AudioRecord? = null
        var sessionHandle = 0L

        try {
            if (!modelManager.areModelsReady()) {
                runBlocking {
                    modelManager.ensureExtracted { msg ->
                        postState(listener, DictationState.LOADING, msg)
                    }
                }
            }
            ensurePinned()

            val primaryModelKey = if (mode == LangMode.ENGLISH) "en" else "fa"
            val primaryLang = if (mode == LangMode.ENGLISH) "en" else "fa"

            val modelHandle = ensureModelLoaded(primaryModelKey)
            if (modelHandle == 0L) {
                postError(listener, "Failed to load offline TinyASR model")
                return
            }

            if (mode == LangMode.AUTO) {
                ensureLidLoaded()
            }

            sessionHandle = TinyAsrNative.nativeSessionNew(modelHandle, primaryLang, 4, false)
            if (sessionHandle == 0L) {
                postError(listener, "Failed to start TinyASR session")
                return
            }

            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(CHUNK_SAMPLES * 4)

            audioRecord = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )

            if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
                postError(listener, "Microphone unavailable")
                return
            }

            audioRecord.startRecording()
            postState(listener, DictationState.LISTENING, "Listening (${mode.chipLabel})...")

            val shortBuf = ShortArray(CHUNK_SAMPLES)
            val floatBuf = FloatArray(CHUNK_SAMPLES)
            val accumulator = TinyAsrTranscriptAccumulator()

            // Buffer audio (capped at 45s) in RAM only for AUTO mode TinyLID re-decoding
            val maxBufferedSamples = SAMPLE_RATE * 45
            val autoAudioChunks = if (mode == LangMode.AUTO) ArrayList<FloatArray>() else null
            var totalBufferedSamples = 0

            var lastSpeechTimeMs = System.currentTimeMillis()
            var heardSpeech = false
            val startedAtMs = System.currentTimeMillis()

            while (isRecording.get() && !isCancelled.get()) {
                val read = audioRecord.read(shortBuf, 0, shortBuf.size)
                if (read <= 0) {
                    if (read < 0) break
                    continue
                }

                var sumSq = 0.0
                for (i in 0 until read) {
                    val v = shortBuf[i] / 32768.0f
                    floatBuf[i] = v
                    sumSq += (v * v).toDouble()
                }
                val rms = sqrt(sumSq / read).toFloat()
                val level = min(100, (rms * 420f).toInt())
                mainHandler.post { listener.onAudioLevel(level) }

                val now = System.currentTimeMillis()
                if (rms > SPEECH_RMS_THRESHOLD) {
                    lastSpeechTimeMs = now
                    heardSpeech = true
                }

                if (autoAudioChunks != null && totalBufferedSamples < maxBufferedSamples) {
                    autoAudioChunks.add(floatBuf.copyOf(read))
                    totalBufferedSamples += read
                }

                val evBytes = TinyAsrNative.nativeSessionPush(sessionHandle, floatBuf, read)
                if (evBytes != null && evBytes.isNotEmpty()) {
                    val json = String(evBytes, Charsets.UTF_8)
                    val prevHadWords = accumulator.hadAnyWords
                    accumulator.applyEventsJson(json)
                    if (accumulator.hadAnyWords && !prevHadWords) {
                        heardSpeech = true
                        lastSpeechTimeMs = now
                    }
                    val committed = accumulator.committedText()
                    val partial = accumulator.partialText()
                    mainHandler.post { listener.onPartialResult(committed, partial) }
                }

                if (autoStopOnSilence) {
                    val silenceMs = now - lastSpeechTimeMs
                    if (heardSpeech && accumulator.hadAnyWords && silenceMs >= silenceTimeoutMs) {
                        isRecording.set(false)
                        break
                    }
                    if (!heardSpeech && (now - startedAtMs) >= NO_SPEECH_TIMEOUT_MS) {
                        isRecording.set(false)
                        break
                    }
                }
            }

            try {
                audioRecord.stop()
            } catch (_: Throwable) {
            }

            if (isCancelled.get()) {
                postState(listener, DictationState.IDLE, "Cancelled")
                return
            }

            postState(listener, DictationState.FINALIZING, "Refining (2nd pass)...")

            val finishBytes = TinyAsrNative.nativeSessionFinish(sessionHandle)
            if (finishBytes != null && finishBytes.isNotEmpty()) {
                accumulator.applyEventsJson(String(finishBytes, Charsets.UTF_8))
            }
            var finalText = accumulator.fullFinalText()
            var detectedLang: String? = primaryLang

            if (mode == LangMode.AUTO && autoAudioChunks != null && totalBufferedSamples > SAMPLE_RATE / 2 && lidHandle != 0L) {
                val merged = FloatArray(totalBufferedSamples)
                var pos = 0
                for (c in autoAudioChunks) {
                    System.arraycopy(c, 0, merged, pos, c.size)
                    pos += c.size
                }
                val detected = TinyAsrNative.nativeDetectLang(lidHandle, merged, merged.size, "fa,en")
                if (detected != null) {
                    val parts = detected.split(':')
                    val lang = parts.getOrNull(0)
                    val prob = parts.getOrNull(1)?.toFloatOrNull() ?: 0f
                    if (lang == "en" && prob >= 0.72f) {
                        postState(listener, DictationState.FINALIZING, "Detected English — refining...")
                        TinyAsrNative.nativeSessionFree(sessionHandle)
                        sessionHandle = 0L
                        val enHandle = ensureModelLoaded("en")
                        if (enHandle != 0L) {
                            val enBytes = TinyAsrNative.nativeTranscribeBuffer(
                                enHandle, "en", merged, merged.size, 4
                            )
                            val enText = if (enBytes != null) {
                                TinyAsrTranscriptAccumulator.parseFilePiecesJson(
                                    String(enBytes, Charsets.UTF_8)
                                )
                            } else {
                                ""
                            }
                            if (enText.isNotBlank()) {
                                finalText = enText
                                detectedLang = "en"
                            }
                        }
                    }
                }
            }

            postState(listener, DictationState.IDLE, "Done")
            mainHandler.post { listener.onFinalResult(finalText, detectedLang) }
        } catch (t: Throwable) {
            postError(listener, t.message ?: "Dictation failed")
        } finally {
            isRecording.set(false)
            if (sessionHandle != 0L) {
                try {
                    TinyAsrNative.nativeSessionFree(sessionHandle)
                } catch (_: Throwable) {
                }
            }
            try {
                audioRecord?.release()
            } catch (_: Throwable) {
            }
            scheduleIdleUnload()
        }
    }

    private fun postState(listener: DictationListener, state: DictationState, msg: String) {
        mainHandler.post { listener.onStateChanged(state, msg) }
    }

    private fun postError(listener: DictationListener, msg: String) {
        mainHandler.post {
            listener.onStateChanged(DictationState.IDLE, msg)
            listener.onError(msg)
        }
    }

    companion object {
        private const val SAMPLE_RATE = 16000
        private const val CHUNK_SAMPLES = 1600 // 100 ms chunks
        private const val SPEECH_RMS_THRESHOLD = 0.015f
        private const val NO_SPEECH_TIMEOUT_MS = 10000L
        // Free ~120MB native model after 3 minutes idle so background AccessibilityService stays lightweight
        private const val IDLE_UNLOAD_MS = 180_000L
    }
}
