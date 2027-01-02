// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "chrome_build.h"

#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <string_view>
#include <unistd.h>

namespace chromix::verified {

struct LocatorCache {
    static constexpr uint32_t kMagic = 0x43584E43u;  // "CXNC"
    static constexpr uint32_t kVersion = 4u;

    // v4 requires independent argument and script entry checks on lookup and reuse.
    static constexpr uint32_t kHasRestore = 1u << 8;
    static constexpr uint32_t kHasFramePort = 1u << 9;
    static constexpr uint32_t kHasPage = 1u << 10;
    // Bit 1 only checked uniqueness within the original callback layout.
    static constexpr uint32_t kHasDownload = 1u << 7;
    static constexpr uint32_t kHasInheritance = 1u << 3;
    // Bit 5 only proved uniqueness among double-check WeakPtr callbacks.
    static constexpr uint32_t kHasService = 1u << 6;

    uint32_t magic = kMagic;
    uint32_t version = kVersion;
    uint32_t chrome_major = 0;
    uint32_t build_id_len = 0;
    char build_id[64]{};
    uint32_t flags = 0;
    uint32_t service_off = 0;  // Previously zero. Validated again against the mapped function.

    // Reuse the three reserved 64-bit slots as pairs of 32-bit image offsets
    // or validation data. Larger images can still use dynamic lookup.
    uint32_t restore_off = 0;
    uint32_t restore_tail_off = 0;
    uint64_t download_off = 0;
    uint64_t release_off = 0;
    uint32_t frame_port_dispatch_off = 0;
    uint32_t restore_dispatch_hash = 0;
    uint32_t frame_port_caller_off = 0;
    uint32_t page_anchor_off = 0;

    // Inheritance (offsets relative to libchrome base + struct field offsets)
    uint64_t attach_to_agent_off = 0;
    uint64_t handle_command_off = 0;
    uint64_t add_observer_off = 0;
    uint64_t rfh_attach_session_off = 0;
    uint64_t rfh_vtable_off = 0;
    uint64_t attach_client_off = 0;
    uint64_t last_slot_off = 0;
    uint32_t rfh_vtable_slots = 0;
    uint32_t attach_session_offset = 0;
    uint32_t root_session_offset = 0;
    uint32_t session_id_offset = 0;
    uint32_t session_state_cookie_offset = 0;
    uint32_t script_entry_stride = 0;

    uint64_t checksum = 0;

    static uint64_t fnv1a(const void* data, size_t len) {
        uint64_t h = 14695981039346656037ULL;
        const auto* bytes = static_cast<const uint8_t*>(data);
        for (size_t i = 0; i < len; ++i) {
            h ^= bytes[i];
            h *= 1099511628211ULL;
        }
        return h;
    }

    uint64_t computeChecksum() const {
        return fnv1a(this, offsetof(LocatorCache, checksum));
    }

    bool matches(std::string_view id, int major) const {
        if (magic != kMagic || version != kVersion) return false;
        if (major <= 0 || chrome_major != static_cast<uint32_t>(major)) return false;
        if (id.empty() || id.size() > sizeof(build_id) || build_id_len != id.size()) return false;
        if (std::memcmp(build_id, id.data(), id.size()) != 0) return false;
        return checksum == computeChecksum();
    }

    void resetFor(std::string_view id, int major) {
        *this = LocatorCache{};
        chrome_major = major > 0 ? static_cast<uint32_t>(major) : 0u;
        const size_t n = id.size() <= sizeof(build_id) ? id.size() : 0u;
        build_id_len = static_cast<uint32_t>(n);
        if (n) std::memcpy(build_id, id.data(), n);
    }

    void seal() {
        magic = kMagic;
        version = kVersion;
        checksum = computeChecksum();
    }
};

static_assert(std::is_trivially_copyable_v<LocatorCache>);
static_assert(offsetof(LocatorCache, attach_to_agent_off) == 128 && sizeof(LocatorCache) == 216);

inline bool validBuildId(std::string_view id) {
    return !id.empty() && id.size() <= sizeof(LocatorCache::build_id) && !(id.size() & 1)
        && id.find_first_not_of("0123456789abcdef") == std::string_view::npos;
}

inline bool loadLocatorCache(const std::string& path, std::string_view build_id, int major, LocatorCache& out) {
    if (path.empty() || build_id.empty() || major <= 0) return false;
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    LocatorCache rec{};
    const size_t n = std::fread(&rec, 1, sizeof(rec), f);
    const int extra = std::fgetc(f);
    std::fclose(f);
    if (n != sizeof(rec) || extra != EOF || !rec.matches(build_id, major)) return false;
    out = rec;
    return true;
}

inline bool saveLocatorCache(const std::string& path, LocatorCache rec) {
    if (path.empty() || !rec.build_id_len || !rec.chrome_major) return false;
    rec.seal();
    const std::string tmp = path + ".tmp." + std::to_string(static_cast<long>(getpid()));
    FILE* f = std::fopen(tmp.c_str(), "wb");
    if (!f) return false;
    const bool ok = std::fwrite(&rec, 1, sizeof(rec), f) == sizeof(rec) && std::fflush(f) == 0;
    const bool closed = std::fclose(f) == 0;
    if (!ok || !closed) {
        std::remove(tmp.c_str());
        return false;
    }
    if (std::rename(tmp.c_str(), path.c_str()) != 0) {
        std::remove(tmp.c_str());
        return false;
    }
    return true;
}

// One read and at most one atomic update for a complete native preparation.
// Only independently verified entries are published. Disabled features may
// carry their previous hint forward, subject to normal verification on use.
class LocatorCacheSession {
public:
    LocatorCacheSession(const std::string& path, std::string_view id, int major, bool supported_host)
            : path_(path), enabled_(supported_host && !path.empty() && major > 0 && validBuildId(id)) {
        if (!enabled_) return;
        loaded_ = loadLocatorCache(path_, id, major, previous_);
        next_.resetFor(id, major);
    }

    const LocatorCache* current() const { return loaded_ ? &previous_ : nullptr; }
    LocatorCache* update() { return enabled_ ? &next_ : nullptr; }

    // A later, inheritance-only pass must retain the independently verified inline hints.
    void preserveUnscanned(bool inline_done, bool need_inheritance) {
        if (!loaded_ || (!inline_done && need_inheritance)) return;
        constexpr uint32_t inheritance = LocatorCache::kHasInheritance | LocatorCache::kHasPage;
        next_ = previous_;
        next_.flags &= (inline_done ? ~inheritance : inheritance);
    }

    void service(uintptr_t base, uintptr_t entry, bool requested) {
        if (!enabled_) return;
        if (!requested && loaded_ && (previous_.flags & LocatorCache::kHasService)) {
            next_.service_off = previous_.service_off;
        } else if (requested && entry > base && entry - base <= UINT32_MAX) {
            next_.service_off = static_cast<uint32_t>(entry - base);
        }
        if (next_.service_off) next_.flags |= LocatorCache::kHasService;
    }

    bool commit() const {
        if (!enabled_ || (loaded_ && next_.computeChecksum() == previous_.checksum)) return true;
        if (!next_.flags) return !loaded_ || std::remove(path_.c_str()) == 0 || errno == ENOENT;
        return saveLocatorCache(path_, next_);
    }
private:
    const std::string path_;
    const bool enabled_;
    bool loaded_ = false;
    LocatorCache previous_{}, next_{};
};

}  // namespace chromix::verified
