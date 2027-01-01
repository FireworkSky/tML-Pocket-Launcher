#include <jni.h>
#include <zlib.h>

#include <cstdint>
#include <string>

#include "jni_utf8.hpp"

extern "C" {
uint8_t* tml_tmod_read_name(const char* path, uint32_t* out_len);
uint8_t* tml_tmod_read_metadata(const char* path, int32_t verify_hash, uint32_t* out_len);
uint8_t* tml_tmod_read_icon(const char* path, const char* requested, uint32_t* out_len);
void tml_launch_free_bytes(uint8_t* ptr, uint32_t len);

int tml_inflate_raw(
    const uint8_t* input,
    int input_len,
    uint8_t* output,
    int output_capacity,
    int* output_len) {
    if (input == nullptr || input_len < 0 || output_len == nullptr) return -1;
    if (output_capacity < 0) return -1;
    z_stream stream{};
    if (inflateInit2(&stream, -MAX_WBITS) != Z_OK) return -1;
    stream.next_in = const_cast<Bytef*>(reinterpret_cast<const Bytef*>(input));
    stream.avail_in = static_cast<uInt>(input_len);
    stream.next_out = reinterpret_cast<Bytef*>(output);
    stream.avail_out = static_cast<uInt>(output_capacity);
    const int result = inflate(&stream, Z_FINISH);
    *output_len = static_cast<int>(stream.total_out);
    inflateEnd(&stream);
    return result == Z_STREAM_END ? 0 : -1;
}
}

namespace {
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
}  // namespace

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeModArchive_nativeReadName(
    JNIEnv* env, jclass, jstring path) {
    if (path == nullptr) return nullptr;
    const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
    if (path_utf8.empty()) return nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_tmod_read_name(path_utf8.c_str(), &len);
    return result_array(env, data, len);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeModArchive_nativeReadMetadata(
    JNIEnv* env, jclass, jstring path, jboolean verifyHash) {
    if (path == nullptr) return nullptr;
    const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
    if (path_utf8.empty()) return nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_tmod_read_metadata(
        path_utf8.c_str(), verifyHash == JNI_TRUE ? 1 : 0, &len);
    return result_array(env, data, len);
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_app_com_tmlpocket_core_platform_NativeModArchive_nativeReadIcon(
    JNIEnv* env, jclass, jstring path, jstring requested) {
    if (path == nullptr || requested == nullptr) return nullptr;
    const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
    const std::string requested_utf8 = mobile_launcher::jni::jstring_to_utf8(env, requested);
    if (path_utf8.empty()) return nullptr;
    uint32_t len = 0;
    uint8_t* data = tml_tmod_read_icon(path_utf8.c_str(), requested_utf8.c_str(), &len);
    return result_array(env, data, len);
}
