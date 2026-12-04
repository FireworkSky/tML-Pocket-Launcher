#include "android_bridge.hpp"
#include "cpu_scheduling.hpp"

#include <algorithm>
#include <atomic>
#include <deque>
#include <mutex>
#include <string>

#include <jni.h>

#include "adpf_manager.hpp"
#include "jni_entry.hpp"
#include "swappy_manager.hpp"

namespace {

constexpr std::size_t kMaxEvents = 1024;
static_assert(TML_POCKET_ANDROID_EVENT_LAUNCHER_ACTION == 7);
static_assert(TML_POCKET_ANDROID_EVENT_IME_COMMIT == 8);
static_assert(TML_POCKET_ANDROID_EVENT_IME_COMPOSITION == 9);
static_assert(TML_POCKET_ANDROID_EVENT_IME_VISIBILITY == 10);

struct QueuedAndroidEvent {
    TmlPocketAndroidEvent event;
    std::string text;
};

std::mutex g_bridge_mutex;
jobject g_activity = nullptr;
jclass g_bridge_class = nullptr;
std::deque<QueuedAndroidEvent> g_queued_events;
std::atomic_bool g_touch_mouse_enabled{false};
std::atomic_bool g_back_requested{false};
std::atomic_bool g_keyboard_requested{false};
// Requests made by the launcher survive the title and player/world selection screens.
constexpr int title_editor = 4;
std::atomic<int> g_editor_request{0};
std::atomic_bool g_world_editor_available{false};
std::atomic_bool g_title_editor_available{false};
thread_local std::string g_last_event_text;
thread_local std::string g_last_clipboard_text;

void clear_exception(JNIEnv* env) {
    if (env->ExceptionCheck()) {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
}

int call_int(JNIEnv* env, const char* name, const char* signature, jvalue* arguments) {
    std::lock_guard lock(g_bridge_mutex);
    if (g_bridge_class == nullptr) return -1;

    const jmethodID method = env->GetStaticMethodID(g_bridge_class, name, signature);
    if (method == nullptr) {
        clear_exception(env);
        return -1;
    }

    const jint result = env->CallStaticIntMethodA(g_bridge_class, method, arguments);
    if (env->ExceptionCheck()) {
        clear_exception(env);
        return -1;
    }
    return result;
}

std::int64_t call_long(JNIEnv* env, const char* name, const char* signature, jvalue* arguments) {
    std::lock_guard lock(g_bridge_mutex);
    if (g_bridge_class == nullptr) return 0;

    const jmethodID method = env->GetStaticMethodID(g_bridge_class, name, signature);
    if (method == nullptr) {
        clear_exception(env);
        return 0;
    }

    const jlong result = env->CallStaticLongMethodA(g_bridge_class, method, arguments);
    if (env->ExceptionCheck()) {
        clear_exception(env);
        return 0;
    }
    return static_cast<std::int64_t>(result);
}

bool call_bool(JNIEnv* env, const char* name, const char* signature, jvalue* arguments) {
    std::lock_guard lock(g_bridge_mutex);
    if (g_bridge_class == nullptr) return false;

    const jmethodID method = env->GetStaticMethodID(g_bridge_class, name, signature);
    if (method == nullptr) {
        clear_exception(env);
        return false;
    }

    const jboolean result = env->CallStaticBooleanMethodA(g_bridge_class, method, arguments);
    if (env->ExceptionCheck()) {
        clear_exception(env);
        return false;
    }
    return result == JNI_TRUE;
}

jstring make_string(JNIEnv* env, const char* value) {
    return value == nullptr ? nullptr : env->NewStringUTF(value);
}

int call_string_int(const char* name, const char* signature, const char* value, int number) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;

    jstring java_value = make_string(env, value);
    if (java_value == nullptr) {
        mobile_launcher_detach_current_thread();
        return -1;
    }

    jvalue arguments[2]{};
    arguments[0].l = java_value;
    arguments[1].i = number;
    const int result = call_int(env, name, signature, arguments);
    env->DeleteLocalRef(java_value);
    mobile_launcher_detach_current_thread();
    return result;
}

int call_string_two_int(
    const char* name,
    const char* signature,
    const char* value,
    int first,
    int second) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;

    jstring java_value = make_string(env, value);
    if (java_value == nullptr) {
        mobile_launcher_detach_current_thread();
        return -1;
    }

    jvalue arguments[3]{};
    arguments[0].l = java_value;
    arguments[1].i = first;
    arguments[2].i = second;
    const int result = call_int(env, name, signature, arguments);
    env->DeleteLocalRef(java_value);
    mobile_launcher_detach_current_thread();
    return result;
}

int call_two_string_int(
    const char* name,
    const char* signature,
    const char* first,
    const char* second,
    int number) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;

    jstring java_first = make_string(env, first);
    jstring java_second = make_string(env, second);
    if (java_first == nullptr || java_second == nullptr) {
        if (java_first != nullptr) env->DeleteLocalRef(java_first);
        if (java_second != nullptr) env->DeleteLocalRef(java_second);
        mobile_launcher_detach_current_thread();
        return -1;
    }

    jvalue arguments[3]{};
    arguments[0].l = java_first;
    arguments[1].l = java_second;
    arguments[2].i = number;
    const int result = call_int(env, name, signature, arguments);
    env->DeleteLocalRef(java_first);
    env->DeleteLocalRef(java_second);
    mobile_launcher_detach_current_thread();
    return result;
}


}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeRegisterBridgeActivity(
    JNIEnv* env,
    jclass,
    jobject activity) {
    std::lock_guard lock(g_bridge_mutex);

    if (g_activity != nullptr) {
        env->DeleteGlobalRef(g_activity);
        g_activity = nullptr;
    }
    if (g_bridge_class != nullptr) {
        env->DeleteGlobalRef(g_bridge_class);
        g_bridge_class = nullptr;
    }

    if (activity == nullptr) return;

    g_activity = env->NewGlobalRef(activity);
    const jclass local_class = env->FindClass("app/com/tmlpocket/core/platform/AndroidBridge");
    if (local_class != nullptr) {
        g_bridge_class = static_cast<jclass>(env->NewGlobalRef(local_class));
        env->DeleteLocalRef(local_class);
    }
    clear_exception(env);
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeClearBridgeActivity(
    JNIEnv* env,
    jclass) {
    {
        std::lock_guard lock(g_bridge_mutex);
        if (g_activity != nullptr) {
            env->DeleteGlobalRef(g_activity);
            g_activity = nullptr;
        }
        if (g_bridge_class != nullptr) {
            env->DeleteGlobalRef(g_bridge_class);
            g_bridge_class = nullptr;
        }
        g_queued_events.clear();
        g_back_requested.store(false);
        g_keyboard_requested.store(false);
        g_editor_request.store(0);
        g_world_editor_available.store(false);
        g_title_editor_available.store(false);
    }
    mobile_launcher::adpf_shutdown();
    mobile_launcher::swappy_shutdown();
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeSetAdpfPaused(
    JNIEnv*,
    jclass,
    jboolean paused) {
    mobile_launcher::adpf_set_paused(paused == JNI_TRUE);
    if (paused == JNI_FALSE) {
        mobile_launcher::swappy_request_reset();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeUpdateThermalState(
    JNIEnv*,
    jclass,
    jint pressure_level,
    jfloat headroom) {
    mobile_launcher::adpf_update_thermal_state(
        static_cast<std::int32_t>(pressure_level),
        static_cast<float>(headroom));
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativePostAndroidEvent(
    JNIEnv* env,
    jclass,
    jint kind,
    jlong timestamp_nanos,
    jstring text,
    jint key_code,
    jboolean pressed,
    jint pointer_id,
    jfloat x,
    jfloat y,
    jint action,
    jboolean focused,
    jboolean paused,
    jint request_code,
    jboolean granted) {
    if (kind == TML_POCKET_ANDROID_EVENT_BACK) {
        g_back_requested.store(true);
        return;
    }
    if (kind == TML_POCKET_ANDROID_EVENT_KEYBOARD_REQUEST) {
        g_keyboard_requested.store(true);
        return;
    }
    std::string text_value;
    if (text != nullptr) {
        const char* chars = env->GetStringUTFChars(text, nullptr);
        if (chars != nullptr) {
            text_value = chars;
            env->ReleaseStringUTFChars(text, chars);
        }
    }

    std::lock_guard lock(g_bridge_mutex);
    if (g_queued_events.size() >= kMaxEvents) {
        g_queued_events.pop_front();
    }
    TmlPocketAndroidEvent event{
        .kind = kind,
        .action = action,
        .timestamp_nanos = timestamp_nanos,
        .key_code = key_code,
        .pointer_id = pointer_id,
        .x = x,
        .y = y,
        .pressed = pressed == JNI_TRUE ? 1 : 0,
        .focused = focused == JNI_TRUE ? 1 : 0,
        .paused = paused == JNI_TRUE ? 1 : 0,
        .request_code = request_code,
        .granted = granted == JNI_TRUE ? 1 : 0,
        .text = nullptr
    };
    g_queued_events.push_back(QueuedAndroidEvent{event, std::move(text_value)});
}

extern "C" int tml_pocket_bridge_open_url(const char* url) {
    return call_string_int("openUrl", "(Ljava/lang/String;)I", url, 0);
}

extern "C" const char* tml_pocket_bridge_get_clipboard_text() {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return nullptr;

    std::lock_guard lock(g_bridge_mutex);
    g_last_clipboard_text.clear();
    if (g_bridge_class == nullptr) {
        mobile_launcher_detach_current_thread();
        return nullptr;
    }

    const jmethodID method = env->GetStaticMethodID(
        g_bridge_class,
        "getClipboardText",
        "()Ljava/lang/String;");
    if (method == nullptr) {
        clear_exception(env);
        mobile_launcher_detach_current_thread();
        return nullptr;
    }

    const auto value = static_cast<jstring>(env->CallStaticObjectMethod(g_bridge_class, method));
    if (env->ExceptionCheck()) {
        clear_exception(env);
    } else if (value != nullptr) {
        const char* chars = env->GetStringUTFChars(value, nullptr);
        if (chars != nullptr) {
            g_last_clipboard_text = chars;
            env->ReleaseStringUTFChars(value, chars);
        }
        env->DeleteLocalRef(value);
    }
    mobile_launcher_detach_current_thread();
    return g_last_clipboard_text.empty() ? nullptr : g_last_clipboard_text.c_str();
}

extern "C" int tml_pocket_bridge_set_clipboard_text(const char* text) {
    return call_string_int("setClipboardText", "(Ljava/lang/String;)I", text, 0);
}

extern "C" int tml_pocket_bridge_set_orientation(int landscape) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[1]{};
    arguments[0].i = landscape;
    const int result = call_int(env, "setOrientation", "(I)I", arguments);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" std::int64_t tml_pocket_bridge_get_display_size() {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return 0;
    const std::int64_t result = call_long(env, "getDisplaySize", "()J", nullptr);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_set_fullscreen(int fullscreen) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[1]{};
    arguments[0].i = fullscreen;
    const int result = call_int(env, "setFullscreen", "(I)I", arguments);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_set_ime_visible(int visible) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[1]{};
    arguments[0].i = visible;
    const int result = call_int(env, "setImeVisible", "(I)I", arguments);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_show_toast(const char* message, int long_duration) {
    return call_string_int("showToast", "(Ljava/lang/String;I)I", message, long_duration);
}

extern "C" int tml_pocket_bridge_set_startup_status(
    const char* title,
    const char* detail,
    int progress_percent) {
    return call_two_string_int(
        "setStartupStatus",
        "(Ljava/lang/String;Ljava/lang/String;I)I",
        title,
        detail,
        progress_percent);
}

extern "C" int tml_pocket_bridge_set_discord_presence(
    const char* details,
    const char* state,
    int reset_timestamp) {
    return call_two_string_int(
        "setDiscordPresence",
        "(Ljava/lang/String;Ljava/lang/String;I)I",
        details ? details : "",
        state ? state : "",
        reset_timestamp);
}

extern "C" void tml_pocket_bridge_report_frame_rate(int fps) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return;
    jvalue arguments[1]{};
    arguments[0].i = fps;
    call_int(env, "reportFrameRate", "(I)I", arguments);
    mobile_launcher_detach_current_thread();
}

extern "C" int tml_pocket_bridge_set_game_state(int is_loading, int mode) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[2]{};
    arguments[0].i = is_loading;
    arguments[1].i = mode;
    const int result = call_int(env, "setGameState", "(II)I", arguments);
    mobile_launcher_detach_current_thread();
    if (is_loading == 0) {
        mobile_launcher::swappy_request_reset();
    }
    return result;
}

extern "C" void tml_pocket_bridge_report_frame_work(
    std::int64_t target_duration_nanos,
    std::int64_t actual_duration_nanos) {
    mobile_launcher::adpf_report_frame_work(target_duration_nanos, actual_duration_nanos);
}

extern "C" int tml_pocket_bridge_get_thermal_pressure() {
    return mobile_launcher::adpf_get_thermal_pressure();
}

extern "C" float tml_pocket_bridge_get_thermal_headroom() {
    return mobile_launcher::adpf_get_thermal_headroom();
}

extern "C" int tml_pocket_bridge_is_frame_pacing_active() {
    return mobile_launcher::swappy_is_active() ? 1 : 0;
}

extern "C" void tml_pocket_bridge_set_target_frame_rate(int fps) {
    mobile_launcher::swappy_set_target_fps(static_cast<std::int32_t>(fps));
}

jobject mobile_launcher_get_activity_local_ref(JNIEnv* env) {
    if (env == nullptr) return nullptr;
    std::lock_guard lock(g_bridge_mutex);
    if (g_activity == nullptr) return nullptr;
    return env->NewLocalRef(g_activity);
}

namespace mobile_launcher {

int adpf_java_report_frame_work(
    std::int32_t tid,
    std::int64_t target_duration_nanos,
    std::int64_t actual_duration_nanos) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    jvalue arguments[3]{};
    arguments[0].i = static_cast<jint>(tid);
    arguments[1].j = static_cast<jlong>(target_duration_nanos);
    arguments[2].j = static_cast<jlong>(actual_duration_nanos);
    const int result = call_int(env, "reportJavaHintWorkDuration", "(IJJ)I", arguments);
    mobile_launcher_detach_current_thread();
    return result;
}

}  // namespace mobile_launcher

extern "C" int tml_pocket_bridge_recent_process_pss_kib() {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    const int result = call_int(env, "recentProcessPssKiB", "()I", nullptr);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_hide_startup_status() {
    // Called synchronously by the game loop after its first presented frame.
    mobile_launcher::configure_game_thread_scheduling();
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return -1;
    const int result = call_int(env, "hideStartupStatus", "()I", nullptr);
    mobile_launcher_detach_current_thread();
    return result;
}

extern "C" int tml_pocket_bridge_has_permission(const char* permission) {
    JNIEnv* env = mobile_launcher_get_env();
    if (env == nullptr) return 0;
    jstring java_permission = make_string(env, permission);
    if (java_permission == nullptr) {
        mobile_launcher_detach_current_thread();
        return 0;
    }
    jvalue arguments[1]{};
    arguments[0].l = java_permission;
    const bool granted = call_bool(env, "hasPermission", "(Ljava/lang/String;)Z", arguments);
    env->DeleteLocalRef(java_permission);
    mobile_launcher_detach_current_thread();
    return granted ? 1 : 0;
}

extern "C" int tml_pocket_bridge_request_permission(const char* permission, int request_code) {
    return call_string_int("requestPermission", "(Ljava/lang/String;I)I", permission, request_code);
}

extern "C" int tml_pocket_bridge_begin_text_prompt(
    const char* title,
    int password,
    int request_code) {
    return call_string_two_int(
        "showTextPrompt",
        "(Ljava/lang/String;II)I",
        title,
        password,
        request_code);
}

extern "C" int tml_pocket_bridge_poll_event(TmlPocketAndroidEvent* event) {
    if (event == nullptr) return 0;
    std::lock_guard lock(g_bridge_mutex);
    if (g_queued_events.empty()) return 0;

    auto queued = std::move(g_queued_events.front());
    g_queued_events.pop_front();
    g_last_event_text = std::move(queued.text);
    *event = queued.event;
    event->text = g_last_event_text.empty() ? nullptr : g_last_event_text.c_str();
    return 1;
}

extern "C" int tml_pocket_bridge_take_back() {
    return g_back_requested.exchange(false) ? 1 : 0;
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeSetTouchMouseEnabled(JNIEnv*, jclass, jboolean enabled) {
    g_touch_mouse_enabled.store(enabled == JNI_TRUE);
}

extern "C" int tml_pocket_bridge_touch_mouse_enabled() {
    return g_touch_mouse_enabled.load() ? 1 : 0;
}

extern "C" int tml_pocket_bridge_take_keyboard_request() {
    return g_keyboard_requested.exchange(false) ? 1 : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_app_com_tmlpocket_core_platform_NativeCoreClr_nativeRequestControlEditor(JNIEnv*, jclass, jint editor, jboolean wait_for_scene) {
    if (editor < 1 || editor > title_editor) return JNI_FALSE;
    if (!wait_for_scene && !(editor == title_editor ? g_title_editor_available : g_world_editor_available).load()) return JNI_FALSE;
    g_editor_request.store(editor);
    return JNI_TRUE;
}

extern "C" int tml_pocket_bridge_poll_control_editor(int available) {
    g_world_editor_available.store(available != 0);
    if (!available) return 0;
    auto request = g_editor_request.load();
    return request >= 1 && request < title_editor && g_editor_request.compare_exchange_strong(request, 0) ? request : 0;
}

extern "C" int tml_pocket_bridge_take_title_editor(int available) {
    g_title_editor_available.store(available != 0);
    int request = title_editor;
    return available && g_editor_request.compare_exchange_strong(request, 0) ? 1 : 0;
}

// UTF-16 snapshots retain Android composing text, selections and deletions as edited by the IME.
namespace {
std::mutex name_mutex;
int name_session = 0;
bool name_dirty = false, name_done = false;
std::u16string name_value;
}

extern "C" int tml_pocket_name_open(const char* options, int id) {
    { std::lock_guard lock(name_mutex); name_session = id; name_value.clear(); name_dirty = name_done = false; }
    return call_string_int("openControlName", "(Ljava/lang/String;I)I", options, id);
}

extern "C" JNIEXPORT void JNICALL Java_app_com_tmlpocket_feature_game_InlineControlName_publish(
    JNIEnv* env, jobject, jint id, jstring text, jboolean done) {
    std::lock_guard lock(name_mutex);
    if (id != name_session || !text) return;
    auto len = std::min<jsize>(64, env->GetStringLength(text));
    jchar chars[64];
    env->GetStringRegion(text, 0, len, chars);
    name_value.assign(chars, chars + len);
    name_dirty = true;
    name_done = done;
}

extern "C" int tml_pocket_name_read(int id, char16_t* out, int* length) {
    std::lock_guard lock(name_mutex);
    if (id != name_session || !name_dirty) return 0;
    std::copy(name_value.begin(), name_value.end(), out);
    *length = static_cast<int>(name_value.size());
    name_dirty = false;
    return name_done ? 2 : 1;
}

extern "C" void tml_pocket_name_close(int id) {
    JNIEnv* env = mobile_launcher_get_env();
    if (!env) return;
    jvalue args[1]{}; args[0].i = id;
    call_int(env, "closeControlName", "(I)I", args);
    mobile_launcher_detach_current_thread();
}
