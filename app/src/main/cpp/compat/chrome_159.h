// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "chrome_build.h"

namespace chromix::verified {

inline constexpr Build chrome159[] = {
    { // 159.0.8154.80 (815408004, arm64-v8a)
        .id = "78c0925cfb1a288f8d3f09d775b86f786dee34dc",
        .restore = {0x3706124, 0xc0, {{0, 0xd503233f}, {0x18, 0xaa0003f4}, {0x78, 0x39420288},
                                      {0xb0, 0x90fe5bc0}, {0xb4, 0x913cb000}}},
        .download = {0xa6d98c0, 0xec, {{0, 0xd503233f}, {0x1c, 0xaa0303f6}, {0xdc, 0xf9400408},
                                      {0xe0, 0xd63f0100}, {0xe8, 0x96fdd64e}}},
        .release = {0x664f2e0, 24, {{0, 0xd503233f}, {0x10, 0xf9400013}}},
        .inheritance = {
            .command = {0x76f3c8c, 0x30, {{0, 0xd503233f}, {4, 0xd10483ff},
                                         {0x24, 0xaa0203f4}, {0x2c, 0xf9401728}}},
            .observer = {0x79371fc, 0x2c, {{0, 0xd503233f}, {4, 0xd101c3ff},
                                          {0x20, 0xb9800909}, {0x28, 0xd63f0100}}},
            .attach = {0x78faa7c, 0x30, {{0, 0xd503233f}, {4, 0xd10503ff},
                                        {0x28, 0xf940ec00}, {0x2c, 0xaa0103f5}}},
            .vtable = 0x5cf978, .attach_client = 0x763a1f0, .last_slot = 0x3549d4c,
            .slots = 50, .attach_offset = 0x94,
            .root_session = 0x28, .session_id = 0x30, .state_cookie = 0x120, .script_stride = 0x58,
        },
    },
};

}  // namespace chromix::verified
