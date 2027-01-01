#include "jni_entry.hpp"

#include <array>
#include <atomic>
#include <cstddef>
#include <mutex>
#include <pthread.h>
#include <cstring>

#include "logger.hpp"

namespace {
// Return values shared with HardwareMouse.Read. A keyboard never supplies mouse buttons.
enum MouseSource { Touch = 0, Absolute = 1, AbsoluteChanged = 2, Relative = 3, Keyboard = 4 };

struct MouseSample {
    float x, y;
    int buttons;
};

// Hot flags and latest pointer values are atomic so per-frame reads and per-motion writes
// never contend on a mutex. Only button-transition replay edges share edge_mutex.
std::atomic<bool> keyboard_active{false};
std::atomic<bool> relative_mouse{false};
std::atomic<bool> mouse_available{false};
std::atomic<bool> mouse_changed{false};
std::atomic<uint32_t> latest_x_bits{0};
std::atomic<uint32_t> latest_y_bits{0};
std::atomic<int> latest_buttons{0};
std::mutex edge_mutex;
constexpr std::size_t kMouseEdgeCapacity = 64;
MouseSample mouse_edges[kMouseEdgeCapacity]{};
std::size_t mouse_edge_head = 0;
std::atomic<std::size_t> mouse_edge_count{0};
std::atomic<bool> g_hw_input_active{false};

uint32_t float_bits(float value) {
    uint32_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    return bits;
}

float bits_float(uint32_t bits) {
    float value = 0.0f;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

void update_hw_input_fast_flag() {
    g_hw_input_active.store(
        keyboard_active.load(std::memory_order_relaxed) ||
        relative_mouse.load(std::memory_order_relaxed) ||
        mouse_available.load(std::memory_order_relaxed) ||
        mouse_edge_count.load(std::memory_order_relaxed) > 0,
        std::memory_order_release);
}
std::atomic<JavaVM*> g_vm{nullptr};
pthread_key_t g_detach_key{};
std::atomic<bool> g_detach_key_ready{false};
thread_local JNIEnv* t_jni_env = nullptr;

void detach_thread_on_exit(void* vm_ptr) {
    auto* vm = static_cast<JavaVM*>(vm_ptr);
    t_jni_env = nullptr;
    if (vm != nullptr && g_vm.load(std::memory_order_acquire) == vm) {
        vm->DetachCurrentThread();
    }
}
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_vm.store(vm, std::memory_order_release);
    if (pthread_key_create(&g_detach_key, detach_thread_on_exit) == 0) {
        g_detach_key_ready.store(true, std::memory_order_release);
    }
    mobile_launcher::capture_standard_streams();
    mobile_launcher::log_info("JNI_OnLoad");
    return JNI_VERSION_1_6;
}

JNIEXPORT void JNICALL JNI_OnUnload(JavaVM*, void*) {
    g_vm.store(nullptr, std::memory_order_release);
    if (g_detach_key_ready.exchange(false, std::memory_order_acq_rel)) {
        pthread_key_delete(g_detach_key);
    }
}

JNIEnv* mobile_launcher_get_env() {
    // Cached per attached thread; cleared by the pthread destructor before DetachCurrentThread.
    if (t_jni_env != nullptr) {
        return t_jni_env;
    }
    JavaVM* vm = g_vm.load(std::memory_order_acquire);
    if (vm == nullptr) {
        return nullptr;
    }

    JNIEnv* env = nullptr;
    const jint result = vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (result == JNI_OK) {
        t_jni_env = env;
        return env;
    }

    if (result == JNI_EDETACHED && vm->AttachCurrentThread(&env, nullptr) == JNI_OK) {
        if (g_detach_key_ready.load(std::memory_order_acquire)) {
            pthread_setspecific(g_detach_key, vm);
        }
        t_jni_env = env;
        return env;
    }

    return nullptr;
}

void mobile_launcher_detach_current_thread() {
    // Attached native threads detach automatically on thread exit via g_detach_key.
    // Leaving this as a no-op prevents re-entrant callers from detaching an outer
    // frame and avoids per-frame ART attach/detach churn on API 31-32 ADPF fallback.
}

extern "C" void* rs_bridge_get_jni_env() {
    return static_cast<void*>(mobile_launcher_get_env());
}

extern "C" void rs_bridge_detach_current_thread() {
    mobile_launcher_detach_current_thread();
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_feature_game_GameHostActivity_nativeSetHardwareKeyboard(JNIEnv*, jobject, jboolean active) {
    keyboard_active.store(active == JNI_TRUE, std::memory_order_release);
    update_hw_input_fast_flag();
}

extern "C" JNIEXPORT void JNICALL
Java_app_com_tmlpocket_feature_game_GameHostActivity_nativeSurfaceMouse(JNIEnv*, jobject, jfloat x, jfloat y, jint buttons) {
    if (buttons < 0) {
        const bool relative = buttons == -1;
        // Merge repeated relative-mode / disconnect signals into one state publication.
        if (relative && relative_mouse.load(std::memory_order_acquire) &&
            !mouse_available.load(std::memory_order_acquire) &&
            mouse_edge_count.load(std::memory_order_acquire) == 0) {
            return;
        }
        relative_mouse.store(relative, std::memory_order_release);
        mouse_available.store(false, std::memory_order_release);
        mouse_changed.store(false, std::memory_order_release);
        {
            std::lock_guard lock(edge_mutex);
            mouse_edge_head = 0;
            mouse_edge_count.store(0, std::memory_order_relaxed);
        }
        update_hw_input_fast_flag();
        return;
    }

    const bool was_available = mouse_available.load(std::memory_order_acquire);
    const int previous = was_available ? latest_buttons.load(std::memory_order_relaxed) : 0;
    relative_mouse.store(false, std::memory_order_release);
    latest_x_bits.store(float_bits(x), std::memory_order_relaxed);
    latest_y_bits.store(float_bits(y), std::memory_order_relaxed);
    latest_buttons.store(buttons, std::memory_order_relaxed);
    if (!was_available) {
        mouse_available.store(true, std::memory_order_release);
    }
    mouse_changed.store(true, std::memory_order_release);
    if (previous != buttons) {
        std::lock_guard lock(edge_mutex);
        std::size_t count = mouse_edge_count.load(std::memory_order_relaxed);
        if (count >= kMouseEdgeCapacity) {
            mouse_edge_head = 0;
            count = 0;
        }
        mouse_edges[(mouse_edge_head + count) % kMouseEdgeCapacity] = {x, y, buttons};
        mouse_edge_count.store(count + 1, std::memory_order_release);
    }
    update_hw_input_fast_flag();
}

extern "C" int tml_pocket_read_surface_mouse(float* x, float* y, int* buttons) {
    if (!g_hw_input_active.load(std::memory_order_acquire)) return Touch;
    if (relative_mouse.load(std::memory_order_acquire)) return Relative;
    if (!mouse_available.load(std::memory_order_acquire)) {
        return keyboard_active.load(std::memory_order_acquire) ? Keyboard : Touch;
    }

    {
        std::lock_guard lock(edge_mutex);
        if (mouse_edge_count.load(std::memory_order_relaxed) > 0) {
            const MouseSample sample = mouse_edges[mouse_edge_head];
            mouse_edge_head = (mouse_edge_head + 1) % kMouseEdgeCapacity;
            mouse_edge_count.fetch_sub(1, std::memory_order_release);
            *x = sample.x;
            *y = sample.y;
            *buttons = sample.buttons;
            return AbsoluteChanged;
        }
    }
    // Acquire-exchange synchronizes with the producer's release store after x/y/buttons writes.
    const bool changed = mouse_changed.exchange(false, std::memory_order_acq_rel);
    *x = bits_float(latest_x_bits.load(std::memory_order_relaxed));
    *y = bits_float(latest_y_bits.load(std::memory_order_relaxed));
    *buttons = latest_buttons.load(std::memory_order_relaxed);
    return changed ? AbsoluteChanged : Absolute;
}
