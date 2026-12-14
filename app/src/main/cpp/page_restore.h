// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "compat/chrome_resolver.h"
#include <cstring>

namespace chromix::page_restore {

constexpr uint32_t kFlagRestore = 4u;

inline bool isScriptlet(std::string_view key) {
    return key == "adblock:MAIN" || key == "adblock:ISOLATED"
        || (key.starts_with("adblock:frame:") && key.size() > sizeof("adblock:frame:") - 1);
}

// Verified arm64 layout: flat map of libc++ short strings to optional byte vectors.
struct VectorView {
    const uint8_t* data;
    size_t size, capacity;
};
struct Entry {
    uint8_t key[24];
    VectorView value;
    uint8_t present;
};
static_assert(sizeof(VectorView) == 24 && sizeof(Entry) == 56 && offsetof(Entry, present) == 48);

inline bool validRange(const void* ptr, size_t bytes, size_t alignment = 8) {
    const auto address = reinterpret_cast<uintptr_t>(ptr);
    return address >= 4096 && address % alignment == 0 && address <= UINTPTR_MAX - bytes;
}

inline const uint8_t* pointer(const void* addr) {
    const uint8_t* p;
    std::memcpy(&p, addr, sizeof(p));
    return p;
}

inline const char* seed(const verified::PageCapability& cap, const devtools::Located& loc,
                        const void* root, void* child) {
    if (cap.error) return cap.error;
    const size_t offset = loc.cookie_renderer_state_offset;
    if (!validRange(root, loc.session_state_cookie_offset + sizeof(void*))
            || !validRange(child, offset + sizeof(void*))) return "invalid_session";
    auto* slot = static_cast<uint8_t*>(child) + offset;
    const auto* cookie = pointer(static_cast<const uint8_t*>(root) + loc.session_state_cookie_offset);
    if (!validRange(cookie, offset + sizeof(void*)) || cookie == child) return "invalid_cookie";
    if (pointer(slot)) return "occupied";
    const auto* source = pointer(cookie + offset);
    if (!source) return "no_state";
    if (!validRange(source, sizeof(VectorView))) return "invalid_state";
    VectorView map{};
    std::memcpy(&map, source, sizeof(map));
    if (!map.size || map.size > map.capacity || map.capacity > 1024
            || !validRange(map.data, map.capacity * sizeof(Entry))) return "invalid_state";

    const auto key = cap.enabled_key;
    const uint8_t* match = nullptr;
    for (size_t i = 0; i < map.size; ++i) {
        const auto* entry = map.data + sizeof(Entry) * i;
        if (entry[23] != key.size() || std::memcmp(entry, key.data(), key.size())) continue;
        VectorView bytes{};
        std::memcpy(&bytes, entry + offsetof(Entry, value), sizeof(bytes));
        if (match || entry[key.size()] != 0 || entry[offsetof(Entry, present)] != 1
                || bytes.size != 1 || !bytes.capacity || bytes.capacity > 1024
                || !validRange(bytes.data, bytes.capacity, 1) || *bytes.data != 0xf5)
            return "invalid_page";
        match = entry;
    }
    if (!match) return "missing_page";

    // Both calls are synchronous on the browser UI thread. Chrome deep-copies only
    // this entry; the child takes sole ownership, including the nested byte vector.
    using Allocate = void* (*)(size_t);
    using AllocateTagged = void* (*)(size_t, uint64_t);
    using Copy = void (*)(void*, const VectorView*);
    const VectorView single{match, 1, 1};
    void* state = nullptr;
    switch (cap.allocator) {
        case verified::PageAllocator::SizeOnly:
            state = reinterpret_cast<Allocate>(cap.allocate)(sizeof(VectorView));
            break;
        case verified::PageAllocator::Tagged:
            state = reinterpret_cast<AllocateTagged>(cap.allocate)(sizeof(VectorView), cap.allocation_tag);
            break;
        default:
            return "unsupported_allocator";
    }
    if (!state) return "allocation_failed";
    reinterpret_cast<Copy>(cap.copy)(state, &single);
    std::memcpy(slot, &state, sizeof(state));
    return nullptr;
}
}  // namespace chromix::page_restore
