#include <jni.h>

#include <cstdint>
#include <string>

#include "jni_utf8.hpp"

extern "C" {
int32_t tml_launch_sha256_file(const char* path, uint8_t* out_hex);
int32_t tml_launch_sha256_bytes(const uint8_t* data, int32_t len, uint8_t* out_hex);
uint8_t* tml_launch_verify_manifest(
    const char* root,
    const char* manifest,
    const char* crypto_relative,
    const char* packaged_digest,
    int32_t require_patched_crypto,
    uint32_t* out_len);
uint8_t* tml_launch_scan_tree(const char* root, uint32_t* out_len);
void tml_launch_free_bytes(uint8_t* ptr, uint32_t len);
}

namespace {
std::string optional_string(JNIEnv* env, jstring value) {
    if (value == nullptr) return {};
    return mobile_launcher::jni::jstring_to_utf8(env, value);
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_app_com_tmlpocket_core_platform_NativeLaunchVerify_nativeSha256File(
    JNIEnv* env, jclass, jstring path) {
    if (path == nullptr) return nullptr;
    const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
    if (path_utf8.empty()) return nullptr;
    uint8_t hex[64];
    if (tml_launch_sha256_file(path_utf8.c_str(), hex) == 0) return nullptr;
    char text[65];
    for (int i = 0; i < 64; ++i) text[i] = static_cast<char>(hex[i]);
    text[64] = '\0';
    return mobile_launcher::jni::utf8_to_jstring(env, text);
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_com_tmlpocket_core_platform_NativeLaunchVerify_nativeSha256Bytes(
    JNIEnv* env, jclass, jbyteArray data) {
    if (data == nullptr) return nullptr;
    const jsize len = env->GetArrayLength(data);
    jbyte* bytes = len > 0 ? env->GetByteArrayElements(data, nullptr) : nullptr;
    uint8_t hex[64];
    const int32_t ok = tml_launch_sha256_bytes(
        reinterpret_cast<const uint8_t*>(bytes), static_cast<int32_t>(len), hex);
    if (bytes != nullptr) env->ReleaseByteArrayElements(data, bytes, JNI_ABORT);
    if (ok == 0) return nullptr;
    char text[65];
    for (int i = 0; i < 64; ++i) text[i] = static_cast<char>(hex[i]);
    text[64] = '\0';
    return mobile_launcher::jni::utf8_to_jstring(env, text);
}

extern "C" JNIEXPORT jstring JNICALL
Java_app_com_tmlpocket_core_platform_NativeLaunchVerify_nativeVerifyManifest(
    JNIEnv* env,
    jclass,
    jstring root,
    jstring manifest,
    jstring cryptoRelative,
    jstring packagedDigest,
    jboolean requirePatchedCrypto) {
    if (root == nullptr || manifest == nullptr) return nullptr;
    const std::string root_utf8 = mobile_launcher::jni::jstring_to_utf8(env, root);
    const std::string manifest_utf8 = mobile_launcher::jni::jstring_to_utf8(env, manifest);
    const std::string crypto_utf8 = optional_string(env, cryptoRelative);
    const std::string packaged_utf8 = optional_string(env, packagedDigest);
    uint32_t len = 0;
    uint8_t* data = tml_launch_verify_manifest(
        root_utf8.c_str(),
        manifest_utf8.c_str(),
        crypto_utf8.empty() ? nullptr : crypto_utf8.c_str(),
        packaged_utf8.empty() ? nullptr : packaged_utf8.c_str(),
        requirePatchedCrypto == JNI_TRUE ? 1 : 0,
        &len);
    if (data == nullptr) return nullptr;
    std::string result(reinterpret_cast<const char*>(data), static_cast<size_t>(len));
    tml_launch_free_bytes(data, len);
    return mobile_launcher::jni::utf8_to_jstring(env, result.c_str());
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeLaunchVerify_nativeScanTree(
    JNIEnv* env, jclass, jstring root) {
    if (root == nullptr) return nullptr;
    const std::string root_utf8 = mobile_launcher::jni::jstring_to_utf8(env, root);
    if (root_utf8.empty()) return nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_launch_scan_tree(root_utf8.c_str(), &len);
    if (data == nullptr) return nullptr;
    jbyteArray out = env->NewByteArray(static_cast<jsize>(len));
    if (out != nullptr) {
        env->SetByteArrayRegion(
            out, 0, static_cast<jsize>(len), reinterpret_cast<const jbyte*>(data));
    }
    tml_launch_free_bytes(data, len);
    return out;
}
