package com.voicegboard.tinyasr.asr

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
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
    fun onFinalResult(finalText: String)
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
    private var loadedModelHandle: Long = 0L

    private val isRecording = AtomicBoolean(false)
    private val isCancelled = AtomicBoolean(false)

    private val idleUnloadRunnable = Runnable {
        if (!isRecording.get()) {
            worker.execute {
                if (!isRecording.get()) {
                    unloadModelInternal()
                }
            }
        }
    }

    fun isActive(): Boolean = isRecording.get()

    fun releaseModelsAsync() {
        mainHandler.removeCallbacks(idleUnloadRunnable)
        worker.execute {
            if (!isRecording.get()) {
                unloadModelInternal()
            }
        }
    }

    fun startDictation(listener: DictationListener) {
        if (!isRecording.compareAndSet(false, true)) {
            return
        }
        mainHandler.removeCallbacks(idleUnloadRunnable)
        isCancelled.set(false)

        val autoStop = prefs.autoStopOnSilence
        val silenceTimeoutMs = prefs.autoStopSilenceMs

        postState(listener, DictationState.LOADING, "Loading offline model...")

        worker.execute {
            runDictationLoop(autoStop, silenceTimeoutMs, listener)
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

    private fun unloadModelInternal() {
        if (loadedModelHandle != 0L) {
            try {
                TinyAsrNative.nativeFreeModel(loadedModelHandle)
            } catch (_: Throwable) {
            }
            loadedModelHandle = 0L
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

    private fun ensureModelLoaded(): Long {
        if (loadedModelHandle != 0L) {
            return loadedModelHandle
        }
        val files = modelManager.getModelFiles()
        loadedModelHandle = TinyAsrNative.nativeLoadModel(
            files.faModel.absolutePath,
            files.vadModel.absolutePath,
            files.paraModel.absolutePath,
            threadsToUse
        )
        return loadedModelHandle
    }

    @SuppressLint("MissingPermission")
    private fun runDictationLoop(
        autoStopOnSilence: Boolean,
        silenceTimeoutMs: Long,
        listener: DictationListener
    ) {
        var audioRecord: AudioRecord? = null
        var sessionHandle = 0L

        try {
            if (!modelManager.areModelsReady()) {
                runBlocking {
                    modelManager.ensureExtracted { _, msg ->
                        postState(listener, DictationState.LOADING, msg)
                    }
                }
            }
            ensurePinned()

            val modelHandle = ensureModelLoaded()
            if (modelHandle == 0L) {
                postError(listener, "Failed to load offline TinyASR model")
                return
            }

            sessionHandle = TinyAsrNative.nativeSessionNew(modelHandle, "fa", 4, false)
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
            postState(listener, DictationState.LISTENING, "Listening (FA+EN)...")

            val shortBuf = ShortArray(CHUNK_SAMPLES)
            val floatBuf = FloatArray(CHUNK_SAMPLES)
            val accumulator = TinyAsrTranscriptAccumulator()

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
            val finalText = accumulator.fullFinalText()

            postState(listener, DictationState.IDLE, "Done")
            mainHandler.post { listener.onFinalResult(finalText) }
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
        private const val IDLE_UNLOAD_MS = 180_000L
    }
}
