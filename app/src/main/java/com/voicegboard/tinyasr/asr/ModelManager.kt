package com.voicegboard.tinyasr.asr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

data class ModelFiles(
    val faModel: File,
    val enModel: File,
    val vadModel: File,
    val lidModel: File,
    val paraModel: File
)

class ModelManager(private val context: Context) {
    private val extractMutex = Mutex()
    private val modelsDir: File = File(context.filesDir, "tinyasr_models_v1")

    private val assetMap = listOf(
        "models/fa.tzf.gz" to "fa.tzf",
        "models/en-ru-uk.tzf.gz" to "en-ru-uk.tzf",
        "models/silero_vad.onnx.gz" to "silero_vad.onnx",
        "models/tinylid.bin.gz" to "tinylid.bin",
        "models/tinypar.tpar.gz" to "tinypar.tpar"
    )

    fun areModelsReady(): Boolean {
        val marker = File(modelsDir, ".ready_v1")
        if (!marker.exists()) return false
        return assetMap.all { (_, dst) ->
            val f = File(modelsDir, dst)
            f.exists() && f.length() > 0
        }
    }

    fun getModelFiles(): ModelFiles = ModelFiles(
        faModel = File(modelsDir, "fa.tzf"),
        enModel = File(modelsDir, "en-ru-uk.tzf"),
        vadModel = File(modelsDir, "silero_vad.onnx"),
        lidModel = File(modelsDir, "tinylid.bin"),
        paraModel = File(modelsDir, "tinypar.tpar")
    )

    suspend fun ensureExtracted(onProgress: ((String) -> Unit)? = null): ModelFiles =
        withContext(Dispatchers.IO) {
            extractMutex.withLock {
                if (areModelsReady()) {
                    return@withLock getModelFiles()
                }
                modelsDir.mkdirs()
                val buf = ByteArray(64 * 1024)
                for ((index, pair) in assetMap.withIndex()) {
                    val (assetPath, dstName) = pair
                    val target = File(modelsDir, dstName)
                    if (target.exists() && target.length() > 0) continue

                    onProgress?.invoke("Unpacking $dstName (${index + 1}/${assetMap.size})...")
                    val tmp = File(modelsDir, "$dstName.tmp")
                    context.assets.open(assetPath).use { raw ->
                        GZIPInputStream(raw, 64 * 1024).use { gz ->
                            FileOutputStream(tmp).use { out ->
                                while (true) {
                                    val n = gz.read(buf)
                                    if (n <= 0) break
                                    out.write(buf, 0, n)
                                }
                                out.flush()
                            }
                        }
                    }
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        tmp.copyTo(target, overwrite = true)
                        tmp.delete()
                    }
                }
                File(modelsDir, ".ready_v1").writeText("ok")
                onProgress?.invoke("Offline models ready")
                getModelFiles()
            }
        }
}
