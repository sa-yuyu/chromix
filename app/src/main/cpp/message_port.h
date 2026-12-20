// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

// Only the verified WebContents call that transfers our
// temporary endpoint may address a child. Chrome retains origin checks and ownership.
#include <unistd.h>
#include <sys/syscall.h>

namespace chromix::ports {
using Dispatch = void(*)(void*, const void*, const void*, const void*, void*);
struct Route {
    void* main;
    void* target;
    bool delivered = false;
};
thread_local Route* in_flight = nullptr;
std::atomic<uintptr_t> checked_entry{};
uintptr_t checked_caller = 0;
void* previous_dispatch = nullptr;

// Published once under prepare_mutex before the UI thread can install the hook.
void prepare(verified::FramePort route) {
#if defined(__aarch64__)
    if (!route.dispatch || !route.caller) return;
    checked_caller = route.caller;
    checked_entry.store(route.dispatch, std::memory_order_release);
#endif
}

void dispatchMessage(void* frame, const void* src_frame, const void* src, const void* dst, void* msg) {
    // Check the caller as well as the UI-thread dynamic scope of our own WebContents call.
    auto* route=in_flight;
    auto caller=reinterpret_cast<uintptr_t>(__builtin_extract_return_addr(__builtin_return_address(0)));
    if (route && !route->delivered && frame==route->main && !src && dst && msg &&
            caller==checked_caller) {
        frame=route->target;
        route->delivered=true;
        in_flight=nullptr;
    }
    auto forward=reinterpret_cast<Dispatch>(__atomic_load_n(&previous_dispatch,__ATOMIC_ACQUIRE));
    if (forward) forward(frame,src_frame,src,dst,msg);
}

inline bool clearIfException(JNIEnv* env) {
    if (!env->ExceptionCheck()) return false;
    env->ExceptionClear();
    return true;
}

jmethodID resolveNativePointerMethod(JNIEnv* env, jclass frameClass) {
    auto get = env->GetMethodID(frameClass, "getNativePointer", "()J");
    if (!clearIfException(env) && get) return get;
    get = env->GetMethodID(frameClass, "getNativePtr", "()J");
    if (!clearIfException(env) && get) return get;
    return nullptr;
}

// RenderFrameHostAndroid owns the native association. These values only exist
// during the synchronous browser UI call. Chrome retains ownership of the message.
void* nativeFrame(JNIEnv* env, jobject jframe, jmethodID getPtr) {
    auto address = static_cast<uintptr_t>(env->CallLongMethod(jframe, getPtr));
    if (clearIfException(env) || !address || (address & 7)) return nullptr;
    if (address > UINTPTR_MAX - 16) return nullptr;
    void* ptr = nullptr;
    std::memcpy(&ptr, reinterpret_cast<void*>(address + 8), sizeof(ptr));
    return (reinterpret_cast<uintptr_t>(ptr) & 7) == 0 ? ptr : nullptr;
}
}
extern "C" JNIEXPORT jint JNICALL
Java_io_github_chromix_host_ChromeMessagePort_sendToFrame(JNIEnv* env, jclass, jobject wc, jobject root, jobject chosen,
    jobject payload, jstring source, jstring origin, jobjectArray array, jobject post_method) {
    using namespace chromix::ports;
    if (in_flight || syscall(SYS_gettid) != getpid() || !root || !chosen || !wc || !origin || !array) return 1;
    if (env->GetArrayLength(array) != 1 || clearIfException(env)
            || env->IsSameObject(root, chosen) || clearIfException(env)) return 1;
    auto entry = checked_entry.load(std::memory_order_acquire);
    if (!entry || !native_hook) return 2;
    auto frameClass = env->GetObjectClass(root);
    if (clearIfException(env) || !frameClass) return 3;
    auto get = resolveNativePointerMethod(env, frameClass);
    if (!get) return 3;
    jboolean sameType = env->IsInstanceOf(chosen, frameClass);
    if (clearIfException(env) || !sameType) return 3;
    if (!post_method) return 4;
    auto post = env->FromReflectedMethod(post_method);
    if (clearIfException(env) || !post) return 4;
    auto* main = nativeFrame(env, root, get);
    if (!main) return 5;
    auto* child = nativeFrame(env, chosen, get);
    if (!child || main == child || std::memcmp(main, child, sizeof(void*))) return 6;
    static bool installed = false;
    if (!installed) {
        if (native_hook(reinterpret_cast<void*>(entry), reinterpret_cast<void*>(dispatchMessage), &previous_dispatch) != 0
                || !__atomic_load_n(&previous_dispatch, __ATOMIC_ACQUIRE)) return 7;
        installed = true;
    }
    Route once{main, child};
    in_flight = &once;
    env->CallVoidMethod(wc, post, payload, source, origin, array);
    in_flight = nullptr;
    bool threw = clearIfException(env);
    return once.delivered && !threw ? 0 : 8;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_ChromeMessagePort_childSupported(JNIEnv*, jclass) {
    return chromix::ports::checked_entry.load(std::memory_order_acquire) != 0;
}
