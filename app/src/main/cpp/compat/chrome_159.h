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
        .page = {
            .cookie = {0x753412c, 0x140, {{0, 0xf940927b}, {0x38, 0xf9400768}, {0x13c, 0x9100e2b5}}},
            .allocation_site = {0x7534294, 0x14, {{0, 0xd29e7ac1}, {4, 0x52800300}, {8, 0xf2a859c1},
                                                   {12, 0xf2daaa61}, {16, 0xf2f94421}}},
            .copy_site = {0x75342a8, 0x14, {{0, 0x97c419ea}, {0x10, 0x9404e079}}},
            .allocate = {0x663aa50, 0x30, {{0, 0xd503233f}, {0x2c, 0xaa0103f3}}},
            .copy = {0x766c49c, 0x6c, {{0, 0xd503233f}, {0x24, 0xf9400439}, {0x68, 0x97bf3953}}},
            .copy_entry = {0x766c548, 0x64, {{0, 0x3940c109}, {0x10, 0xa9418d01}, {0x18, 0x97fea589},
                                              {0x20, 0x9100e2f7}, {0x60, 0xf9000668}}},
            .state_cookie = 0x120, .cookie_renderer_state = 0x08,
            .allocator = PageAllocator::Tagged, .allocation_tag = 0xca21d55342cef3d6ULL,
            .enabled_key = "Page.2/",
        },
    },
    { // 159.0.8154.58 (815405804, arm64-v8a)
        .id = "4241b90810b05d26e9680e6ed87faa1b2c49fd4c",
        .restore = {0x3706124, 0xc0, {{0, 0xd503233f}, {0x18, 0xaa0003f4}, {0x78, 0x39420288},
                                      {0xb0, 0x90fe5bc0}, {0xb4, 0x913cb000}}},
        .download = {0xa6d98c0, 0xec, {{0, 0xd503233f}, {0x1c, 0xaa0303f6}, {0xdc, 0xf9400408},
                                       {0xe0, 0xd63f0100}, {0xe8, 0x96fdd64e}}},
        .release = {0x664f2e0, 0x18, {{0, 0xd503233f}, {0x10, 0xf9400013}}},
        .inheritance = {
            .command = {0x76f3c8c, 0x30, {{0, 0xd503233f}, {0x4, 0xd10483ff}, {0x24, 0xaa0203f4},
                                          {0x2c, 0xf9401728}}},
            .observer = {0x79371fc, 0x2c, {{0, 0xd503233f}, {0x4, 0xd101c3ff}, {0x20, 0xb9800909},
                                           {0x28, 0xd63f0100}}},
            .attach = {0x78faa7c, 0x30, {{0, 0xd503233f}, {0x4, 0xd10503ff}, {0x28, 0xf940ec00},
                                         {0x2c, 0xaa0103f5}}},
            .vtable = 0x5cf978, .attach_client = 0x763a1f0, .last_slot = 0x3549d4c,
            .slots = 50, .attach_offset = 0x94,
            .root_session = 0x28, .session_id = 0x30, .state_cookie = 0x120, .script_stride = 0x58,
        },
        .page = {
            .cookie = {0x753412c, 0x140, {{0, 0xf940927b}, {0x38, 0xf9400768}, {0x13c, 0x9100e2b5}}},
            .allocation_site = {0x7534294, 0x14, {{0, 0xd29e7ac1}, {0x4, 0x52800300},
                                                  {0x8, 0xf2a859c1}, {0xc, 0xf2daaa61},
                                                  {0x10, 0xf2f94421}}},
            .copy_site = {0x75342a8, 0x14, {{0, 0x97c419ea}, {0x10, 0x9404e079}}},
            .allocate = {0x663aa50, 0x34, {{0, 0xd503233f}, {0x2c, 0xaa0103f3}, {0x30, 0xaa0003f4}}},
            .copy = {0x766c49c, 0x6c, {{0, 0xd503233f}, {0x24, 0xf9400439}, {0x68, 0x97bf3953}}},
            .copy_entry = {0x766c548, 0x64, {{0, 0x3940c109}, {0x10, 0xa9418d01}, {0x18, 0x97fea589},
                                             {0x20, 0x9100e2f7}, {0x60, 0xf9000668}}},
            .state_cookie = 0x120, .cookie_renderer_state = 0x08,
            .allocator = PageAllocator::Tagged, .allocation_tag = 0xca21d55342cef3d6ULL,
            .enabled_key = "Page.2/",
        },
    },
};

}  // namespace chromix::verified
