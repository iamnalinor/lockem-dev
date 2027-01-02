#include "combo.h"

#include <jni.h>
#include <stdint.h>
#include <stdlib.h>

enum {
    JNI_PRESS_STRIDE = 4,
};

static combo_recognizer_t *from_handle(jlong handle) {
    if (handle == 0) {
        return NULL;
    }
    return (combo_recognizer_t *)(uintptr_t)handle;
}

static bool unpack_press(const jint *src, combo_press_t *dst) {
    jint key = src[0];
    jint kind = src[1];
    jint depth = src[2];
    jint with_prev = src[3];

    if (kind != (jint)COMBO_CLICK && kind != (jint)COMBO_HOLD) {
        return false;
    }
    if (depth < 0 || depth > COMBO_MAX_PRESSES) {
        return false;
    }
    dst->key = (int32_t)key;
    dst->kind = (combo_kind_t)kind;
    dst->depth = (uint8_t)depth;
    dst->with_previous = (with_prev != 0);
    return true;
}

static bool unpack_combo(JNIEnv *env, jintArray packed, combo_t *out) {
    *out = (combo_t){0};
    if (packed == NULL) {
        return false;
    }
    jsize total = (*env)->GetArrayLength(env, packed);
    if (total < 0 || (total % JNI_PRESS_STRIDE) != 0) {
        return false;
    }
    jsize count = total / JNI_PRESS_STRIDE;
    if (count > COMBO_MAX_PRESSES) {
        return false;
    }
    if (count == 0) {
        out->len = 0;
        return true;
    }
    jint *elems = (*env)->GetIntArrayElements(env, packed, NULL);
    if (elems == NULL) {
        return false;
    }
    bool ok = true;
    for (jsize i = 0; i < count; i++) {
        size_t offset = (size_t)i * (size_t)JNI_PRESS_STRIDE;
        if (!unpack_press(&elems[offset], &out->presses[i])) {
            ok = false;
            break;
        }
    }
    (*env)->ReleaseIntArrayElements(env, packed, elems, JNI_ABORT);
    if (!ok) {
        return false;
    }
    out->len = (uint8_t)count;
    return true;
}

static jintArray pack_combo(JNIEnv *env, const combo_t *combo) {
    jsize total = (jsize)combo->len * JNI_PRESS_STRIDE;
    jintArray out = (*env)->NewIntArray(env, total);
    if (out == NULL) {
        return NULL;
    }
    if (combo->len == 0) {
        return out;
    }
    jint buf[COMBO_MAX_PRESSES * JNI_PRESS_STRIDE];
    for (uint8_t i = 0; i < combo->len; i++) {
        size_t base = (size_t)i * (size_t)JNI_PRESS_STRIDE;
        buf[base + 0] = (jint)combo->presses[i].key;
        buf[base + 1] = (jint)combo->presses[i].kind;
        buf[base + 2] = (jint)combo->presses[i].depth;
        buf[base + 3] = combo->presses[i].with_previous ? 1 : 0;
    }
    (*env)->SetIntArrayRegion(env, out, 0, total, buf);
    return out;
}

JNIEXPORT jlong JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_create(JNIEnv *env,
                                                                          jobject thiz) {
    (void)env;
    (void)thiz;
    combo_recognizer_t *r = (combo_recognizer_t *)calloc(1, sizeof(*r));
    if (r == NULL) {
        return 0;
    }
    combo_recognizer_init(r);
    return (jlong)(uintptr_t)r;
}

JNIEXPORT void JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_destroy(JNIEnv *env, jobject thiz,
                                                                          jlong handle) {
    (void)env;
    (void)thiz;
    combo_recognizer_t *r = from_handle(handle);
    free(r);
}

JNIEXPORT void JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_reset(JNIEnv *env, jobject thiz,
                                                                        jlong handle) {
    (void)env;
    (void)thiz;
    combo_recognizer_t *r = from_handle(handle);
    if (r != NULL) {
        combo_recognizer_reset(r);
    }
}

JNIEXPORT void JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_setTarget(JNIEnv *env,
                                                                            jobject thiz,
                                                                            jlong handle,
                                                                            jintArray packed) {
    (void)thiz;
    combo_recognizer_t *r = from_handle(handle);
    if (r == NULL) {
        return;
    }
    if (packed == NULL) {
        combo_recognizer_set_target(r, NULL);
        return;
    }
    combo_t target;
    if (!unpack_combo(env, packed, &target)) {
        combo_recognizer_set_target(r, NULL);
        return;
    }
    combo_recognizer_set_target(r, &target);
}

JNIEXPORT void JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_startRecording(JNIEnv *env,
                                                                                 jobject thiz,
                                                                                 jlong handle) {
    (void)env;
    (void)thiz;
    combo_recognizer_t *r = from_handle(handle);
    if (r != NULL) {
        combo_recognizer_start_recording(r);
    }
}

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- fixed JNI signature */
JNIEXPORT jint JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_feed(JNIEnv *env, jobject thiz,
                                                                       jlong handle, jlong time_ms,
                                                                       jint key_code,
                                                                       jboolean is_down) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    (void)env;
    (void)thiz;
    combo_recognizer_t *r = from_handle(handle);
    if (r == NULL) {
        return (jint)COMBO_EVENT_NONE;
    }
    combo_event_t ev =
        combo_recognizer_feed(r, (int64_t)time_ms, (int32_t)key_code, is_down != JNI_FALSE);
    return (jint)ev;
}

JNIEXPORT jintArray JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_recorded(JNIEnv *env,
                                                                                jobject thiz,
                                                                                jlong handle) {
    (void)thiz;
    combo_recognizer_t *r = from_handle(handle);
    combo_t out = {0};
    if (r != NULL) {
        combo_recognizer_recorded(r, &out);
    }
    return pack_combo(env, &out);
}

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- fixed JNI signature */
JNIEXPORT jintArray JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_parse(JNIEnv *env,
                                                                             jobject thiz,
                                                                             jstring text) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    (void)thiz;
    if (text == NULL) {
        return NULL;
    }
    jsize char_len = (*env)->GetStringLength(env, text);
    if (char_len <= 0 || char_len >= COMBO_TEXT_MAX) {
        return NULL;
    }
    jsize utf_len = (*env)->GetStringUTFLength(env, text);
    if (utf_len <= 0 || utf_len >= COMBO_TEXT_MAX) {
        return NULL;
    }
    const char *chars = (*env)->GetStringUTFChars(env, text, NULL);
    if (chars == NULL) {
        return NULL;
    }
    combo_t parsed;
    bool ok = combo_parse(chars, (size_t)utf_len, &parsed);
    (*env)->ReleaseStringUTFChars(env, text, chars);
    if (!ok) {
        return NULL;
    }
    return pack_combo(env, &parsed);
}

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- fixed JNI signature */
JNIEXPORT jstring JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_format(JNIEnv *env,
                                                                            jobject thiz,
                                                                            jintArray packed) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    (void)thiz;
    combo_t combo;
    if (!unpack_combo(env, packed, &combo)) {
        return NULL;
    }
    char buf[COMBO_TEXT_MAX];
    int written = combo_format(&combo, buf, sizeof(buf));
    if (written < 0) {
        return NULL;
    }
    return (*env)->NewStringUTF(env, buf);
}

/* NOLINTBEGIN(bugprone-easily-swappable-parameters) -- fixed JNI signature */
JNIEXPORT jint JNICALL Java_dev_nalinor_lockem_daemon_ComboNative_validate(JNIEnv *env,
                                                                           jobject thiz,
                                                                           jintArray packed) {
    /* NOLINTEND(bugprone-easily-swappable-parameters) */
    (void)thiz;
    if (packed == NULL) {
        return (jint)combo_validate_presses(NULL, 0);
    }
    jsize total = (*env)->GetArrayLength(env, packed);
    if (total <= 0 || (total % JNI_PRESS_STRIDE) != 0) {
        return (jint)combo_validate_presses(NULL, 0);
    }
    size_t count = (size_t)(total / JNI_PRESS_STRIDE);
    jint *elems = (*env)->GetIntArrayElements(env, packed, NULL);
    if (elems == NULL) {
        return (jint)combo_validate_presses(NULL, 0);
    }
    combo_press_t *presses = (combo_press_t *)calloc(count, sizeof(*presses));
    if (presses == NULL) {
        (*env)->ReleaseIntArrayElements(env, packed, elems, JNI_ABORT);
        return (jint)COMBO_ERR_TOO_LONG;
    }
    bool ok = true;
    for (size_t i = 0; i < count; i++) {
        if (!unpack_press(&elems[i * (size_t)JNI_PRESS_STRIDE], &presses[i])) {
            ok = false;
            break;
        }
    }
    (*env)->ReleaseIntArrayElements(env, packed, elems, JNI_ABORT);
    uint32_t result;
    if (ok) {
        result = combo_validate_presses(presses, count);
    } else {
        result = COMBO_ERR_INVALID;
        if (count < COMBO_MIN_PRESSES) {
            result |= COMBO_ERR_TOO_SHORT;
        }
        if (count > COMBO_MAX_PRESSES) {
            result |= COMBO_ERR_TOO_LONG;
        }
    }
    free(presses);
    return (jint)result;
}
