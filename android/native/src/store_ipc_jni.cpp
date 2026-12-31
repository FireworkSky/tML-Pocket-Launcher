#include <jni.h>

#include <cstdint>
#include <string>

#include "jni_utf8.hpp"

extern "C" {
typedef int (*TmlStoreCancelFn)(void *userdata);
typedef int (*TmlStoreProgressFn)(
    const uint8_t *message, size_t message_len, int32_t progress, void *userdata);
int tml_store_request(
    const char *endpoint,
    const char *secret,
    const char *method,
    const char *transfer_id,
    const uint8_t *params,
    size_t params_len,
    TmlStoreCancelFn cancel_cb,
    void *cancel_ud,
    TmlStoreProgressFn progress_cb,
    void *progress_ud,
    uint8_t **out_data,
    uint32_t *out_len,
    int32_t *out_present,
    char **out_error,
    int32_t *out_kind);
void tml_store_free_bytes(uint8_t *pointer, uint32_t len);
void tml_store_free_text(char *pointer);
}

namespace {
struct CallbackContext {
    JNIEnv *env;
    jobject callbacks;
    jmethodID cancelled;
    jmethodID progress;
};

int cancel_callback(void *userdata) {
    auto *context = static_cast<CallbackContext *>(userdata);
    if (context->env->ExceptionCheck()) return -1;
    const jboolean cancelled =
        context->env->CallBooleanMethod(context->callbacks, context->cancelled);
    if (context->env->ExceptionCheck()) return -1;
    return cancelled == JNI_TRUE ? 0 : 1;
}

int progress_callback(const uint8_t *message, size_t message_len, int32_t progress, void *userdata) {
    auto *context = static_cast<CallbackContext *>(userdata);
    if (context->env->ExceptionCheck()) return -1;
    std::string text(reinterpret_cast<const char *>(message), message_len);
    jstring jmessage = mobile_launcher::jni::utf8_to_jstring(context->env, text.c_str());
    if (jmessage == nullptr) return -1;
    context->env->CallVoidMethod(
        context->callbacks, context->progress, jmessage, static_cast<jint>(progress));
    context->env->DeleteLocalRef(jmessage);
    return context->env->ExceptionCheck() ? -1 : 0;
}

void throw_io_exception(JNIEnv *env, const char *message) {
    mobile_launcher::jni::throw_exception_utf8(
        env, "java/io/IOException", message, "Store operation failed.");
}
}  // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeStoreIpc_nativeRequest(
    JNIEnv *env,
    jobject,
    jstring endpoint,
    jstring secret,
    jstring method,
    jstring transfer_id,
    jbyteArray params,
    jobject callbacks) {
    if (endpoint == nullptr || secret == nullptr || method == nullptr || callbacks == nullptr) {
        throw_io_exception(env, "Invalid store request.");
        return nullptr;
    }
    const std::string endpoint_utf8 = mobile_launcher::jni::jstring_to_utf8(env, endpoint);
    const std::string secret_utf8 = mobile_launcher::jni::jstring_to_utf8(env, secret);
    const std::string method_utf8 = mobile_launcher::jni::jstring_to_utf8(env, method);
    if (endpoint_utf8.empty() || secret_utf8.empty() || method_utf8.empty()) {
        throw_io_exception(env, "Invalid store request.");
        return nullptr;
    }
    std::string transfer_utf8;
    const char *transfer_ptr = nullptr;
    if (transfer_id != nullptr) {
        transfer_utf8 = mobile_launcher::jni::jstring_to_utf8(env, transfer_id);
        if (!transfer_utf8.empty()) transfer_ptr = transfer_utf8.c_str();
    }

    jclass type = env->GetObjectClass(callbacks);
    if (type == nullptr) {
        throw_io_exception(env, "Store callback interface is missing.");
        return nullptr;
    }
    jmethodID cancelled = env->GetMethodID(type, "cancelled", "()Z");
    jmethodID progress = env->GetMethodID(type, "progress", "(Ljava/lang/String;I)V");
    env->DeleteLocalRef(type);
    if (cancelled == nullptr || progress == nullptr) {
        throw_io_exception(env, "Store callback methods are missing.");
        return nullptr;
    }

    jsize params_len = 0;
    jbyte *params_ptr = nullptr;
    if (params != nullptr) {
        params_len = env->GetArrayLength(params);
        if (params_len > 0) {
            params_ptr = env->GetByteArrayElements(params, nullptr);
            if (params_ptr == nullptr) {
                throw_io_exception(env, "Unable to read store request parameters.");
                return nullptr;
            }
        }
    }

    CallbackContext context{env, callbacks, cancelled, progress};
    uint8_t *data = nullptr;
    uint32_t data_len = 0;
    int32_t present = 0;
    char *error = nullptr;
    int32_t kind = 0;
    const int rc = tml_store_request(
        endpoint_utf8.c_str(),
        secret_utf8.c_str(),
        method_utf8.c_str(),
        transfer_ptr,
        reinterpret_cast<const uint8_t *>(params_ptr),
        static_cast<size_t>(params_len),
        cancel_callback,
        &context,
        progress_callback,
        &context,
        &data,
        &data_len,
        &present,
        &error,
        &kind);
    if (params_ptr != nullptr) env->ReleaseByteArrayElements(params, params_ptr, JNI_ABORT);

    if (rc != 0) {
        tml_store_free_bytes(data, data_len);
        if (env->ExceptionCheck()) {
            tml_store_free_text(error);
            return nullptr;
        }
        const char *class_name = "java/io/IOException";
        if (kind == 1) class_name = "java/lang/IllegalStateException";
        else if (kind == 2) class_name = "java/lang/IllegalArgumentException";
        else if (kind == 3) class_name = "java/io/InterruptedIOException";
        mobile_launcher::jni::throw_exception_utf8(
            env, class_name, error, "Store operation failed.");
        tml_store_free_text(error);
        return nullptr;
    }
    tml_store_free_text(error);
    if (present == 0 || data == nullptr) {
        tml_store_free_bytes(data, data_len);
        return nullptr;
    }
    jbyteArray out = env->NewByteArray(static_cast<jsize>(data_len));
    if (out != nullptr) {
        env->SetByteArrayRegion(
            out,
            0,
            static_cast<jsize>(data_len),
            reinterpret_cast<const jbyte *>(data));
    }
    tml_store_free_bytes(data, data_len);
    return out;
}
