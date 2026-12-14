// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "chrome_build.h"

namespace chromix::verified {

inline constexpr Build chrome158[] = {
    { // 158.0.8127.125
        .id = "b744f8836986c002349fa5a6df0f17b55351b7f6",
        .restore = {0x3708d24, 0xc0, {{0, 0xd503233f}, {0x18, 0xaa0003f4}, {0x78, 0x39420288},
                                      {0xb0, 0x90fe5bc0}, {0xb4, 0x91269000}}},
        .download = {0xa5a600c, 0xec, {{0, 0xd503233f}, {0x1c, 0xaa0303f6}, {0xdc, 0xf9400408},
                                      {0xe0, 0xd63f0100}, {0xe8, 0x96f7376f}}},
        .release = {0x6373eb0, 24, {{0, 0xd503233f}, {0x10, 0xf9400013}}},
        .inheritance = {
            .command = {0x756246c, 0x30, {{0, 0xd503233f}, {4, 0xd10483ff},
                                         {0x24, 0xaa0203f4}, {0x2c, 0xf9401728}}},
            .observer = {0x75354ac, 0x2c, {{0, 0xd503233f}, {4, 0xd101c3ff},
                                          {0x20, 0xb9800909}, {0x28, 0xd63f0100}}},
            .attach = {0x7545e38, 0x30, {{0, 0xd503233f}, {4, 0xd10503ff},
                                        {0x28, 0xf940fc00}, {0x2c, 0xaa0103f5}}},
            .vtable = 0x5cc154, .attach_client = 0x74c7aac, .last_slot = 0x35511ec,
            .slots = 50, .attach_offset = 0x94,
            .root_session = 0x28, .session_id = 0x30, .state_cookie = 0x130, .script_stride = 0x58,
        },
        .page = {
            .cookie = {0x72e47f4, 0x5b8, {{0, 0xf9409a7a}, {0x4b0, 0xf9400748}, {0x5b4, 0x9100e2b5}}},
            .allocation_site = {0x72e4dd4, 0x4, {{0, 0x52800300}}},
            .copy_site = {0x72e4dd8, 0x14, {{0, 0x97c22a86}, {0x10, 0x9408b45e}}},
            .allocate = {0x636f7f0, 0x34, {{0, 0xd503233f}, {0x2c, 0xaa0003f3}, {0x30, 0xf94002c8}}},
            .copy = {0x7511f60, 0x5c, {{0, 0xd503233f}, {0x24, 0xf9400439}, {0x58, 0x97b9760e}}},
            .copy_entry = {0x7511ffc, 0x64, {{0, 0x3940c109}, {0x10, 0xa9418d01}, {0x18, 0x97fda5cf},
                                              {0x20, 0x9100e2f7}, {0x60, 0xf9000668}}},
            .state_cookie = 0x130, .cookie_renderer_state = 0x08,
            .allocator = PageAllocator::SizeOnly, .allocation_tag = 0,
            .enabled_key = "Page.2/",
        },
    },
    { // 158.0.8127.107
        .id = "12bc2fc5eb8176410e9dff1799a0dc9304705c30",
        .restore = {0x3708d24, 0xc0, {{0, 0xd503233f}, {0x18, 0xaa0003f4}, {0x78, 0x39420288},
                                      {0xb0, 0x90fe5bc0}, {0xb4, 0x91268c00}}},
        .download = {0xa5a600c, 0xec, {{0, 0xd503233f}, {0x1c, 0xaa0303f6}, {0xdc, 0xf9400408},
                                      {0xe0, 0xd63f0100}, {0xe8, 0x96f7376f}}},
        .release = {0x6373eb0, 24, {{0, 0xd503233f}, {0x10, 0xf9400013}}},
        .inheritance = {
            .command = {0x756246c, 0x30, {{0, 0xd503233f}, {4, 0xd10483ff},
                                         {0x24, 0xaa0203f4}, {0x2c, 0xf9401728}}},
            .observer = {0x75354ac, 0x2c, {{0, 0xd503233f}, {4, 0xd101c3ff},
                                          {0x20, 0xb9800909}, {0x28, 0xd63f0100}}},
            .attach = {0x7545e38, 0x30, {{0, 0xd503233f}, {4, 0xd10503ff},
                                        {0x28, 0xf940fc00}, {0x2c, 0xaa0103f5}}},
            .vtable = 0x5cc144, .attach_client = 0x74c7aac, .last_slot = 0x35511ec,
            .slots = 50, .attach_offset = 0x94,
            .root_session = 0x28, .session_id = 0x30, .state_cookie = 0x130, .script_stride = 0x58,
        },
    },
};

}  // namespace chromix::verified
