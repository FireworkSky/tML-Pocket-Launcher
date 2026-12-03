#include <dlfcn.h>
#include <jni.h>

#include <cstdint>
#include <cstdio>
#include <string>

#include "logger.hpp"

namespace {

struct Handle {
    void* opaque;
};

struct DString {
    uint8_t* ptr;
    size_t size;
};

using FreeFn = void (*)(void*);
using ResultCallback = void (*)(Handle* result, void* userData);
using LogCallback = void (*)(DString message, int severity, void* userData);

constexpr int kActivityPlaying = 0;
constexpr int kPlatformAndroid = 16;
constexpr int kSeverityError = 4;

struct Api {
    void (*runCallbacks)();
    void (*clientInit)(Handle*);
    void (*clientSetApplicationId)(Handle*, uint64_t);
    void (*clientAddLogCallback)(Handle*, LogCallback, FreeFn, void*, int);
    void (*clientUpdateRichPresence)(Handle*, Handle*, ResultCallback, FreeFn, void*);
    void (*clientClearRichPresence)(Handle*);
    void (*activityInit)(Handle*);
    void (*activityDrop)(Handle*);
    void (*activitySetName)(Handle*, DString);
    void (*activitySetType)(Handle*, int);
    void (*activitySetDetails)(Handle*, DString*);
    void (*activitySetState)(Handle*, DString*);
    void (*activitySetAssets)(Handle*, Handle*);
    void (*activitySetTimestamps)(Handle*, Handle*);
    void (*activitySetSupportedPlatforms)(Handle*, int);
    void (*assetsInit)(Handle*);
    void (*assetsDrop)(Handle*);
    void (*assetsSetLargeImage)(Handle*, DString*);
    void (*assetsSetLargeText)(Handle*, DString*);
    void (*timestampsInit)(Handle*);
    void (*timestampsDrop)(Handle*);
    void (*timestampsSetStart)(Handle*, uint64_t);
    bool (*resultSuccessful)(Handle*);
    void (*resultError)(Handle*, DString*);
    void (*free)(void*);
};

Api g_api{};
Handle g_client{};
bool g_ready = false;

template <typename T>
bool resolve(void* lib, const char* name, T& out, bool required = true) {
    out = reinterpret_cast<T>(dlsym(lib, name));
    if (!out && required) {
        char buf[160];
        std::snprintf(buf, sizeof(buf), "discord: missing symbol %s", name);
        mobile_launcher::log_warn(buf);
    }
    return out != nullptr;
}

bool load_api() {
    void* lib = dlopen("libdiscord_partner_sdk.so", RTLD_NOW | RTLD_NOLOAD);
    if (!lib) lib = dlopen("libdiscord_partner_sdk.so", RTLD_NOW);
    if (!lib) {
        char buf[256];
        const char* err = dlerror();
        std::snprintf(buf, sizeof(buf), "discord: SDK library not loaded (%s)", err ? err : "unknown");
        mobile_launcher::log_warn(buf);
        return false;
    }

    auto& a = g_api;
    resolve(lib, "Discord_Activity_SetDetails", a.activitySetDetails, false);
    return resolve(lib, "Discord_RunCallbacks", a.runCallbacks)
        && resolve(lib, "Discord_Client_Init", a.clientInit)
        && resolve(lib, "Discord_Client_SetApplicationId", a.clientSetApplicationId)
        && resolve(lib, "Discord_Client_AddLogCallback", a.clientAddLogCallback)
        && resolve(lib, "Discord_Client_UpdateRichPresence", a.clientUpdateRichPresence)
        && resolve(lib, "Discord_Client_ClearRichPresence", a.clientClearRichPresence)
        && resolve(lib, "Discord_Activity_Init", a.activityInit)
        && resolve(lib, "Discord_Activity_Drop", a.activityDrop)
        && resolve(lib, "Discord_Activity_SetName", a.activitySetName)
        && resolve(lib, "Discord_Activity_SetType", a.activitySetType)
        && resolve(lib, "Discord_Activity_SetState", a.activitySetState)
        && resolve(lib, "Discord_Activity_SetAssets", a.activitySetAssets)
        && resolve(lib, "Discord_Activity_SetTimestamps", a.activitySetTimestamps)
        && resolve(lib, "Discord_Activity_SetSupportedPlatforms", a.activitySetSupportedPlatforms)
        && resolve(lib, "Discord_ActivityAssets_Init", a.assetsInit)
        && resolve(lib, "Discord_ActivityAssets_Drop", a.assetsDrop)
        && resolve(lib, "Discord_ActivityAssets_SetLargeImage", a.assetsSetLargeImage)
        && resolve(lib, "Discord_ActivityAssets_SetLargeText", a.assetsSetLargeText)
        && resolve(lib, "Discord_ActivityTimestamps_Init", a.timestampsInit)
        && resolve(lib, "Discord_ActivityTimestamps_Drop", a.timestampsDrop)
        && resolve(lib, "Discord_ActivityTimestamps_SetStart", a.timestampsSetStart)
        && resolve(lib, "Discord_ClientResult_Successful", a.resultSuccessful)
        && resolve(lib, "Discord_ClientResult_Error", a.resultError)
        && resolve(lib, "Discord_Free", a.free);
}

std::string to_utf8(JNIEnv* env, jstring js) {
    if (!js) return {};
    const char* chars = env->GetStringUTFChars(js, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(js, chars);
    return out;
}

DString as_dstring(std::string& s) {
    return DString{reinterpret_cast<uint8_t*>(s.data()), s.size()};
}

void on_sdk_log(DString message, int severity, void*) {
    char buf[384];
    std::snprintf(
        buf,
        sizeof(buf),
        "discord: [%d] %.*s",
        severity,
        static_cast<int>(message.size),
        reinterpret_cast<const char*>(message.ptr));
    mobile_launcher::log_warn(buf);
}

void on_presence_result(Handle* result, void*) {
    if (g_api.resultSuccessful(result)) {
        mobile_launcher::log_info("discord: presence updated");
        return;
    }
    DString error{};
    g_api.resultError(result, &error);
    char buf[384];
    std::snprintf(
        buf,
        sizeof(buf),
        "discord: presence not sent (is Discord app installed and signed in?): %.*s",
        static_cast<int>(error.size),
        error.ptr ? reinterpret_cast<const char*>(error.ptr) : "");
    mobile_launcher::log_warn(buf);
    if (error.ptr) g_api.free(error.ptr);
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_app_com_tmlpocket_feature_game_DiscordPresence_nativeStart(
    JNIEnv*,
    jobject,
    jlong application_id) {
    if (g_ready) return JNI_TRUE;
    if (!load_api()) return JNI_FALSE;
    g_api.clientInit(&g_client);
    g_api.clientAddLogCallback(&g_client, on_sdk_log, nullptr, nullptr, kSeverityError);
    g_api.clientSetApplicationId(&g_client, static_cast<uint64_t>(application_id));
    g_ready = true;
    mobile_launcher::log_info("discord: client ready");
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_feature_game_DiscordPresence_nativeUpdate(
    JNIEnv* env,
    jobject,
    jstring j_name,
    jstring j_details,
    jstring j_state,
    jstring j_image,
    jstring j_image_text,
    jlong start_ms) {
    if (!g_ready) return;

    std::string name = to_utf8(env, j_name);
    std::string details = to_utf8(env, j_details);
    std::string state = to_utf8(env, j_state);
    std::string image = to_utf8(env, j_image);
    std::string image_text = to_utf8(env, j_image_text);

    Handle activity{};
    Handle assets{};
    Handle timestamps{};
    g_api.activityInit(&activity);
    g_api.activitySetName(&activity, as_dstring(name));
    g_api.activitySetType(&activity, kActivityPlaying);
    g_api.activitySetSupportedPlatforms(&activity, kPlatformAndroid);

    if (!details.empty() && g_api.activitySetDetails) {
        DString details_view = as_dstring(details);
        g_api.activitySetDetails(&activity, &details_view);
    }
    if (!state.empty()) {
        DString state_view = as_dstring(state);
        g_api.activitySetState(&activity, &state_view);
    }

    g_api.assetsInit(&assets);
    if (!image.empty()) {
        DString image_view = as_dstring(image);
        g_api.assetsSetLargeImage(&assets, &image_view);
    }
    if (!image_text.empty()) {
        DString text_view = as_dstring(image_text);
        g_api.assetsSetLargeText(&assets, &text_view);
    }
    g_api.activitySetAssets(&activity, &assets);

    g_api.timestampsInit(&timestamps);
    g_api.timestampsSetStart(&timestamps, static_cast<uint64_t>(start_ms));
    g_api.activitySetTimestamps(&activity, &timestamps);

    g_api.clientUpdateRichPresence(&g_client, &activity, on_presence_result, nullptr, nullptr);

    g_api.timestampsDrop(&timestamps);
    g_api.assetsDrop(&assets);
    g_api.activityDrop(&activity);
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_feature_game_DiscordPresence_nativeClear(JNIEnv*, jobject) {
    if (g_ready) g_api.clientClearRichPresence(&g_client);
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_feature_game_DiscordPresence_nativeRunCallbacks(JNIEnv*, jobject) {
    if (g_ready) g_api.runCallbacks();
}
