package com.voicegboard.tinyasr.asr

object TinyAsrNative {
    init {
        System.loadLibrary("tinyasr_jni")
    }

    external fun nativePinBigCores(): Int
    external fun nativeVersion(): Int

    external fun nativeLoadModel(
        asrPath: String,
        vadPath: String,
        paraPath: String?,
        threads: Int
    ): Long

    external fun nativeFreeModel(handle: Long)

    external fun nativeSessionNew(
        modelHandle: Long,
        lang: String,
        beam: Int,
        lowCpu: Boolean
    ): Long

    external fun nativeSessionPush(
        sessionHandle: Long,
        pcm: FloatArray,
        count: Int
    ): ByteArray?

    external fun nativeSessionFinish(sessionHandle: Long): ByteArray?
    external fun nativeSessionFree(sessionHandle: Long)

    external fun nativeTranscribeBuffer(
        modelHandle: Long,
        lang: String,
        pcm: FloatArray,
        count: Int,
        beam: Int
    ): ByteArray?

    external fun nativeLoadLid(
        lidPath: String,
        vadPath: String,
        threads: Int
    ): Long

    external fun nativeDetectLang(
        lidHandle: Long,
        pcm: FloatArray,
        count: Int,
        candidates: String
    ): String?

    external fun nativeFreeLid(handle: Long)
}
