// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <jni.h>
#include <string>

namespace chromix {
using NativeHook = int (*)(void*, void*, void**);
namespace devtools { class Image; }
namespace verified { struct LocatorCache; }

namespace download {
void prepare(uintptr_t entry, uintptr_t release);
const char* activateOnUiThread(NativeHook hook);
int64_t hold();
bool finish(int64_t id, bool allow);
}

namespace restore {
void prepare(uintptr_t entry);
bool begin(NativeHook hook);
bool held(bool release);
}

namespace inheritance {
bool prepared();
std::string unavailable(const std::string& build_id, const std::string& reason);
std::string prepare(devtools::Image& image, uintptr_t base, const std::string& build_id, bool supported_host,
                    int chrome_major = 0, const verified::LocatorCache* cached = nullptr,
                    verified::LocatorCache* updated = nullptr, bool* cache_hit = nullptr);
std::string activateOnUiThread();
void detectPageField(NativeHook hook);
bool updateRoot(JNIEnv* env, jstring secret, jobjectArray keys, jobjectArray worlds,
                jintArray chunk_counts, jobjectArray chunk_blob_keys, jobjectArray chunk_bytes, jint flags);
void removeRoot(JNIEnv* env, jstring secret);
jobjectArray takeInherited(JNIEnv* env, jstring session);
std::string status();
}
}  // namespace chromix
