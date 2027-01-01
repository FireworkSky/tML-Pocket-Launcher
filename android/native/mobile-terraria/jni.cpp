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
void rs_converter_free_u8(uint8_t *ptr, size_t len);
int rs_converter_write_ui_textures(
    const char *output_dir,
    const char *requests_tsv,
    int progress_width,
    int progress_height,
    const uint32_t *progress_argb,
    size_t progress_argb_len,
    char **out_error);
char *rs_converter_prepare_touch_recipes(
    const char *source_key, const uint8_t *json, size_t json_len, char **out_error);
char *rs_converter_touch_recipe_names(const char *source_key, char **out_error);
int rs_converter_touch_recipe_size(const char *source_key, const char *name, float *out_floats);
uint8_t *rs_converter_touch_recipe_ops(const char *source_key, const char *name, size_t *out_len);
char *rs_converter_touch_game_dir_missing(
    const char *source_key, const char *root_dir, char **out_error);
int rs_converter_write_raw_image(
    const char *destination, int width, int height,
    const uint8_t *pixels, size_t pixels_len, char **out_error);
uint8_t *rs_converter_encode_png_argb(
    int width, int height, const uint32_t *argb, size_t argb_len,
    size_t *out_len, char **out_error);
char *rs_converter_prepare_workspace(
    const char *workspace,
    const uint8_t *layout, size_t layout_len,
    const uint8_t *inventory, size_t inventory_len,
    const uint8_t *control, size_t control_len,
    char **out_error);
char *rs_converter_texture_cache_dir(const char *report_path, const char *no_backup_dir);
int rs_converter_texture_cache_ready(const char *directory);
char *rs_converter_pe_art_index(
    const char *root_dir, const char *extra_root_dir,
    const uint8_t *control, size_t control_len,
    const uint8_t *aliases, size_t aliases_len,
    const uint8_t *extras, size_t extras_len,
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

struct JByteArrayView {
    JNIEnv *env;
    jbyteArray array;
    jbyte *data;
    jsize length;

    JByteArrayView(JNIEnv *e, jbyteArray a) : env(e), array(a), data(nullptr), length(0) {
        if (a != nullptr) {
            data = env->GetByteArrayElements(a, nullptr);
            if (data != nullptr) length = env->GetArrayLength(a);
        }
    }

    ~JByteArrayView() {
        if (data != nullptr) env->ReleaseByteArrayElements(array, data, JNI_ABORT);
    }

    const uint8_t *bytes() const { return reinterpret_cast<const uint8_t *>(data); }
};

jstring take_rust_string(JNIEnv *env, char *ptr)
{
    if (ptr == nullptr) return nullptr;
    jstring result = mobile_launcher::jni::utf8_to_jstring(env, ptr);
    rs_terraria_free_string(ptr);
    return result;
}

jstring checked_rust_string(JNIEnv *env, char *ptr, char *error)
{
    if (ptr == nullptr) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
        return nullptr;
    }
    rs_terraria_free_string(error);
    return take_rust_string(env, ptr);
}

jbyteArray byte_vec_to_array(JNIEnv *env, uint8_t *data, size_t length, char *error, bool throws_on_null)
{
    if (data == nullptr || length == 0) {
        if (data != nullptr) rs_converter_free_u8(data, length);
        if (throws_on_null || error != nullptr) {
            throw_io_exception(env, error);
        }
        rs_terraria_free_string(error);
        return nullptr;
    }
    rs_terraria_free_string(error);
    if (length > static_cast<size_t>(INT32_MAX)) {
        rs_converter_free_u8(data, length);
        throw_io_exception(env, "Native byte buffer is too large");
        return nullptr;
    }
    const jsize size = static_cast<jsize>(length);
    jbyteArray result = env->NewByteArray(size);
    if (result != nullptr) {
        env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte *>(data));
    }
    rs_converter_free_u8(data, length);
    return result;
}

jobjectArray strings_from_lines(JNIEnv *env, const char *text)
{
    if (text == nullptr) return nullptr;
    std::vector<jstring> items;
    const char *start = text;
    for (const char *p = text; ; ++p) {
        if (*p == '\n' || *p == '\0') {
            if (p > start) {
                const std::string slice(start, static_cast<size_t>(p - start));
                jstring item = mobile_launcher::jni::utf8_to_jstring(env, slice.c_str());
                if (item != nullptr) {
                    items.push_back(item);
                }
            }
            if (*p == '\0') break;
            start = p + 1;
        }
    }
    jclass string_class = env->FindClass("java/lang/String");
    if (string_class == nullptr) {
        for (jstring item : items) env->DeleteLocalRef(item);
        return nullptr;
    }
    jobjectArray array = env->NewObjectArray(
        static_cast<jsize>(items.size()), string_class, nullptr);
    env->DeleteLocalRef(string_class);
    if (array != nullptr) {
        for (size_t i = 0; i < items.size(); ++i) {
            env->SetObjectArrayElement(array, static_cast<jsize>(i), items[i]);
        }
    }
    for (jstring item : items) env->DeleteLocalRef(item);
    return array;
}

bool utf8_arg(JNIEnv *env, jstring value, std::string &out)
{
    if (value == nullptr) return false;
    out = mobile_launcher::jni::jstring_to_utf8(env, value);
    return !out.empty();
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
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_writeUiTexturesNative(
    JNIEnv *env, jobject, jstring output_dir, jstring requests_tsv, jint progress_width, jint progress_height,
    jintArray progress_argb)
{
    std::string output_utf8, requests_utf8;
    if (!utf8_arg(env, output_dir, output_utf8) || !utf8_arg(env, requests_tsv, requests_utf8)) {
        throw_io_exception(env, "Invalid UI texture arguments");
        return;
    }
    jint *pixels = nullptr;
    jsize pixel_count = 0;
    if (progress_argb != nullptr) {
        pixel_count = env->GetArrayLength(progress_argb);
        if (pixel_count > 0) {
            pixels = env->GetIntArrayElements(progress_argb, nullptr);
        }
    }
    char *error = nullptr;
    const int rc = rs_converter_write_ui_textures(
        output_utf8.c_str(), requests_utf8.c_str(), progress_width, progress_height,
        reinterpret_cast<const uint32_t *>(pixels), pixels != nullptr ? static_cast<size_t>(pixel_count) : 0,
        &error);
    if (pixels != nullptr) env->ReleaseIntArrayElements(progress_argb, pixels, JNI_ABORT);
    if (rc != 0) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_prepareTouchRecipesNative(
    JNIEnv *env, jobject, jstring source_key, jbyteArray recipe_json)
{
    std::string key_utf8;
    if (!utf8_arg(env, source_key, key_utf8) || recipe_json == nullptr) {
        throw_io_exception(env, "Invalid touch recipe arguments");
        return nullptr;
    }
    JByteArrayView json(env, recipe_json);
    char *error = nullptr;
    char *revision = rs_converter_prepare_touch_recipes(
        key_utf8.c_str(), json.bytes(), static_cast<size_t>(json.length), &error);
    return checked_rust_string(env, revision, error);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_touchRecipeNamesNative(
    JNIEnv *env, jobject, jstring source_key)
{
    std::string key_utf8;
    if (!utf8_arg(env, source_key, key_utf8)) {
        throw_io_exception(env, "Invalid touch recipe source key");
        return nullptr;
    }
    char *error = nullptr;
    char *names = rs_converter_touch_recipe_names(key_utf8.c_str(), &error);
    if (names == nullptr) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
        return nullptr;
    }
    rs_terraria_free_string(error);
    jobjectArray result = strings_from_lines(env, names);
    rs_terraria_free_string(names);
    return result;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_touchRecipeSizeNative(
    JNIEnv *env, jobject, jstring source_key, jstring name)
{
    std::string key_utf8, name_utf8;
    if (!utf8_arg(env, source_key, key_utf8) || !utf8_arg(env, name, name_utf8)) return nullptr;
    float values[4] = {0, 0, 0, 0};
    if (rs_converter_touch_recipe_size(key_utf8.c_str(), name_utf8.c_str(), values) != 1) return nullptr;
    jfloatArray result = env->NewFloatArray(4);
    if (result != nullptr) env->SetFloatArrayRegion(result, 0, 4, values);
    return result;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_touchRecipeOpsNative(
    JNIEnv *env, jobject, jstring source_key, jstring name)
{
    std::string key_utf8, name_utf8;
    if (!utf8_arg(env, source_key, key_utf8) || !utf8_arg(env, name, name_utf8)) return nullptr;
    size_t length = 0;
    uint8_t *bytes = rs_converter_touch_recipe_ops(key_utf8.c_str(), name_utf8.c_str(), &length);
    return byte_vec_to_array(env, bytes, length, nullptr, false);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_touchGameDirMissingNative(
    JNIEnv *env, jobject, jstring source_key, jstring root_dir)
{
    std::string key_utf8, root_utf8;
    if (!utf8_arg(env, source_key, key_utf8) || !utf8_arg(env, root_dir, root_utf8)) {
        throw_io_exception(env, "Invalid touch cache directory arguments");
        return nullptr;
    }
    char *error = nullptr;
    char *missing = rs_converter_touch_game_dir_missing(key_utf8.c_str(), root_utf8.c_str(), &error);
    if (missing == nullptr) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
        return nullptr;
    }
    rs_terraria_free_string(error);
    jobjectArray result = strings_from_lines(env, missing);
    rs_terraria_free_string(missing);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_touchWriteRawNative(
    JNIEnv *env, jobject, jstring destination, jint width, jint height, jobject pixels)
{
    std::string dest_utf8;
    if (!utf8_arg(env, destination, dest_utf8) || pixels == nullptr || width <= 0 || height <= 0) {
        throw_io_exception(env, "Invalid touch raw image arguments");
        return;
    }
    const jlong capacity = env->GetDirectBufferCapacity(pixels);
    const jlong expected = static_cast<jlong>(width) * static_cast<jlong>(height) * 4;
    if (capacity < expected) {
        throw_io_exception(env, "Touch raw pixel buffer is too small");
        return;
    }
    void *address = env->GetDirectBufferAddress(pixels);
    if (address == nullptr) {
        throw_io_exception(env, "Touch raw pixel buffer is not direct");
        return;
    }
    char *error = nullptr;
    const int rc = rs_converter_write_raw_image(
        dest_utf8.c_str(), width, height, static_cast<const uint8_t *>(address),
        static_cast<size_t>(expected), &error);
    if (rc != 0) {
        throw_io_exception(env, error);
        rs_terraria_free_string(error);
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_encodePngNative(
    JNIEnv *env, jobject, jint width, jint height, jintArray argb)
{
    if (argb == nullptr) {
        throw_io_exception(env, "Invalid PNG ARGB arguments");
        return nullptr;
    }
    const jsize count = env->GetArrayLength(argb);
    if (count <= 0 || width <= 0 || height <= 0 ||
        static_cast<int64_t>(width) * static_cast<int64_t>(height) != count) {
        throw_io_exception(env, "Invalid PNG ARGB dimensions");
        return nullptr;
    }
    jint *pixels = env->GetIntArrayElements(argb, nullptr);
    if (pixels == nullptr) {
        throw_io_exception(env, "Unable to read PNG ARGB pixels");
        return nullptr;
    }
    size_t length = 0;
    char *error = nullptr;
    uint8_t *png = rs_converter_encode_png_argb(
        width, height, reinterpret_cast<const uint32_t *>(pixels), static_cast<size_t>(count),
        &length, &error);
    env->ReleaseIntArrayElements(argb, pixels, JNI_ABORT);
    return byte_vec_to_array(env, png, length, error, true);
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_prepareWorkspaceNative(
    JNIEnv *env, jobject, jstring workspace, jbyteArray layout, jbyteArray inventory, jbyteArray control)
{
    std::string ws_utf8;
    if (!utf8_arg(env, workspace, ws_utf8) || layout == nullptr || inventory == nullptr || control == nullptr) {
        throw_io_exception(env, "Invalid workspace manifest arguments");
        return nullptr;
    }
    JByteArrayView layout_bytes(env, layout);
    JByteArrayView inv_bytes(env, inventory);
    JByteArrayView cs_bytes(env, control);
    char *error = nullptr;
    char *summary = rs_converter_prepare_workspace(
        ws_utf8.c_str(),
        layout_bytes.bytes(), static_cast<size_t>(layout_bytes.length),
        inv_bytes.bytes(), static_cast<size_t>(inv_bytes.length),
        cs_bytes.bytes(), static_cast<size_t>(cs_bytes.length), &error);
    return checked_rust_string(env, summary, error);
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_textureCacheDirNative(
    JNIEnv *env, jobject, jstring report_path, jstring no_backup_dir)
{
    std::string report_utf8, backup_utf8;
    if (!utf8_arg(env, report_path, report_utf8) || !utf8_arg(env, no_backup_dir, backup_utf8)) {
        return nullptr;
    }
    return take_rust_string(env, rs_converter_texture_cache_dir(report_utf8.c_str(), backup_utf8.c_str()));
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_textureCacheReadyNative(
    JNIEnv *env, jobject, jstring directory)
{
    std::string dir_utf8;
    if (!utf8_arg(env, directory, dir_utf8)) return JNI_FALSE;
    return rs_converter_texture_cache_ready(dir_utf8.c_str()) == 1 ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_peArtIndexNative(
    JNIEnv *env, jobject, jstring root_dir, jstring extra_root_dir,
    jbyteArray control, jbyteArray aliases, jbyteArray extras)
{
    std::string root_utf8, extra_utf8;
    if (!utf8_arg(env, root_dir, root_utf8) || !utf8_arg(env, extra_root_dir, extra_utf8) ||
        control == nullptr || aliases == nullptr || extras == nullptr) {
        throw_io_exception(env, "Invalid PE art index arguments");
        return nullptr;
    }
    JByteArrayView cs_bytes(env, control);
    JByteArrayView alias_bytes(env, aliases);
    JByteArrayView extra_bytes(env, extras);
    char *error = nullptr;
    char *index = rs_converter_pe_art_index(
        root_utf8.c_str(), extra_utf8.c_str(),
        cs_bytes.bytes(), static_cast<size_t>(cs_bytes.length),
        alias_bytes.bytes(), static_cast<size_t>(alias_bytes.length),
        extra_bytes.bytes(), static_cast<size_t>(extra_bytes.length), &error);
    return checked_rust_string(env, index, error);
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
