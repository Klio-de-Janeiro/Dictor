#include <jni.h>
#include <stdint.h>
#include <string.h>
#include "tinyasr.h"

static void fail(JNIEnv *env, const char *detail) {
    if ((*env)->ExceptionCheck(env)) return;
    jclass type = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (type) (*env)->ThrowNew(env, type, *detail ? detail : "TinyASR failed");
}

JNIEXPORT jlong JNICALL Java_dev_klio_dictor_TinyAsr_load(
        JNIEnv *env, jobject self, jstring model_path, jstring vad_path) {
    const char *model = (*env)->GetStringUTFChars(env, model_path, NULL);
    if (!model) return 0;
    const char *vad = (*env)->GetStringUTFChars(env, vad_path, NULL);
    char error[512] = {0};
    tinyasr_models *handle = vad ? tinyasr_load_file(model, vad, error, sizeof(error)) : NULL;
    if (vad) (*env)->ReleaseStringUTFChars(env, vad_path, vad);
    (*env)->ReleaseStringUTFChars(env, model_path, model);
    if (!handle) fail(env, error);
    return (jlong)(intptr_t)handle;
}

JNIEXPORT void JNICALL Java_dev_klio_dictor_TinyAsr_freeModel(JNIEnv *env, jobject self, jlong model) {
    tinyasr_free((tinyasr_models *)(intptr_t)model);
}

JNIEXPORT jlong JNICALL Java_dev_klio_dictor_TinyAsr_start(
        JNIEnv *env, jobject self, jlong model, jstring language) {
    const char *lang = (*env)->GetStringUTFChars(env, language, NULL);
    if (!lang) return 0;
    char error[512] = {0};
    tinyasr_session *session = tinyasr_session_new((tinyasr_models *)(intptr_t)model,
                                                   lang, NULL, 4, 0, error, sizeof(error));
    (*env)->ReleaseStringUTFChars(env, language, lang);
    if (!session) fail(env, error);
    return (jlong)(intptr_t)session;
}

static jbyteArray utf8(JNIEnv *env, const char *json) {
    if (!json) {
        fail(env, "TinyASR returned no result");
        return NULL;
    }
    const jsize size = (jsize)strlen(json);
    jbyteArray bytes = (*env)->NewByteArray(env, size);
    if (bytes) (*env)->SetByteArrayRegion(env, bytes, 0, size, (const jbyte *)json);
    return bytes;
}

JNIEXPORT jbyteArray JNICALL Java_dev_klio_dictor_TinyAsr_push(
        JNIEnv *env, jobject self, jlong session, jfloatArray pcm, jint count) {
    jfloat *samples = (*env)->GetFloatArrayElements(env, pcm, NULL);
    if (!samples) return NULL;
    const char *json = tinyasr_session_push((tinyasr_session *)(intptr_t)session, samples, (size_t)count);
    (*env)->ReleaseFloatArrayElements(env, pcm, samples, JNI_ABORT);
    return utf8(env, json);
}

JNIEXPORT jbyteArray JNICALL Java_dev_klio_dictor_TinyAsr_finish(JNIEnv *env, jobject self, jlong session) {
    return utf8(env, tinyasr_session_finish((tinyasr_session *)(intptr_t)session));
}

JNIEXPORT void JNICALL Java_dev_klio_dictor_TinyAsr_freeSession(JNIEnv *env, jobject self, jlong session) {
    tinyasr_session_free((tinyasr_session *)(intptr_t)session);
}
