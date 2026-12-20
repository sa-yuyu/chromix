// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstddef>
#include <cstdint>
#include <string_view>

namespace chromix::verified {

struct Signature {
    uintptr_t offset;
    size_t length;
    struct Word { uint32_t at, expected; } words[5];
};

struct Inheritance {
    Signature command, observer, attach;
    uintptr_t vtable, attach_client, last_slot;
    uint32_t slots, attach_offset;
    uint32_t root_session, session_id, state_cookie, script_stride;
    uint32_t script_id = 0x00, script_source = 0x18, script_is_set = 0x50, cookie_renderer_state = 0x08;
    uint32_t observer_force_slot = 0x08, observer_attached_slot = 0x18;
};

enum class PageAllocator : uint8_t { None, SizeOnly, Tagged };

struct PageRestore {
    Signature cookie, allocation_site, copy_site, allocate, copy, copy_entry;
    uint32_t state_cookie, cookie_renderer_state;
    PageAllocator allocator;
    uint64_t allocation_tag;
    std::string_view enabled_key;
};

// Empty fields disable a feature for this build. Dynamic locators still require a verified ABI.
struct Build {
    std::string_view id;
    bool download = false, frame_port = false;
    Inheritance inheritance{};
    PageRestore page{};
};

// Verified major-version policy for dynamic resolution across minor Chrome updates.
// Unknown major versions stay disabled and never guess ABI layouts.
struct MajorPolicy {
    int major = 0;
    bool download = false;
    bool frame_port = false;
    bool inheritance = false;
    std::string_view page_enabled_key{};
};

inline constexpr MajorPolicy verifiedMajors[] = {
    {158, true, false, true, {}},
    {159, true, true,  true, "Page.2/"},
};

inline const MajorPolicy* findMajor(int major) {
    if (major <= 0) return nullptr;
    for (const auto& policy : verifiedMajors) {
        if (policy.major == major) return &policy;
    }
    return nullptr;
}

}  // namespace chromix::verified
