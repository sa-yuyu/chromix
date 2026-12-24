// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "native_features.h"
#include <atomic>
#include <jni.h>

namespace chromix::service {
using Started = void (*)(uintptr_t, uintptr_t, uintptr_t, uintptr_t, uintptr_t, uintptr_t);
static Started original;
static std::atomic<uintptr_t> entry{};
static std::atomic<const char*> status{"not_prepared"};
static JavaVM* vm;
static jclass bridge;
static jmethodID wake;

// The verified ABI passes WeakPtr in two registers. Forward ownership once.
// Chrome can still reject an expired weak pointer. This only wakes retries,
// and the existing socket peer check and protocol handshake remain mandatory.
static void started(uintptr_t weak, uintptr_t owner, uintptr_t thread, uintptr_t server,
                    uintptr_t factory, uintptr_t address) {
    const bool mayListen = owner && thread && server;
    original(weak, owner, thread, server, factory, address);
    JNIEnv* env = nullptr;
    if (!mayListen || vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK
            || env->ExceptionCheck()) return;
    env->CallStaticVoidMethod(bridge, wake);
    if (env->ExceptionCheck()) env->ExceptionClear();
}

// Installed once on Chrome's UI thread. Chrome delivers started on the same thread.
static bool install(JNIEnv* env, jclass cls, NativeHook hook) {
    if (original) return true;
    const auto target = entry.exchange(0);
    if (!target || !hook || env->GetJavaVM(&vm) != JNI_OK) return false;
    wake = env->GetStaticMethodID(cls, "onServiceStarted", "()V");
    if (!wake) { env->ExceptionClear(); return false; }
    bridge = static_cast<jclass>(env->NewGlobalRef(cls));
    if (!bridge) { env->ExceptionClear(); return false; }
    if (hook(reinterpret_cast<void*>(target), reinterpret_cast<void*>(started),
             reinterpret_cast<void**>(&original)) == 0 && original) return true;
    env->DeleteGlobalRef(bridge);
    bridge = nullptr;
    original = nullptr;
    return false;
}
}  // namespace chromix::service
