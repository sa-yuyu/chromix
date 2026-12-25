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

// Reads chunked root specs with optional shared blob references.
// Holds at most one JNI local element reference at a time and leaves no pending exception.
template<typename ByteArray, typename Env, typename String, typename Array, typename IntArray>
std::optional<RawRootSpec> readChunkedRootSpec(
        Env* env, String secret, Array keys, Array worlds,
        IntArray chunk_counts, Array chunk_blob_keys, Array chunk_bytes, uint32_t flags) {
    RawRootSpec spec;
    if (!keys || !worlds || !chunk_counts || !chunk_blob_keys || !chunk_bytes
            || !readString(env, secret, spec.secret) || spec.secret.empty()) return {};
    spec.flags = flags;
    const auto script_count = env->GetArrayLength(keys);
    if (readFailed(env) || script_count < 0) return {};
    const auto worlds_len = env->GetArrayLength(worlds);
    if (readFailed(env) || worlds_len != script_count) return {};
    const auto counts_len = env->GetArrayLength(chunk_counts);
    if (readFailed(env) || counts_len != script_count) return {};
    const auto total_chunks = env->GetArrayLength(chunk_blob_keys);
    if (readFailed(env) || total_chunks < 0) return {};
    const auto bytes_len = env->GetArrayLength(chunk_bytes);
    if (readFailed(env) || bytes_len != total_chunks) return {};

    std::vector<int32_t> counts(static_cast<size_t>(script_count));
    if (script_count > 0) {
        env->GetIntArrayRegion(chunk_counts, 0, script_count, counts.data());
        if (readFailed(env)) return {};
    }
    int64_t expected_chunks = 0;
    for (int32_t c : counts) {
        if (c < 0) return {};
        expected_chunks += c;
    }
    if (expected_chunks != total_chunks) return {};

    auto readBytes = [&](ByteArray bytes, std::string& out) {
        const auto size = env->GetArrayLength(bytes);
        if (readFailed(env) || size < 0) return false;
        if (size == 0) return true;
        out.resize(static_cast<size_t>(size));
        env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<int8_t*>(out.data()));
        return !readFailed(env);
    };

    spec.scripts.reserve(static_cast<size_t>(script_count));
    int chunk_idx = 0;
    for (int i = 0; i < script_count; ++i) {
        auto element = [&](Array array, int index, auto read) {
            auto ref = env->GetObjectArrayElement(array, index);
            const bool ok = !readFailed(env) && ref && read(ref);
            if (ref) env->DeleteLocalRef(ref);
            return ok;
        };
        RawScriptItem item;
        if (!element(keys, i, [&](auto ref) { return readString(env, static_cast<String>(ref), item.key); })
                || !element(worlds, i, [&](auto ref) { return readBytes(static_cast<ByteArray>(ref), item.world_name); })) {
            return {};
        }
        const int32_t c_count = counts[static_cast<size_t>(i)];
        item.chunks.reserve(static_cast<size_t>(c_count));
        for (int32_t j = 0; j < c_count; ++j, ++chunk_idx) {
            RawChunk chunk;
            {
                auto key_ref = env->GetObjectArrayElement(chunk_blob_keys, chunk_idx);
                if (readFailed(env)) {
                    if (key_ref) env->DeleteLocalRef(key_ref);
                    return {};
                }
                if (key_ref) {
                    const bool ok = readString(env, static_cast<String>(key_ref), chunk.blob_key);
                    env->DeleteLocalRef(key_ref);
                    if (!ok) return {};
                }
            }
            {
                auto bytes_ref = env->GetObjectArrayElement(chunk_bytes, chunk_idx);
                if (readFailed(env)) {
                    if (bytes_ref) env->DeleteLocalRef(bytes_ref);
                    return {};
                }
                if (bytes_ref) {
                    std::string buf;
                    const bool ok = readBytes(static_cast<ByteArray>(bytes_ref), buf);
                    env->DeleteLocalRef(bytes_ref);
                    if (!ok) return {};
                    chunk.data = std::move(buf);
                } else if (chunk.blob_key.empty()) {
                    // Inline chunks must always provide bytes.
                    return {};
                }
            }
            item.chunks.push_back(std::move(chunk));
        }
        spec.scripts.push_back(std::move(item));
    }
    return spec;
}

}  // namespace chromix::inheritance
