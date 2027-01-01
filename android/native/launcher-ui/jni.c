#include <android/native_window_jni.h>
#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

extern void *tml_ui_create(float density);
extern void tml_ui_destroy(void *engine);
extern int32_t tml_ui_set_window(void *engine, void *native_window);
extern int32_t tml_ui_set_wallpaper(void *engine, uint32_t texture, float aspect, const float *transform);
extern void tml_ui_resize(void *engine, int32_t width, int32_t height, float density);
extern void tml_ui_upload_icon(void *engine, uint8_t icon_id, int32_t width, int32_t height, const uint8_t *rgba, int32_t len);
extern void tml_ui_upload_thumb(void *engine, uint64_t thumb_id, int32_t width, int32_t height, const uint8_t *rgba, int32_t len);
extern int32_t tml_ui_upload_icon_argb(void *engine, uint8_t icon_id, int32_t width, int32_t height, const uint32_t *argb, int32_t len, int32_t pure_white_alpha);
extern int32_t tml_ui_upload_thumb_argb(void *engine, uint64_t thumb_id, int32_t width, int32_t height, const uint32_t *argb, int32_t len, int32_t pure_white_alpha);
extern int32_t tml_ui_set_state(void *engine, const uint8_t *data, int32_t len);
extern int32_t tml_ui_set_toast(void *engine, const uint8_t *text, int32_t len);
extern int32_t tml_ui_set_progress(
    void *engine,
    int32_t progress,
    const uint8_t *status,
    int32_t status_len,
    const uint8_t *detail,
    int32_t detail_len);
extern int32_t tml_ui_set_download_progress(void *engine, const uint8_t *data, int32_t len);
extern void tml_ui_touch(void *engine, int32_t action, float x, float y);
extern int32_t tml_ui_back(void *engine);
extern int32_t tml_ui_prepare_frame(void *engine, float dt_secs);
extern int32_t tml_ui_needs_redraw(void *engine);
extern void tml_ui_render_frame(void *engine, int32_t rebuild_layout);
extern int32_t tml_ui_poll_text_requests(
    void *engine, uint8_t *out_buf, int32_t capacity, int32_t max_requests);
extern void tml_ui_upload_text_glyphs(void *engine, const uint8_t *data, int32_t len);
extern int32_t tml_ui_poll_action(void *engine, uint8_t *out_buf, int32_t capacity);

#define TML_UI_JNI(ret, name) \
    JNIEXPORT ret JNICALL Java_app_com_tmlpocket_feature_launcher_ui_RustUiBridge_##name

TML_UI_JNI(jlong, nativeCreate)(JNIEnv *env, jclass cls, jfloat density) {
    (void)env;
    (void)cls;
    return (jlong)(uintptr_t)tml_ui_create(density);
}

TML_UI_JNI(void, nativeDestroy)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    if (handle != 0) {
        tml_ui_destroy((void *)(uintptr_t)handle);
    }
}

TML_UI_JNI(jboolean, nativeSetSurface)(JNIEnv *env, jclass cls, jlong handle, jobject surface) {
    (void)cls;
    if (handle == 0) {
        return JNI_FALSE;
    }
    ANativeWindow *win = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
    return tml_ui_set_window((void *)(uintptr_t)handle, (void *)win) != 0 ? JNI_TRUE : JNI_FALSE;
}

TML_UI_JNI(jboolean, nativeSetWallpaper)(JNIEnv *env, jclass cls, jlong handle, jint texture, jfloat aspect, jfloatArray matrix) {
    (void)cls;
    if (handle == 0) {
        return JNI_FALSE;
    }
    jfloat transform[16];
    if (texture != 0) {
        if (!matrix || (*env)->GetArrayLength(env, matrix) != 16) return JNI_FALSE;
        (*env)->GetFloatArrayRegion(env, matrix, 0, 16, transform);
        if ((*env)->ExceptionCheck(env)) return JNI_FALSE;
    }
    return tml_ui_set_wallpaper((void *)(uintptr_t)handle, (uint32_t)texture, aspect, texture ? transform : NULL)
        ? JNI_TRUE : JNI_FALSE;
}

TML_UI_JNI(void, nativeResize)(JNIEnv *env, jclass cls, jlong handle, jint width, jint height, jfloat density) {
    (void)env;
    (void)cls;
    if (handle != 0) {
        tml_ui_resize((void *)(uintptr_t)handle, width, height, density);
    }
}

TML_UI_JNI(void, nativeUploadIcon)(JNIEnv *env, jclass cls, jlong handle, jint icon_id, jint width, jint height, jbyteArray rgba) {
    (void)cls;
    if (handle == 0 || rgba == NULL) {
        return;
    }
    jsize len = (*env)->GetArrayLength(env, rgba);
    if (len <= 0) {
        return;
    }
    jbyte *ptr = (*env)->GetByteArrayElements(env, rgba, NULL);
    if (ptr != NULL) {
        tml_ui_upload_icon((void *)(uintptr_t)handle, (uint8_t)icon_id, width, height, (const uint8_t *)ptr, (int32_t)len);
        (*env)->ReleaseByteArrayElements(env, rgba, ptr, JNI_ABORT);
    }
}

TML_UI_JNI(void, nativeUploadThumb)(JNIEnv *env, jclass cls, jlong handle, jlong thumb_id, jint width, jint height, jbyteArray rgba) {
    (void)cls;
    if (handle == 0 || thumb_id == 0 || rgba == NULL) {
        return;
    }
    jsize len = (*env)->GetArrayLength(env, rgba);
    if (len <= 0) {
        return;
    }
    jbyte *ptr = (*env)->GetByteArrayElements(env, rgba, NULL);
    if (ptr != NULL) {
        tml_ui_upload_thumb((void *)(uintptr_t)handle, (uint64_t)thumb_id, width, height, (const uint8_t *)ptr, (int32_t)len);
        (*env)->ReleaseByteArrayElements(env, rgba, ptr, JNI_ABORT);
    }
}

TML_UI_JNI(void, nativeUploadIconArgb)(JNIEnv *env, jclass cls, jlong handle, jint icon_id, jint width, jint height, jintArray argb, jboolean pure_white_alpha) {
    (void)cls;
    if (handle == 0 || argb == NULL) return;
    jsize len = (*env)->GetArrayLength(env, argb);
    if (len <= 0) return;
    jint *ptr = (*env)->GetIntArrayElements(env, argb, NULL);
    if (ptr != NULL) {
        tml_ui_upload_icon_argb((void *)(uintptr_t)handle, (uint8_t)icon_id, width, height, (const uint32_t *)ptr, (int32_t)len, pure_white_alpha ? 1 : 0);
        (*env)->ReleaseIntArrayElements(env, argb, ptr, JNI_ABORT);
    }
}

TML_UI_JNI(void, nativeUploadThumbArgb)(JNIEnv *env, jclass cls, jlong handle, jlong thumb_id, jint width, jint height, jintArray argb, jboolean pure_white_alpha) {
    (void)cls;
    if (handle == 0 || thumb_id == 0 || argb == NULL) return;
    jsize len = (*env)->GetArrayLength(env, argb);
    if (len <= 0) return;
    jint *ptr = (*env)->GetIntArrayElements(env, argb, NULL);
    if (ptr != NULL) {
        tml_ui_upload_thumb_argb((void *)(uintptr_t)handle, (uint64_t)thumb_id, width, height, (const uint32_t *)ptr, (int32_t)len, pure_white_alpha ? 1 : 0);
        (*env)->ReleaseIntArrayElements(env, argb, ptr, JNI_ABORT);
    }
}

TML_UI_JNI(jboolean, nativeSetState)(JNIEnv *env, jclass cls, jlong handle, jbyteArray state_bytes) {
    (void)cls;
    if (handle == 0 || state_bytes == NULL) {
        return JNI_FALSE;
    }
    jsize len = (*env)->GetArrayLength(env, state_bytes);
    if (len <= 0) {
        return JNI_FALSE;
    }
    jbyte *ptr = (*env)->GetByteArrayElements(env, state_bytes, NULL);
    jboolean ok = JNI_FALSE;
    if (ptr != NULL) {
        ok = tml_ui_set_state((void *)(uintptr_t)handle, (const uint8_t *)ptr, (int32_t)len) != 0 ? JNI_TRUE : JNI_FALSE;
        (*env)->ReleaseByteArrayElements(env, state_bytes, ptr, JNI_ABORT);
    }
    return ok;
}

TML_UI_JNI(jboolean, nativeSetToast)(JNIEnv *env, jclass cls, jlong handle, jbyteArray text) {
    (void)cls;
    if (handle == 0) {
        return JNI_FALSE;
    }
    jsize len = text ? (*env)->GetArrayLength(env, text) : 0;
    jbyte *ptr = len > 0 ? (*env)->GetByteArrayElements(env, text, NULL) : NULL;
    jboolean ok = tml_ui_set_toast(
        (void *)(uintptr_t)handle,
        (const uint8_t *)ptr,
        ptr ? (int32_t)len : 0) != 0 ? JNI_TRUE : JNI_FALSE;
    if (ptr != NULL) {
        (*env)->ReleaseByteArrayElements(env, text, ptr, JNI_ABORT);
    }
    return ok;
}

TML_UI_JNI(jboolean, nativeSetProgress)(
    JNIEnv *env,
    jclass cls,
    jlong handle,
    jint progress,
    jbyteArray status,
    jbyteArray detail) {
    (void)cls;
    if (handle == 0) {
        return JNI_FALSE;
    }
    jsize status_len = status ? (*env)->GetArrayLength(env, status) : 0;
    jsize detail_len = detail ? (*env)->GetArrayLength(env, detail) : 0;
    jbyte *status_ptr = status_len > 0 ? (*env)->GetByteArrayElements(env, status, NULL) : NULL;
    jbyte *detail_ptr = detail_len > 0 ? (*env)->GetByteArrayElements(env, detail, NULL) : NULL;
    jboolean ok = tml_ui_set_progress(
        (void *)(uintptr_t)handle,
        progress,
        (const uint8_t *)status_ptr,
        status_ptr ? (int32_t)status_len : 0,
        (const uint8_t *)detail_ptr,
        detail_ptr ? (int32_t)detail_len : 0) != 0 ? JNI_TRUE : JNI_FALSE;
    if (status_ptr != NULL) {
        (*env)->ReleaseByteArrayElements(env, status, status_ptr, JNI_ABORT);
    }
    if (detail_ptr != NULL) {
        (*env)->ReleaseByteArrayElements(env, detail, detail_ptr, JNI_ABORT);
    }
    return ok;
}

TML_UI_JNI(jboolean, nativeSetDownloadProgress)(JNIEnv *env, jclass cls, jlong handle, jbyteArray batch) {
    (void)cls;
    if (handle == 0 || batch == NULL) {
        return JNI_FALSE;
    }
    jsize len = (*env)->GetArrayLength(env, batch);
    jbyte *ptr = len > 0 ? (*env)->GetByteArrayElements(env, batch, NULL) : NULL;
    jboolean ok = tml_ui_set_download_progress(
        (void *)(uintptr_t)handle,
        (const uint8_t *)ptr,
        (int32_t)len) != 0 ? JNI_TRUE : JNI_FALSE;
    if (ptr != NULL) {
        (*env)->ReleaseByteArrayElements(env, batch, ptr, JNI_ABORT);
    }
    return ok;
}

TML_UI_JNI(void, nativeTouch)(JNIEnv *env, jclass cls, jlong handle, jint action, jfloat x, jfloat y) {
    (void)env;
    (void)cls;
    if (handle != 0) {
        tml_ui_touch((void *)(uintptr_t)handle, action, x, y);
    }
}

TML_UI_JNI(jboolean, nativeBack)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    if (handle == 0) {
        return JNI_FALSE;
    }
    return tml_ui_back((void *)(uintptr_t)handle) != 0 ? JNI_TRUE : JNI_FALSE;
}

TML_UI_JNI(jboolean, nativePrepareFrame)(JNIEnv *env, jclass cls, jlong handle, jfloat dt_secs) {
    (void)env;
    (void)cls;
    if (handle == 0) {
        return JNI_FALSE;
    }
    return tml_ui_prepare_frame((void *)(uintptr_t)handle, dt_secs) != 0 ? JNI_TRUE : JNI_FALSE;
}

TML_UI_JNI(jboolean, nativeNeedsRedraw)(JNIEnv *env, jclass cls, jlong handle) {
    (void)env;
    (void)cls;
    if (handle == 0) {
        return JNI_FALSE;
    }
    return tml_ui_needs_redraw((void *)(uintptr_t)handle) != 0 ? JNI_TRUE : JNI_FALSE;
}

TML_UI_JNI(void, nativeRenderFrame)(JNIEnv *env, jclass cls, jlong handle, jboolean rebuild_layout) {
    (void)env;
    (void)cls;
    if (handle != 0) {
        tml_ui_render_frame((void *)(uintptr_t)handle, rebuild_layout ? 1 : 0);
    }
}

TML_UI_JNI(jbyteArray, nativePollTextRequests)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    if (handle == 0) {
        return NULL;
    }
    const int32_t capacity = 65536;
    // Reused per thread; avoids a 64 KiB malloc/free pair on every text poll.
    static __thread uint8_t tls_poll_buf[65536];
    uint8_t *buf = tls_poll_buf;
    const int32_t n =
        tml_ui_poll_text_requests((void *)(uintptr_t)handle, buf, capacity, 256);
    if (n <= 0 || n > capacity) {
        return NULL;
    }
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out != NULL) {
        (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)buf);
    }
    return out;
}

TML_UI_JNI(void, nativeUploadTextGlyphs)(JNIEnv *env, jclass cls, jlong handle, jbyteArray packed) {
    (void)cls;
    if (handle == 0 || packed == NULL) {
        return;
    }
    const jsize len = (*env)->GetArrayLength(env, packed);
    if (len <= 0) {
        return;
    }
    jbyte *ptr = (*env)->GetByteArrayElements(env, packed, NULL);
    if (ptr != NULL) {
        tml_ui_upload_text_glyphs(
            (void *)(uintptr_t)handle, (const uint8_t *)ptr, (int32_t)len);
        (*env)->ReleaseByteArrayElements(env, packed, ptr, JNI_ABORT);
    }
}

TML_UI_JNI(jbyteArray, nativePollAction)(JNIEnv *env, jclass cls, jlong handle) {
    (void)cls;
    if (handle == 0) {
        return NULL;
    }
    uint8_t buf[4096];
    int32_t n = tml_ui_poll_action((void *)(uintptr_t)handle, buf, (int32_t)sizeof(buf));
    if (n <= 0 || n > (int32_t)sizeof(buf)) {
        return NULL;
    }
    jbyteArray out = (*env)->NewByteArray(env, n);
    if (out != NULL) {
        (*env)->SetByteArrayRegion(env, out, 0, n, (const jbyte *)buf);
    }
    return out;
}
