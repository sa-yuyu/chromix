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
};

// Empty fields disable a feature for this build. A download needs both functions.
struct Build {
    std::string_view id;
    Signature restore{}, download{}, release{};
    Inheritance inheritance{};
};

}  // namespace chromix::verified
