// SPDX-License-Identifier: GPL-3.0-or-later
#include "native_features.h"
#include "download_decision.h"

#include <android/log.h>
#include <atomic>
#include <mutex>
#include <thread>

namespace chromix::download {
using CanDownload = void (*)(void*, const void*, const void*, State*);
static std::atomic<CanDownload> original;
static std::atomic<Release> release;
static std::mutex activation_mutex;
static uintptr_t prepared_entry, prepared_release;
static thread_local Decisions decisions;
static thread_local unsigned depth;

struct ProxyState : State {
    uint64_t token;
    std::thread::id owner;
    std::atomic<bool> invoked{false};
};

static void destroyProxy(State* state) {
    delete static_cast<ProxyState*>(state);
}

// Chrome consumes one reference synchronously. Keep a second reference until
// the delegate returns. Heap-allocate the proxy and bind it to (owner, token)
// so a late async callback cannot touch a later request or wrong thread.
static void decide(State* state, bool allowed) {
    auto* proxy = static_cast<ProxyState*>(state);
    if (proxy->owner != std::this_thread::get_id()) return;
    proxy->invoked.store(true, std::memory_order_release);
    decisions.decideFor(proxy->token, allowed, release);
}

static void intercept(void* self, const void* url, const void* method, State* callback) {
    auto invoke = original.load(std::memory_order_acquire);
    if (!invoke) {
        // A concurrent entry waits for the installer to publish the trampoline.
        std::lock_guard<std::mutex> lock(activation_mutex);
        invoke = original.load(std::memory_order_acquire);
        if (!invoke) return;
    }
    ++depth;
    if (!callback || depth != 1) {
        // A nested Java delegate must not claim its caller's callback.
        invoke(self, url, method, callback);
        --depth;
        return;
    }
    const uint64_t token = decisions.begin(callback);
    auto* proxy = new ProxyState{{2, decide, destroyProxy}, token, std::this_thread::get_id(), false};
    invoke(self, url, method, proxy);
    // An early return without Run must release Chrome's callback without forcing false unless held.
    if (!proxy->invoked.load(std::memory_order_acquire)) decisions.cancelFor(token, release);
    if (proxy->refs.fetch_sub(1, std::memory_order_acq_rel) == 1) {
        proxy->destroy(proxy);
    }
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

const char* activateOnUiThread(NativeHook hook) {
    std::lock_guard<std::mutex> lock(activation_mutex);
    if (original && release) return "installed";
    if (!prepared_entry || !prepared_release) return "not_prepared";
    if (!hook) return "hook_unavailable";
    const auto drop = reinterpret_cast<Release>(prepared_release);
    void* trampoline = nullptr;
    release.store(drop, std::memory_order_release);
    int result = hook(reinterpret_cast<void*>(prepared_entry), reinterpret_cast<void*>(intercept),
                      &trampoline);
    prepared_entry = prepared_release = 0;
    if (result != 0 || !trampoline) {
        release.store(nullptr, std::memory_order_release);
        __android_log_print(ANDROID_LOG_WARN, "ChromixDevTools", "Download confirmation hook unavailable: %d", result);
        return "install_failed";
    }
    original.store(reinterpret_cast<CanDownload>(trampoline), std::memory_order_release);
    return "installed";
}

int64_t hold() {
    return depth == 1 ? decisions.hold() : 0;
}

bool finish(int64_t id, bool allow) {
    return decisions.finish(id, allow, release);
}
}  // namespace chromix::download
