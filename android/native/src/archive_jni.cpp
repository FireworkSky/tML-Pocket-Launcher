#include <jni.h>

#include <cstdint>
#include <string>
#include <vector>

#include "jni_utf8.hpp"

extern "C" {
uint8_t* tml_archive_list(
    const char* path,
    uint64_t max_archive,
    uint64_t max_total,
    uint64_t max_file,
    uint32_t max_entries,
    uint32_t max_name,
    uint32_t max_depth,
    uint32_t* out_len);
uint8_t* tml_archive_read_entries(
    const char* path,
    const char* const* names,
    uint32_t count,
    uint64_t max_archive,
    uint64_t max_total,
    uint64_t max_file,
    uint64_t max_read,
    uint32_t* out_len);
uint8_t* tml_archive_extract(
    const char* archive,
    const char* destination,
    const char* prefix,
    int32_t save_only,
    int32_t sync_files,
    uint64_t max_archive,
    uint64_t max_total,
    uint64_t max_file,
    uint32_t max_entries,
    uint32_t max_name,
    uint32_t max_depth,
    int (*progress_cb)(const char*, int, int, void*),
    void* userdata,
    uint32_t* out_len);
uint8_t* tml_archive_write_files(
    const char* destination,
    const char* const* paths,
    const char* const* names,
    uint32_t count,
    int32_t sync,
    int32_t compress,
    uint64_t max_total,
    uint32_t max_entries,
    uint32_t max_name,
    uint32_t max_depth,
    int (*progress_cb)(const char*, int, int, void*),
    void* userdata,
    uint32_t* out_len);
uint8_t* tml_archive_write_tree(
    const char* source_root,
    const char* destination,
    const char* const* roots,
    uint32_t root_count,
    int32_t sync,
    uint64_t max_total,
    uint32_t max_entries,
    uint32_t max_name,
    uint32_t max_depth,
    int (*progress_cb)(const char*, int, int, void*),
    void* userdata,
    uint32_t* out_len);
void tml_launch_free_bytes(uint8_t* ptr, uint32_t len);
}

namespace {
struct ProgressCtx {
    JNIEnv* env;
    jobject callback;
    jmethodID update;
};

int progress_cb(const char* stage, int current, int total, void* userdata) {
    auto* ctx = static_cast<ProgressCtx*>(userdata);
    jstring label = mobile_launcher::jni::utf8_to_jstring(ctx->env, stage != nullptr ? stage : "");
    if (label == nullptr) return -1;
    const jboolean keep = ctx->env->CallBooleanMethod(ctx->callback, ctx->update, label, current, total);
    ctx->env->DeleteLocalRef(label);
    if (ctx->env->ExceptionCheck()) return -1;
    return keep != JNI_FALSE ? 1 : 0;
}

jbyteArray result_array(JNIEnv* env, uint8_t* data, uint32_t len) {
    if (data == nullptr) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(len));
    if (out != nullptr) {
        env->SetByteArrayRegion(
            out, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(data));
    }
    tml_launch_free_bytes(data, len);
    return out;
}

bool make_strings(JNIEnv* env, jobjectArray array, std::vector<std::string>& storage,
    std::vector<const char*>& pointers) {
    if (array == nullptr) return false;
    const jsize count = env->GetArrayLength(array);
    if (count < 0 || count > 4096) return false;
    storage.reserve(static_cast<size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        auto value = static_cast<jstring>(env->GetObjectArrayElement(array, i));
        if (value == nullptr) return false;
        storage.push_back(mobile_launcher::jni::jstring_to_utf8(env, value));
        env->DeleteLocalRef(value);
        if (env->ExceptionCheck()) return false;
    }
    pointers.reserve(storage.size());
    for (const auto& value : storage) pointers.push_back(value.c_str());
    return true;
}

void set_progress(JNIEnv* env, jobject progress, ProgressCtx& ctx, jmethodID& method) {
    ctx.env = env;
    ctx.callback = progress;
    ctx.update = nullptr;
    if (progress == nullptr) return;
    jclass type = env->GetObjectClass(progress);
    if (type != nullptr) {
        ctx.update = env->GetMethodID(type, "update", "(Ljava/lang/String;II)Z");
        env->DeleteLocalRef(type);
    }
}
}  // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeArchive_nativeZipList(
    JNIEnv* env, jclass, jstring path, jlong max_archive, jlong max_total, jlong max_file,
    jint max_entries, jint max_name, jint max_depth) {
    if (path == nullptr) return nullptr;
    const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
    if (path_utf8.empty()) return nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_archive_list(
        path_utf8.c_str(),
        static_cast<uint64_t>(max_archive),
        static_cast<uint64_t>(max_total),
        static_cast<uint64_t>(max_file),
        static_cast<uint32_t>(max_entries),
        static_cast<uint32_t>(max_name),
        static_cast<uint32_t>(max_depth),
        &len);
    return result_array(env, data, len);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeArchive_nativeZipReadEntries(
    JNIEnv* env, jclass, jstring path, jobjectArray names, jlong max_archive, jlong max_total,
    jlong max_file, jlong max_read) {
    if (path == nullptr || names == nullptr) return nullptr;
    const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
    if (path_utf8.empty()) return nullptr;
    std::vector<std::string> storage;
    std::vector<const char*> pointers;
    if (env->GetArrayLength(names) > 64) return nullptr;
    if (!make_strings(env, names, storage, pointers)) return nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_archive_read_entries(
        path_utf8.c_str(),
        pointers.data(),
        static_cast<uint32_t>(pointers.size()),
        static_cast<uint64_t>(max_archive),
        static_cast<uint64_t>(max_total),
        static_cast<uint64_t>(max_file),
        static_cast<uint64_t>(max_read),
        &len);
    return result_array(env, data, len);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeArchive_nativeZipExtract(
    JNIEnv* env, jclass, jstring archive, jstring destination, jstring prefix,
    jboolean save_only, jboolean sync_files, jlong max_archive, jlong max_total, jlong max_file,
    jint max_entries, jint max_name, jint max_depth, jobject progress) {
    if (archive == nullptr) return nullptr;
    const std::string archive_utf8 = mobile_launcher::jni::jstring_to_utf8(env, archive);
    if (archive_utf8.empty()) return nullptr;
    std::string destination_utf8;
    const char* destination_ptr = nullptr;
    if (destination != nullptr) {
        destination_utf8 = mobile_launcher::jni::jstring_to_utf8(env, destination);
        if (destination_utf8.empty()) return nullptr;
        destination_ptr = destination_utf8.c_str();
    }
    std::string prefix_utf8;
    const char* prefix_ptr = nullptr;
    if (prefix != nullptr) {
        prefix_utf8 = mobile_launcher::jni::jstring_to_utf8(env, prefix);
        if (prefix_utf8.empty()) return nullptr;
        prefix_ptr = prefix_utf8.c_str();
    }
    ProgressCtx ctx{};
    set_progress(env, progress, ctx, ctx.update);
    auto callback = progress != nullptr && ctx.update != nullptr ? progress_cb : nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_archive_extract(
        archive_utf8.c_str(),
        destination_ptr,
        prefix_ptr,
        save_only == JNI_TRUE ? 1 : 0,
        sync_files == JNI_TRUE ? 1 : 0,
        static_cast<uint64_t>(max_archive),
        static_cast<uint64_t>(max_total),
        static_cast<uint64_t>(max_file),
        static_cast<uint32_t>(max_entries),
        static_cast<uint32_t>(max_name),
        static_cast<uint32_t>(max_depth),
        callback,
        callback != nullptr ? &ctx : nullptr,
        &len);
    return result_array(env, data, len);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeArchive_nativeZipWriteTree(
    JNIEnv* env, jclass, jstring source_root, jstring destination, jobjectArray roots,
    jboolean sync, jlong max_total, jint max_entries, jint max_name, jint max_depth,
    jobject progress) {
    if (source_root == nullptr || destination == nullptr || roots == nullptr) return nullptr;
    const std::string source_utf8 = mobile_launcher::jni::jstring_to_utf8(env, source_root);
    const std::string destination_utf8 = mobile_launcher::jni::jstring_to_utf8(env, destination);
    if (source_utf8.empty() || destination_utf8.empty()) return nullptr;
    std::vector<std::string> storage;
    std::vector<const char*> pointers;
    if (!make_strings(env, roots, storage, pointers)) return nullptr;
    ProgressCtx ctx{};
    set_progress(env, progress, ctx, ctx.update);
    auto callback = progress != nullptr && ctx.update != nullptr ? progress_cb : nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_archive_write_tree(
        source_utf8.c_str(),
        destination_utf8.c_str(),
        pointers.data(),
        static_cast<uint32_t>(pointers.size()),
        sync == JNI_TRUE ? 1 : 0,
        static_cast<uint64_t>(max_total),
        static_cast<uint32_t>(max_entries),
        static_cast<uint32_t>(max_name),
        static_cast<uint32_t>(max_depth),
        callback,
        callback != nullptr ? &ctx : nullptr,
        &len);
    return result_array(env, data, len);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeArchive_nativeZipWriteFiles(
    JNIEnv* env, jclass, jstring destination, jobjectArray paths, jobjectArray names,
    jboolean sync, jboolean compress, jlong max_total, jint max_entries, jint max_name,
    jint max_depth, jobject progress) {
    if (destination == nullptr || paths == nullptr || names == nullptr) return nullptr;
    const jsize path_count = env->GetArrayLength(paths);
    if (path_count <= 0 || path_count > 4096 || env->GetArrayLength(names) != path_count) {
        return nullptr;
    }
    const std::string destination_utf8 = mobile_launcher::jni::jstring_to_utf8(env, destination);
    if (destination_utf8.empty()) return nullptr;
    std::vector<std::string> path_storage;
    std::vector<const char*> path_pointers;
    std::vector<std::string> name_storage;
    std::vector<const char*> name_pointers;
    if (!make_strings(env, paths, path_storage, path_pointers)) return nullptr;
    if (!make_strings(env, names, name_storage, name_pointers)) return nullptr;
    ProgressCtx ctx{};
    set_progress(env, progress, ctx, ctx.update);
    auto callback = progress != nullptr && ctx.update != nullptr ? progress_cb : nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_archive_write_files(
        destination_utf8.c_str(),
        path_pointers.data(),
        name_pointers.data(),
        static_cast<uint32_t>(path_count),
        sync == JNI_TRUE ? 1 : 0,
        compress == JNI_TRUE ? 1 : 0,
        static_cast<uint64_t>(max_total),
        static_cast<uint32_t>(max_entries),
        static_cast<uint32_t>(max_name),
        static_cast<uint32_t>(max_depth),
        callback,
        callback != nullptr ? &ctx : nullptr,
        &len);
    return result_array(env, data, len);
}
