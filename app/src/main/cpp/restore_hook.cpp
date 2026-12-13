// SPDX-License-Identifier: GPL-3.0-or-later
#include "native_features.h"

#include <android/log.h>
#include <atomic>
#include <chrono>
#include <mutex>

namespace chromix::restore {
using Clock = std::chrono::steady_clock;
static std::atomic<uintptr_t> entry{};
static std::mutex hook_mutex;
static void (*original)(void*);
static thread_local bool armed;
static thread_local void* controller_id;
static thread_local Clock::time_point expires;

static void load(void* controller) {
    // The pointer is only an identity token. Chrome owns it and performs the replay via TabImpl.
    if (controller_id ? controller_id == controller : armed) {
        if (Clock::now() < expires) {
            controller_id = controller;
            return;
        }
        // A real load after expiry supersedes the scheduled Java replay.
        controller_id = nullptr;
    }
    original(controller);
}

void prepare(uintptr_t address) {
    if (address) entry = address;
    else __android_log_print(ANDROID_LOG_WARN, "ChromixDevTools", "Restore signature not verified");
}

bool begin(NativeHook hook) {
    const uintptr_t p = entry.load();
    if (!hook || !p || armed || controller_id) return false;
    {
        std::lock_guard<std::mutex> lock(hook_mutex);
        if (!original && (hook(reinterpret_cast<void*>(p), reinterpret_cast<void*>(load),
                               reinterpret_cast<void**>(&original)) != 0 || !original)) {
            __android_log_print(ANDROID_LOG_WARN, "ChromixDevTools", "Restore hook unavailable");
            return false;
        }
    }
    expires = Clock::now() + std::chrono::milliseconds(2400);
    armed = true;
    return true;
}

bool held(bool release) {
    armed = false;
    // Expiration stops suppression but does not undo a previously suppressed load.
    const bool pending = controller_id != nullptr;
    if (release) controller_id = nullptr;
    return pending;
}
}  // namespace chromix::restore
