#include <jni.h>
#include <lz4.h>
#include "../include/jni_utf8.hpp"

extern "C" {
typedef int (*RsProgressFn)(const char *stage, int current, int total, void *userdata);
int rs_terraria_convert(
    const char *workspace,
    const char *output,
    int mode,
    RsProgressFn progress_cb,
    void *userdata,
    char **out_report,
    char **out_error);
void rs_terraria_free_string(char *ptr);
int rs_converter_load_sprite(
    const char *content,
    const char *cache,
    const char *name,
    int max_width,
    int max_rows,
    int strip_world_frame,
    int *out_width,
    int *out_height,
    uint32_t **out_pixels);
int rs_converter_decode_raw_image(
    const char *path,
    int max_width,
    int max_height,
    int max_pixels,
    int max_file_bytes,
    int strip_world_frame,
    int *out_width,
    int *out_height,
    uint32_t **out_pixels);
void rs_converter_free_u32(uint32_t *ptr, size_t len);
int rs_converter_write_xnb_rgba(
    const char *path,
    int width,
    int height,
    const uint32_t *argb,
    int argb_len,
    char **out_error);
int rs_converter_verify_texture_index(
    const char *workspace,
    const char *index,
    const char *pack,
    char **out_error);
int rs_converter_extract_zip_entry(
    const char *archive,
    const char *entry,
    const char *destination,
    uint64_t max_bytes,
    int current,
    int total,
    RsProgressFn progress_cb,
    void *userdata,
    char **out_error);
}

namespace {
struct JniProgressCtx {
    JNIEnv *env;
    jobject callback;
    jmethodID update;
};

int jni_progress_cb(const char *stage, int current, int total, void *userdata)
{
    auto *ctx = static_cast<JniProgressCtx *>(userdata);
    jstring label = mobile_launcher::jni::utf8_to_jstring(ctx->env, stage ? stage : "");
    if (label == nullptr) {
        return -1;
    }
    const jboolean active = ctx->env->CallBooleanMethod(ctx->callback, ctx->update, label, current, total);
    ctx->env->DeleteLocalRef(label);
    if (ctx->env->ExceptionCheck()) {
        return -1;
    }
    return active != JNI_FALSE ? 1 : 0;
}

void throw_io_exception(JNIEnv *env, const char *message)
{
    mobile_launcher::jni::throw_exception_utf8(
        env, "java/io/IOException", message, "Mobile Terraria conversion failed");
}

jintArray pixels_to_array(JNIEnv *env, const uint32_t *pixels, int width, int height, jintArray out_size)
{
    if (pixels == nullptr || width <= 0 || height <= 0) {
        if (pixels != nullptr) rs_converter_free_u32(const_cast<uint32_t *>(pixels), 0);
        return nullptr;
    }
    const size_t count = static_cast<size_t>(width) * static_cast<size_t>(height);
    jintArray result = nullptr;
    if (count <= static_cast<size_t>(INT32_MAX)) {
        result = env->NewIntArray(static_cast<jsize>(count));
        if (result != nullptr) {
            env->SetIntArrayRegion(result, 0, static_cast<jsize>(count),
                reinterpret_cast<const jint *>(pixels));
        }
    }
    rs_converter_free_u32(const_cast<uint32_t *>(pixels), count);
    if (result != nullptr && out_size != nullptr && env->GetArrayLength(out_size) >= 2) {
        jint size[2] = {width, height};
        env->SetIntArrayRegion(out_size, 0, 2, size);
    }
    return result;
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_convertNative(
    JNIEnv *env, jobject, jstring workspace, jstring output, jobject callback, jint mode)
{
    if (workspace == nullptr || output == nullptr || callback == nullptr) {
        throw_io_exception(env, "Unable to read converter path");
        return nullptr;
    }
    jclass type = env->GetObjectClass(callback);
    if (type == nullptr) {
        throw_io_exception(env, "Mobile conversion progress method is missing");
        return nullptr;
    }
    jmethodID update = env->GetMethodID(type, "update", "(Ljava/lang/String;II)Z");
    env->DeleteLocalRef(type);
    if (update == nullptr) {
        throw_io_exception(env, "Mobile conversion progress method is missing");
        return nullptr;
    }

    const std::string ws_utf8 = mobile_launcher::jni::jstring_to_utf8(env, workspace);
    if (ws_utf8.empty()) {
        throw_io_exception(env, "Unable to read converter path");
        return nullptr;
    }
    const std::string out_utf8 = mobile_launcher::jni::jstring_to_utf8(env, output);
    if (out_utf8.empty()) {
        throw_io_exception(env, "Unable to read converter path");
        return nullptr;
    }

    JniProgressCtx ctx{env, callback, update};
    char *report = nullptr;
    char *error = nullptr;
    const int rc = rs_terraria_convert(ws_utf8.c_str(), out_utf8.c_str(), mode, jni_progress_cb, &ctx, &report, &error);

    if (rc != 0) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
        rs_terraria_free_string(report);
        return nullptr;
    }

    jstring result = mobile_launcher::jni::utf8_to_jstring(env, report ? report : "");
    rs_terraria_free_string(report);
    rs_terraria_free_string(error);
    return result;
}

extern "C" JNIEXPORT jintArray JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_loadSpriteNative(
    JNIEnv *env, jobject, jstring content, jstring cache, jstring name, jint max_width, jint max_rows,
    jboolean strip_world_frame, jintArray out_size)
{
    if (name == nullptr) return nullptr;
    const std::string name_utf8 = mobile_launcher::jni::jstring_to_utf8(env, name);
    if (name_utf8.empty()) return nullptr;
    std::string content_utf8;
    std::string cache_utf8;
    const char *content_ptr = nullptr;
    const char *cache_ptr = nullptr;
    if (content != nullptr) {
        content_utf8 = mobile_launcher::jni::jstring_to_utf8(env, content);
        if (content_utf8.empty()) return nullptr;
        content_ptr = content_utf8.c_str();
    }
    if (cache != nullptr) {
        cache_utf8 = mobile_launcher::jni::jstring_to_utf8(env, cache);
        if (cache_utf8.empty()) return nullptr;
        cache_ptr = cache_utf8.c_str();
    }
    int width = 0;
    int height = 0;
    uint32_t *pixels = nullptr;
    const int found = rs_converter_load_sprite(
        content_ptr, cache_ptr, name_utf8.c_str(), max_width, max_rows,
        strip_world_frame ? 1 : 0, &width, &height, &pixels);
    if (found <= 0) return nullptr;
    return pixels_to_array(env, pixels, width, height, out_size);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_decodeRawImageNative(
    JNIEnv *env, jobject, jstring path, jint max_width, jint max_height, jint max_pixels,
    jint max_file_bytes, jboolean strip_world_frame, jintArray out_size)
{
    if (path == nullptr) return nullptr;
    const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
    if (path_utf8.empty()) return nullptr;
    int width = 0;
    int height = 0;
    uint32_t *pixels = nullptr;
    const int found = rs_converter_decode_raw_image(
        path_utf8.c_str(), max_width, max_height, max_pixels, max_file_bytes,
        strip_world_frame ? 1 : 0, &width, &height, &pixels);
    if (found <= 0) return nullptr;
    return pixels_to_array(env, pixels, width, height, out_size);
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_writeXnbRgbaNative(
    JNIEnv *env, jobject, jstring path, jint width, jint height, jintArray argb)
{
    if (path == nullptr || argb == nullptr) {
        throw_io_exception(env, "Invalid XNB output arguments");
        return;
    }
    const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
    if (path_utf8.empty()) {
        throw_io_exception(env, "Unable to read converter path");
        return;
    }
    const jsize len = env->GetArrayLength(argb);
    if (len <= 0) {
        throw_io_exception(env, "Invalid ARGB pixel buffer");
        return;
    }
    jint *pixels = env->GetIntArrayElements(argb, nullptr);
    if (pixels == nullptr) {
        throw_io_exception(env, "Unable to read ARGB pixel buffer");
        return;
    }
    char *error = nullptr;
    const int rc = rs_converter_write_xnb_rgba(
        path_utf8.c_str(), width, height, reinterpret_cast<const uint32_t *>(pixels), len, &error);
    env->ReleaseIntArrayElements(argb, pixels, JNI_ABORT);
    if (rc != 0) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_verifyTextureIndexNative(
    JNIEnv *env, jobject, jstring workspace, jstring index, jstring pack)
{
    if (workspace == nullptr || index == nullptr || pack == nullptr) {
        throw_io_exception(env, "Unable to read converter path");
        return;
    }
    const std::string workspace_utf8 = mobile_launcher::jni::jstring_to_utf8(env, workspace);
    const std::string index_utf8 = mobile_launcher::jni::jstring_to_utf8(env, index);
    const std::string pack_utf8 = mobile_launcher::jni::jstring_to_utf8(env, pack);
    if (workspace_utf8.empty() || index_utf8.empty() || pack_utf8.empty()) {
        throw_io_exception(env, "Unable to read converter path");
        return;
    }
    char *error = nullptr;
    const int rc = rs_converter_verify_texture_index(
        workspace_utf8.c_str(), index_utf8.c_str(), pack_utf8.c_str(), &error);
    if (rc != 0) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
    }
}

extern "C" JNIEXPORT jint JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_extractZipEntryNative(
    JNIEnv *env, jobject, jstring archive, jstring entry, jstring destination, jlong max_bytes,
    jint current, jint total, jobject callback)
{
    if (archive == nullptr || entry == nullptr || destination == nullptr || callback == nullptr) {
        throw_io_exception(env, "Invalid ZIP extraction arguments");
        return -1;
    }
    const std::string archive_utf8 = mobile_launcher::jni::jstring_to_utf8(env, archive);
    const std::string entry_utf8 = mobile_launcher::jni::jstring_to_utf8(env, entry);
    const std::string destination_utf8 = mobile_launcher::jni::jstring_to_utf8(env, destination);
    if (archive_utf8.empty() || entry_utf8.empty() || destination_utf8.empty()) {
        throw_io_exception(env, "Unable to read converter path");
        return -1;
    }
    jclass type = env->GetObjectClass(callback);
    if (type == nullptr) {
        throw_io_exception(env, "Mobile conversion progress method is missing");
        return -1;
    }
    jmethodID update = env->GetMethodID(type, "update", "(Ljava/lang/String;II)Z");
    env->DeleteLocalRef(type);
    if (update == nullptr) {
        throw_io_exception(env, "Mobile conversion progress method is missing");
        return -1;
    }
    JniProgressCtx ctx{env, callback, update};
    char *error = nullptr;
    const int rc = rs_converter_extract_zip_entry(
        archive_utf8.c_str(), entry_utf8.c_str(), destination_utf8.c_str(),
        max_bytes > 0 ? static_cast<uint64_t>(max_bytes) : 0,
        current, total, jni_progress_cb, &ctx, &error);
    if (rc < 0) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
    }
    return rc;
}

extern "C" JNIEXPORT int tml_pe_decode_lz4(const void *source, int sourceLength, void *output, int outputLength)
{
    if (!source || !output || sourceLength <= 0 || outputLength <= 0) return -1;
    return LZ4_decompress_safe(static_cast<const char *>(source), static_cast<char *>(output),
        sourceLength, outputLength);
}
