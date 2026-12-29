package com.voicegboard.tinyasr.asr

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.PushbackInputStream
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

    private val modelNames = listOf(
        "fa.tzf",
        "en-ru-uk.tzf",
        "silero_vad.onnx",
        "tinylid.bin",
        "tinypar.tpar"
    )

    fun areModelsReady(): Boolean {
        val marker = File(modelsDir, ".ready_v1")
        if (!marker.exists()) return false
        return modelNames.all { dst ->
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

    private fun openModelAsset(name: String): InputStream {
        // Android aapt2 strips ".gz" and decompresses .gz assets automatically;
        // support both uncompressed and gzipped asset names transparently.
        val rawStream = try {
            context.assets.open("models/$name")
        } catch (_: Exception) {
            context.assets.open("models/$name.gz")
        }
        val pb = PushbackInputStream(rawStream, 2)
        val header = ByteArray(2)
        val n = pb.read(header)
        if (n > 0) pb.unread(header, 0, n)
        val isGzip = n == 2 && header[0] == 0x1f.toByte() && header[1] == 0x8b.toByte()
        return if (isGzip) GZIPInputStream(pb, 64 * 1024) else pb
    }

    suspend fun ensureExtracted(onProgress: ((String) -> Unit)? = null): ModelFiles =
        withContext(Dispatchers.IO) {
            extractMutex.withLock {
                if (areModelsReady()) {
                    return@withLock getModelFiles()
                }
                modelsDir.mkdirs()
                val buf = ByteArray(64 * 1024)
                for ((index, name) in modelNames.withIndex()) {
                    val target = File(modelsDir, name)
                    if (target.exists() && target.length() > 0) continue

                    onProgress?.invoke("Preparing $name (${index + 1}/${modelNames.size})...")
                    val tmp = File(modelsDir, "$name.tmp")
                    openModelAsset(name).use { input ->
                        FileOutputStream(tmp).use { out ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                out.write(buf, 0, n)
                            }
                            out.flush()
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
