// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "inheritance_cache.h"

#include <optional>

namespace chromix::inheritance {

// These optional bridge calls must leave the host free of pending Java exceptions.
inline bool readFailed(auto* env) {
    if (!env->ExceptionCheck()) return false;
    env->ExceptionClear();
    return true;
}

inline bool readString(auto* env, auto value, std::string& out) {
    if (!value) return false;
    const char* chars = env->GetStringUTFChars(value, nullptr);
    const bool ok = !readFailed(env) && chars;
    if (ok) out.assign(chars);
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return ok;
}

// Keep at most one array element referenced. Only return a complete snapshot.
template<typename ByteArray, typename Env, typename String, typename Array>
std::optional<RootSpec> readRootSpec(Env* env, String secret, Array keys, Array sources, Array worlds, uint32_t flags) {
    RootSpec spec;
    if (!keys || !sources || !worlds || !readString(env, secret, spec.secret) || spec.secret.empty()) return {};
    spec.flags = flags;
    const auto count = env->GetArrayLength(keys);
    if (readFailed(env)) return {};
    for (auto array : {sources, worlds}) {
        const auto length = env->GetArrayLength(array);
        if (readFailed(env) || length != count) return {};
    }
    auto readBytes = [&](ByteArray bytes, std::string& out) {
        const auto size = env->GetArrayLength(bytes);
        if (readFailed(env)) return false;
        if (size == 0) return true;
        out.resize(size);
        env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<int8_t*>(out.data()));
        return !readFailed(env);
    };
    spec.scripts.reserve(count);
    for (int i = 0; i < count; ++i) {
        auto element = [&](Array array, auto read) {
            auto ref = env->GetObjectArrayElement(array, i);
            const bool ok = !readFailed(env) && ref && read(ref);
            if (ref) env->DeleteLocalRef(ref);
            return ok;
        };
        ScriptItem item;
        if (!element(keys, [&](auto ref) { return readString(env, static_cast<String>(ref), item.key); })
                || !element(sources, [&](auto ref) { return readBytes(static_cast<ByteArray>(ref), item.source); })
                || !element(worlds, [&](auto ref) { return readBytes(static_cast<ByteArray>(ref), item.world_name); })) return {};
        spec.scripts.push_back(std::move(item));
    }
    return spec;
}

}  // namespace chromix::inheritance
