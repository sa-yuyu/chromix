// SPDX-License-Identifier: GPL-3.0-or-later
#include "native_features.h"
#include "download_decision.h"

#include <android/log.h>
#include <mutex>

namespace chromix::download {
using CanDownload = void (*)(void*, const void*, const void*, State*);
static CanDownload original;
static Release release;
static std::mutex activation_mutex;
static uintptr_t prepared_entry, prepared_release;
static thread_local Decisions decisions;
static thread_local unsigned depth;

// Chrome consumes one reference synchronously. Keep a second reference until
// the delegate returns. The real OnceCallback never crosses JNI.
static void decide(State*, bool allowed) {
    decisions.decide(allowed, release);
}

static void intercept(void* self, const void* url, const void* method, State* callback) {
    ++depth;
    if (!callback || depth != 1) {
        // A nested Java delegate must not claim its caller's callback.
        original(self, url, method, callback);
        --depth;
        return;
    }
    State proxy{2, decide, [](State*) {}};
    decisions.begin(callback);
    original(self, url, method, &proxy);
    // An early return without Run must still consume Chrome's reference.
    decisions.decide(false, release);
    --depth;
}

void prepare(uintptr_t entry, uintptr_t drop) {
    if (!entry || !drop) {
        __android_log_print(ANDROID_LOG_WARN, "ChromixDevTools", "Download callback/release not verified");
        return;
    }
    std::lock_guard<std::mutex> lock(activation_mutex);
    prepared_entry = entry;
    prepared_release = drop;
}

void activateOnUiThread(NativeHook hook) {
    std::lock_guard<std::mutex> lock(activation_mutex);
    if (!prepared_entry || !hook || original) return;
    release = reinterpret_cast<Release>(prepared_release);
    int result = hook(reinterpret_cast<void*>(prepared_entry), reinterpret_cast<void*>(intercept),
                      reinterpret_cast<void**>(&original));
    prepared_entry = prepared_release = 0;
    if (result != 0 || !original) __android_log_print(ANDROID_LOG_WARN, "ChromixDevTools",
            "Download confirmation hook unavailable: %d", result);
}

int64_t hold() {
    return depth == 1 ? decisions.hold() : 0;
}

bool finish(int64_t id, bool allow) {
    return decisions.finish(id, allow, release);
}
}  // namespace chromix::download
