// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "page_field.h"
#include <algorithm>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <memory>
#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <utility>
#include <vector>

namespace chromix::inheritance {

constexpr uint32_t kFlagEnableFetch = 1u;

struct SourceChunk {
    std::string inline_data;
    std::shared_ptr<const std::string> shared;

    std::string_view view() const {
        return shared ? std::string_view(*shared) : std::string_view(inline_data);
    }
};

struct ScriptItem {
    std::string key;
    std::string source;
    std::string world_name;
    std::vector<SourceChunk> chunks{};

    bool emptySource() const {
        if (chunks.empty()) return source.empty();
        for (const auto& chunk : chunks) {
            if (!chunk.view().empty()) return false;
        }
        return true;
    }

    std::string_view sourceView(std::string& scratch) const {
        if (chunks.empty()) return source;
        if (chunks.size() == 1) return chunks[0].view();
        size_t total = 0;
        for (const auto& chunk : chunks) total += chunk.view().size();
        scratch.clear();
        scratch.reserve(total);
        for (const auto& chunk : chunks) scratch.append(chunk.view());
        return scratch;
    }
};

struct RawChunk {
    std::string blob_key;
    std::optional<std::string> data;
};

struct RawScriptItem {
    std::string key;
    std::string world_name;
    std::vector<RawChunk> chunks;
};

struct RawRootSpec {
    std::string secret;
    uint32_t flags = 0;
    std::vector<RawScriptItem> scripts;
};

struct RootSpec {
    std::string secret;
    uint32_t flags = 0;
    std::vector<ScriptItem> scripts;
    page_restore::PageField page{};
};

struct InheritedRecord {
    std::string root_secret;
    std::vector<std::pair<std::string, std::string>> registrations;  // (key, identifier)
    bool auto_attach_dispatched = false;
    bool fetch_enabled = false;
    std::chrono::steady_clock::time_point created_at{};
};

// Bounded store of root script specs and unclaimed child inheritance records.
// Callers must hold their external mutex.
class InheritanceCache {
public:
    static constexpr size_t kMaxInherited = 512;
    static constexpr auto kRecordTtl = std::chrono::seconds(60);

    using Clock = std::chrono::steady_clock;

    void updateRoot(RootSpec spec) {
        auto& root = roots_[spec.secret];
        spec.page = std::move(root.page);
        root = std::move(spec);
        pruneBlobs();
    }

    // Resolves shared immutable blobs across tabs. Returns false without modifying
    // existing state if any referenced blob_key is absent and no data was supplied.
    bool updateRootChunks(RawRootSpec raw) {
        RootSpec spec;
        spec.secret = std::move(raw.secret);
        spec.flags = raw.flags;
        spec.scripts.reserve(raw.scripts.size());
        std::unordered_map<std::string, std::shared_ptr<const std::string>> created;
        for (auto& raw_item : raw.scripts) {
            ScriptItem item;
            item.key = std::move(raw_item.key);
            item.world_name = std::move(raw_item.world_name);
            if (raw_item.chunks.size() == 1 && raw_item.chunks[0].blob_key.empty()) {
                if (!raw_item.chunks[0].data.has_value()) return false;
                item.source = std::move(*raw_item.chunks[0].data);
            } else {
                item.chunks.reserve(raw_item.chunks.size());
                for (auto& raw_chunk : raw_item.chunks) {
                    if (raw_chunk.blob_key.empty()) {
                        if (!raw_chunk.data.has_value()) return false;
                        item.chunks.push_back(SourceChunk{std::move(*raw_chunk.data), {}});
                        continue;
                    }
                    std::shared_ptr<const std::string> shared;
                    if (auto it = blobs_.find(raw_chunk.blob_key); it != blobs_.end()) {
                        shared = it->second.lock();
                    }
                    if (!shared) {
                        if (auto it = created.find(raw_chunk.blob_key); it != created.end()) {
                            shared = it->second;
                        }
                    }
                    if (!shared) {
                        if (!raw_chunk.data.has_value()) return false;
                        shared = std::make_shared<const std::string>(std::move(*raw_chunk.data));
                        created.emplace(raw_chunk.blob_key, shared);
                    }
                    item.chunks.push_back(SourceChunk{{}, std::move(shared)});
                }
            }
            spec.scripts.push_back(std::move(item));
        }
        for (const auto& [key, ptr] : created) {
            blobs_[key] = ptr;
        }
        auto& root = roots_[spec.secret];
        spec.page = std::move(root.page);
        root = std::move(spec);
        pruneBlobs();
        return true;
    }

    bool wantsPageSample(const std::string& secret, page_restore::Sample step) const {
        const auto it = roots_.find(secret);
        if (it == roots_.end() || !(it->second.flags & kFlagEnableFetch)) return false;
        return step == page_restore::Sample::Before
            || (step == page_restore::Sample::After && it->second.page.before.valid);
    }

    bool observePage(const std::string& secret, page_restore::Sample step,
                     page_restore::Snapshot state, std::string_view expected) {
        const auto it = roots_.find(secret);
        if (it == roots_.end() || !(it->second.flags & kFlagEnableFetch)) return false;
        it->second.page.observe(step, state, expected);
        return true;
    }

    size_t removeRoot(const std::string& secret) {
        roots_.erase(secret);
        pruneBlobs();
        return std::erase_if(inherited_, [&](const auto& pair) {
            return pair.second.root_secret == secret;
        });
    }

    bool emptyRoots() const { return roots_.empty(); }
    size_t blobCount() const { return blobs_.size(); }

    bool findRoot(const std::string& secret, RootSpec& out) const {
        auto it = roots_.find(secret);
        if (it == roots_.end()) return false;
        out = it->second;
        return true;
    }

    void putInherited(std::string sid, InheritedRecord record,
                      Clock::time_point now = Clock::now()) {
        record.created_at = now;
        pruneExpired(now);
        if (inherited_.find(sid) == inherited_.end()) {
            while (inherited_.size() >= kMaxInherited) {
                auto oldest = std::min_element(
                        inherited_.begin(), inherited_.end(),
                        [](const auto& a, const auto& b) {
                            return a.second.created_at < b.second.created_at;
                        });
                if (oldest == inherited_.end()) break;
                inherited_.erase(oldest);
            }
        }
        inherited_[std::move(sid)] = std::move(record);
    }

    bool takeInherited(const std::string& sid, InheritedRecord& out,
                       Clock::time_point now = Clock::now()) {
        auto it = inherited_.find(sid);
        if (it == inherited_.end()) return false;
        if (now - it->second.created_at > kRecordTtl) {
            inherited_.erase(it);
            return false;
        }
        out = std::move(it->second);
        inherited_.erase(it);
        return true;
    }

    size_t inheritedCount() const { return inherited_.size(); }

private:
    void pruneExpired(Clock::time_point now) {
        std::erase_if(inherited_, [&](const auto& pair) {
            return now - pair.second.created_at > kRecordTtl;
        });
    }

    void pruneBlobs() {
        std::erase_if(blobs_, [](const auto& pair) {
            return pair.second.expired();
        });
    }

    std::unordered_map<std::string, RootSpec> roots_;
    std::unordered_map<std::string, std::weak_ptr<const std::string>> blobs_;
    std::unordered_map<std::string, InheritedRecord> inherited_;
};

// Reads Chromium's arm64 libc++ std::string (little-endian SSO: high bit of byte 23 = long).
inline bool readLibcxxString(const void* addr, std::string_view& out) {
    if (!addr) return false;
    const auto* bytes = static_cast<const uint8_t*>(addr);
    const int8_t tag = static_cast<int8_t>(bytes[23]);
    if (tag < 0) {
        const char* data = nullptr;
        size_t size = 0;
        std::memcpy(&data, bytes, sizeof(data));
        std::memcpy(&size, bytes + 8, sizeof(size));
        if (!data || size > 32u * 1024u * 1024u) return false;
        out = std::string_view(data, size);
        return true;
    }
    const size_t size = static_cast<uint8_t>(tag);
    if (size > 22) return false;
    out = std::string_view(reinterpret_cast<const char*>(bytes), size);
    return true;
}

template <class F>
inline bool visitCookieScripts(const void* cookie, uint32_t stride, uint32_t id_offset,
                               uint32_t source_offset, uint32_t is_set_offset, F visit) {
    if (!cookie || stride < 0x40) return false;
    const void* browser_state = nullptr;
    std::memcpy(&browser_state, cookie, sizeof(browser_state));
    if (!browser_state) return false;
    const uint8_t* data = nullptr;
    size_t count = 0;
    std::memcpy(&data, browser_state, sizeof(data));
    std::memcpy(&count, static_cast<const uint8_t*>(browser_state) + 8, sizeof(count));
    if (!data || count == 0 || count > 2048) return false;
    for (size_t i = 0; i < count; ++i) {
        const uint8_t* entry = data + i * stride;
        uint32_t is_set = 0;
        std::memcpy(&is_set, entry + is_set_offset, sizeof(is_set));
        if (is_set != 1) continue;
        std::string_view id, source;
        if (!readLibcxxString(entry + id_offset, id) || !readLibcxxString(entry + source_offset, source)) continue;
        if (visit(id, source)) return true;
    }
    return false;
}

inline std::string findNewCookieScriptId(const void* cookie, uint32_t stride, uint32_t id_offset,
                                         uint32_t source_offset, uint32_t is_set_offset,
                                         std::string_view expected_source,
                                         const std::vector<std::string>& seen_ids) {
    std::string matched;
    visitCookieScripts(cookie, stride, id_offset, source_offset, is_set_offset,
                       [&](std::string_view id, std::string_view source) {
        if (id.empty() || source != expected_source) return false;
        if (std::find(seen_ids.begin(), seen_ids.end(), id) != seen_ids.end()) return false;
        matched.assign(id);
        return true;
    });
    return matched;
}

}  // namespace chromix::inheritance
