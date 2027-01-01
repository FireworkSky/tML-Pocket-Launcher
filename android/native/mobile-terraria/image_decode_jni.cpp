#include <jni.h>

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <string>
#include <vector>

#include "../include/jni_utf8.hpp"

// Resolved dynamically from libjnigraphics.so (AImageDecoder is API 30+; minSdk is 28).
namespace {
struct AImageDecoder;
struct AImageDecoderHeaderInfo;

constexpr int kSuccess = 0;
constexpr int32_t kFormatRgba8888 = 1;
constexpr int kOFlags = O_RDONLY | O_CLOEXEC;

struct DecoderApi {
    void* handle = nullptr;
    int (*createFromFd)(int, AImageDecoder**) = nullptr;
    int (*createFromBuffer)(const void*, size_t, AImageDecoder**) = nullptr;
    void (*destroy)(AImageDecoder*) = nullptr;
    const AImageDecoderHeaderInfo* (*headerInfo)(const AImageDecoder*) = nullptr;
    int32_t (*headerWidth)(const AImageDecoderHeaderInfo*) = nullptr;
    int32_t (*headerHeight)(const AImageDecoderHeaderInfo*) = nullptr;
    int (*setFormat)(AImageDecoder*, int32_t) = nullptr;
    int (*setUnpremultiplied)(AImageDecoder*, bool) = nullptr;
    int (*setTargetSize)(AImageDecoder*, int32_t, int32_t) = nullptr;
    size_t (*minimumStride)(AImageDecoder*) = nullptr;
    int (*decode)(AImageDecoder*, void*, size_t, size_t) = nullptr;

    static bool load(DecoderApi& api) {
        if (api.handle != nullptr) return api.ready();
        void* h = dlopen("libjnigraphics.so", RTLD_NOW | RTLD_LOCAL);
        if (h == nullptr) return false;
        api.handle = h;
#define TML_LOAD(member, symbol) \
        api.member = reinterpret_cast<decltype(api.member)>(dlsym(h, symbol))
        TML_LOAD(createFromFd, "AImageDecoder_createFromFd");
        TML_LOAD(createFromBuffer, "AImageDecoder_createFromBuffer");
        TML_LOAD(destroy, "AImageDecoder_delete");
        TML_LOAD(headerInfo, "AImageDecoder_getHeaderInfo");
        TML_LOAD(headerWidth, "AImageDecoderHeaderInfo_getWidth");
        TML_LOAD(headerHeight, "AImageDecoderHeaderInfo_getHeight");
        TML_LOAD(setFormat, "AImageDecoder_setAndroidBitmapFormat");
        TML_LOAD(setUnpremultiplied, "AImageDecoder_setUnpremultipliedRequired");
        TML_LOAD(setTargetSize, "AImageDecoder_setTargetSize");
        TML_LOAD(minimumStride, "AImageDecoder_getMinimumStride");
        TML_LOAD(decode, "AImageDecoder_decodeImage");
#undef TML_LOAD
        return api.ready();
    }

    bool ready() const {
        return createFromFd != nullptr && createFromBuffer != nullptr && destroy != nullptr &&
            headerInfo != nullptr && headerWidth != nullptr && headerHeight != nullptr &&
            setFormat != nullptr && setUnpremultiplied != nullptr && setTargetSize != nullptr &&
            minimumStride != nullptr && decode != nullptr;
    }
};

struct DecoderGuard {
    AImageDecoder* decoder = nullptr;
    const DecoderApi* api = nullptr;
    ~DecoderGuard() {
        if (decoder != nullptr && api != nullptr) api->destroy(decoder);
    }
};

struct FdGuard {
    int fd = -1;
    ~FdGuard() {
        if (fd >= 0) close(fd);
    }
};

struct PinGuard {
    JNIEnv* env = nullptr;
    jbyteArray array = nullptr;
    jbyte* ptr = nullptr;
    ~PinGuard() {
        if (ptr != nullptr && array != nullptr) env->ReleaseByteArrayElements(array, ptr, JNI_ABORT);
    }
};

bool decode_bounded(JNIEnv* env, jstring path, jbyteArray bytes, int max_width, int max_height,
    int max_pixels, int max_bytes, bool downsample, std::vector<uint32_t>& out_pixels, int& out_w,
    int& out_h) {
    if (max_width <= 0 || max_height <= 0 || max_pixels <= 0 || max_bytes <= 0) return false;
    if (max_width > 16384 || max_height > 16384 || max_pixels > 64000000 || max_bytes > 64000000) {
        return false;
    }
    // C++11 magic static: thread-safe, one-time initialization across decode worker threads.
    static const DecoderApi api = [] {
        DecoderApi loaded{};
        DecoderApi::load(loaded);
        return loaded;
    }();
    if (!api.ready()) return false;

    // Declared before DecoderGuard so the decoder is destroyed before pins/fds close.
    PinGuard pin{};
    FdGuard fd_guard{};

    AImageDecoder* raw_decoder = nullptr;
    if (path != nullptr) {
        const std::string path_utf8 = mobile_launcher::jni::jstring_to_utf8(env, path);
        if (path_utf8.empty()) return false;
        fd_guard.fd = open(path_utf8.c_str(), kOFlags | O_NOFOLLOW);
        if (fd_guard.fd < 0) return false;
        struct stat st {};
        if (fstat(fd_guard.fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size <= 0 ||
            st.st_size > max_bytes) {
            return false;
        }
        if (api.createFromFd(fd_guard.fd, &raw_decoder) != kSuccess || raw_decoder == nullptr) {
            return false;
        }
    } else if (bytes != nullptr) {
        const jsize len = env->GetArrayLength(bytes);
        if (len <= 0 || len > max_bytes) return false;
        pin.env = env;
        pin.array = bytes;
        pin.ptr = env->GetByteArrayElements(bytes, nullptr);
        if (pin.ptr == nullptr) return false;
        if (api.createFromBuffer(reinterpret_cast<const uint8_t*>(pin.ptr),
                static_cast<size_t>(len), &raw_decoder) != kSuccess || raw_decoder == nullptr) {
            return false;
        }
    } else {
        return false;
    }

    DecoderGuard guard{raw_decoder, &api};
    const AImageDecoderHeaderInfo* header = api.headerInfo(guard.decoder);
    if (header == nullptr) return false;
    const int32_t w = api.headerWidth(header);
    const int32_t h = api.headerHeight(header);
    if (w <= 0 || h <= 0 || static_cast<int64_t>(w) * static_cast<int64_t>(h) > 64000000LL) {
        return false;
    }

    int32_t target_w = w;
    int32_t target_h = h;
    if (downsample) {
        double scale = static_cast<double>(max_width) / static_cast<double>(w);
        const double sy = static_cast<double>(max_height) / static_cast<double>(h);
        if (sy < scale) scale = sy;
        if (scale > 1.0) scale = 1.0;
        target_w = static_cast<int32_t>(w * scale);
        target_h = static_cast<int32_t>(h * scale);
        if (target_w < 1) target_w = 1;
        if (target_h < 1) target_h = 1;
        if (target_w != w || target_h != h) {
            if (api.setTargetSize(guard.decoder, target_w, target_h) != kSuccess) return false;
        }
    } else {
        if (w > max_width || h > max_height ||
            static_cast<int64_t>(w) * static_cast<int64_t>(h) > static_cast<int64_t>(max_pixels)) {
            return false;
        }
    }

    if (api.setFormat(guard.decoder, kFormatRgba8888) != kSuccess) return false;
    if (api.setUnpremultiplied(guard.decoder, true) != kSuccess) return false;

    const size_t stride = api.minimumStride(guard.decoder);
    if (stride < static_cast<size_t>(target_w) * 4U) return false;
    const uint64_t buffer_bytes = static_cast<uint64_t>(stride) * static_cast<uint64_t>(target_h);
    const uint64_t pixel_count = static_cast<uint64_t>(target_w) * static_cast<uint64_t>(target_h);
    if (pixel_count == 0 || pixel_count > static_cast<uint64_t>(max_pixels) ||
        buffer_bytes > static_cast<uint64_t>(max_pixels) * 8ULL + 65536ULL) {
        return false;
    }

    std::vector<uint8_t> rgba(static_cast<size_t>(buffer_bytes));
    if (api.decode(guard.decoder, rgba.data(), stride, rgba.size()) != kSuccess) return false;

    out_pixels.resize(static_cast<size_t>(pixel_count));
    for (int32_t y = 0; y < target_h; ++y) {
        const uint8_t* row = rgba.data() + static_cast<size_t>(y) * stride;
        uint32_t* dst = out_pixels.data() + static_cast<size_t>(y) * static_cast<size_t>(target_w);
        for (int32_t x = 0; x < target_w; ++x) {
            const uint32_t r = row[x * 4];
            const uint32_t g = row[x * 4 + 1];
            const uint32_t b = row[x * 4 + 2];
            const uint32_t a = row[x * 4 + 3];
            dst[x] = (a << 24) | (r << 16) | (g << 8) | b;
        }
    }
    out_w = target_w;
    out_h = target_h;
    return true;
}
}  // namespace

extern "C" JNIEXPORT jintArray JNICALL
Java_app_com_tmlpocket_feature_installation_MobileTerrariaConverter_decodeImageNative(
    JNIEnv* env, jobject, jstring path, jbyteArray bytes, jint max_width, jint max_height,
    jint max_pixels, jint max_bytes, jboolean downsample, jintArray out_size) {
    std::vector<uint32_t> pixels;
    int w = 0;
    int h = 0;
    if (!decode_bounded(env, path, bytes, max_width, max_height, max_pixels, max_bytes,
            downsample != JNI_FALSE, pixels, w, h)) {
        return nullptr;
    }
    jintArray result = env->NewIntArray(static_cast<jsize>(pixels.size()));
    if (result == nullptr) return nullptr;
    env->SetIntArrayRegion(result, 0, static_cast<jsize>(pixels.size()),
        reinterpret_cast<const jint*>(pixels.data()));
    if (out_size != nullptr && env->GetArrayLength(out_size) >= 2) {
        jint dims[2] = {w, h};
        env->SetIntArrayRegion(out_size, 0, 2, dims);
    }
    return result;
}
