#define _GNU_SOURCE
#include <jni.h>
#include <android/log.h>
#include <sched.h>
#include <stdio.h>
#include <string.h>
#include <time.h>

#include "tinyasr.h"

#define LOG_TAG "TinyAsrJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

static double monotonic_clock(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double)ts.tv_sec + (double)ts.tv_nsec * 1e-9;
}

static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0, max = 0, big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) break;
        if (fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        fclose(f);
        if (cap[n] > max) max = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (max > 0 && cap[i] * 10 >= max * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof(set), &set);
    }
    return big;
}

static jbyteArray cstr_to_byte_array(JNIEnv *env, const char *s) {
    if (s == NULL) return NULL;
    jsize len = (jsize)strlen(s);
    jbyteArray arr = (*env)->NewByteArray(env, len);
    if (arr == NULL) return NULL;
    if (len > 0) {
        (*env)->SetByteArrayRegion(env, arr, 0, len, (const jbyte *)s);
    }
    return arr;
}

JNIEXPORT jint JNICALL
Java_com_voicegboard_tinyasr_asr_TinyAsrNative_nativePinBigCores(JNIEnv *env, jobject thiz) {
    (void)env;
    (void)thiz;
    int big = pin_to_big_cores();
    LOGI("Pinned worker thread to %d big cores", big);
    return (jint)big;
}

JNIEXPORT jlong JNICALL
Java_com_voicegboard_tinyasr_asr_TinyAsrNative_nativeLoadModel(
        JNIEnv *env, jobject thiz,
        jstring asr_path_j, jstring vad_path_j, jstring para_path_j, jint threads) {
    (void)thiz;
    const char *asr_path = (*env)->GetStringUTFChars(env, asr_path_j, NULL);
    const char *vad_path = (*env)->GetStringUTFChars(env, vad_path_j, NULL);
    const char *para_path = para_path_j ? (*env)->GetStringUTFChars(env, para_path_j, NULL) : NULL;

    char err[512];
    err[0] = '\0';

    tinyasr_models *m = tinyasr_load_file(asr_path, vad_path, err, sizeof(err));
    if (m == NULL) {
        LOGE("tinyasr_load_file failed: %s", err);
    } else {
        if (para_path != NULL && para_path[0] != '\0') {
            char perr[512];
            perr[0] = '\0';
            if (!tinyasr_set_para_file(m, para_path, perr, sizeof(perr))) {
                LOGE("tinyasr_set_para_file failed: %s", perr);
            }
        }
        uint32_t t = (threads > 0) ? (uint32_t)threads : 2;
        tinyasr_set_threads(m, t);
        LOGI("Loaded TinyASR model (%u threads)", t);
    }

    (*env)->ReleaseStringUTFChars(env, asr_path_j, asr_path);
    (*env)->ReleaseStringUTFChars(env, vad_path_j, vad_path);
    if (para_path != NULL) {
        (*env)->ReleaseStringUTFChars(env, para_path_j, para_path);
    }
    return (jlong)(uintptr_t)m;
}

JNIEXPORT void JNICALL
Java_com_voicegboard_tinyasr_asr_TinyAsrNative_nativeFreeModel(JNIEnv *env, jobject thiz, jlong handle) {
    (void)env;
    (void)thiz;
    tinyasr_models *m = (tinyasr_models *)(uintptr_t)handle;
    if (m != NULL) {
        tinyasr_free(m);
    }
}

JNIEXPORT jlong JNICALL
Java_com_voicegboard_tinyasr_asr_TinyAsrNative_nativeSessionNew(
        JNIEnv *env, jobject thiz,
        jlong model_handle, jstring lang_j, jint beam, jboolean low_cpu) {
    (void)thiz;
    const tinyasr_models *m = (const tinyasr_models *)(uintptr_t)model_handle;
    if (m == NULL) return 0;

    const char *lang = (*env)->GetStringUTFChars(env, lang_j, NULL);
    char err[512];
    err[0] = '\0';

    tinyasr_session *s = tinyasr_session_new(
            m, lang, monotonic_clock, (uint32_t)(beam >= 0 ? beam : 4), low_cpu ? 1 : 0, err, sizeof(err));
    if (s == NULL) {
        LOGE("tinyasr_session_new failed: %s", err);
    }
    (*env)->ReleaseStringUTFChars(env, lang_j, lang);
    return (jlong)(uintptr_t)s;
}

JNIEXPORT jbyteArray JNICALL
Java_com_voicegboard_tinyasr_asr_TinyAsrNative_nativeSessionPush(
        JNIEnv *env, jobject thiz,
        jlong session_handle, jfloatArray pcm_j, jint count) {
    (void)thiz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)session_handle;
    if (s == NULL || pcm_j == NULL || count <= 0) return NULL;

    jfloat *pcm = (*env)->GetFloatArrayElements(env, pcm_j, NULL);
    if (pcm == NULL) return NULL;

    const char *json = tinyasr_session_push(s, pcm, (size_t)count);
    jbyteArray out = cstr_to_byte_array(env, json);

    (*env)->ReleaseFloatArrayElements(env, pcm_j, pcm, JNI_ABORT);
    return out;
}

JNIEXPORT jbyteArray JNICALL
Java_com_voicegboard_tinyasr_asr_TinyAsrNative_nativeSessionFinish(
        JNIEnv *env, jobject thiz, jlong session_handle) {
    (void)thiz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)session_handle;
    if (s == NULL) return NULL;

    const char *json = tinyasr_session_finish(s);
    return cstr_to_byte_array(env, json);
}

JNIEXPORT void JNICALL
Java_com_voicegboard_tinyasr_asr_TinyAsrNative_nativeSessionFree(
        JNIEnv *env, jobject thiz, jlong session_handle) {
    (void)env;
    (void)thiz;
    tinyasr_session *s = (tinyasr_session *)(uintptr_t)session_handle;
    if (s != NULL) {
        tinyasr_session_free(s);
    }
}
