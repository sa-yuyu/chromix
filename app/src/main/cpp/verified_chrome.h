// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "devtools_locator.h"

namespace chromix::verified {

// Stable arm64 builds only. Leave unverified functions empty, even when an
// offline search found a unique match. The download pair must be synchronous.
struct Signature {
    uintptr_t offset;
    size_t length;
    struct Word { uint32_t at, expected; } words[5];

    uintptr_t match(const devtools::Image& image, uintptr_t base) const {
        if (!offset || offset > UINTPTR_MAX - base) return 0;
        const uintptr_t p = base + offset;
        if (!image.contains(p, length, PF_R | PF_X)) return 0;
        for (const auto& [at, expected] : words) {
            if (!expected) continue;
            if (size_t(at) + 4 > length || image.word(p + at) != expected) return 0;
        }
        return words[0].expected ? p : 0;
    }
};

struct Build {
    std::string_view id;
    Signature restore, download, release;
};

inline constexpr Build builds[] = {
    { // Chrome 158.0.8127.125 (restore only)
        "b744f8836986c002349fa5a6df0f17b55351b7f6",
        {0x3708d24, 0xc0, {{0, 0xd503233f}, {0x18, 0xaa0003f4}, {0x78, 0x39420288},
                     {0xb0, 0x90fe5bc0}, {0xb4, 0x91269000}}},
        {}, {},
    },
    { // Chrome 158.0.8127.107
        "12bc2fc5eb8176410e9dff1799a0dc9304705c30",
        {0x3708d24, 0xc0, {{0, 0xd503233f}, {0x18, 0xaa0003f4}, {0x78, 0x39420288},
                     {0xb0, 0x90fe5bc0}, {0xb4, 0x91268c00}}},
        {0xa5a600c, 0xec, {{0, 0xd503233f}, {0x1c, 0xaa0303f6}, {0xdc, 0xf9400408},
                     {0xe0, 0xd63f0100}, {0xe8, 0x96f7376f}}},
        {0x6373eb0, 24, {{0, 0xd503233f}, {0x10, 0xf9400013}}},
    },
};

struct Targets {
    const char* skipped = nullptr;
    uintptr_t restore = 0, download = 0, release = 0;
};

inline Targets resolve(const devtools::Image& image, uintptr_t base, std::string_view id,
                       bool stable, bool hookAvailable) {
    if (!stable) return {"non_stable"};
    if (!hookAvailable) return {"hook_unavailable"};
    if (!image.contains(base, sizeof(Elf64_Ehdr))) return {"missing_elf_header"};
    Elf64_Ehdr header{};
    std::memcpy(&header, reinterpret_cast<const void*>(base), sizeof(header));
    if (header.e_machine != EM_AARCH64 || header.e_ident[EI_CLASS] != ELFCLASS64
            || header.e_ident[EI_DATA] != ELFDATA2LSB) return {"unsupported_abi"};
    for (const auto& build : builds) {
        if (build.id != id) continue;
        Targets targets;
        targets.restore = build.restore.match(image, base);
        const auto download = build.download.match(image, base);
        const auto release = build.release.match(image, base);
        if (download && release) {
            targets.download = download;
            targets.release = release;
        }
        return targets;
    }
    return {"unverified_build"};
}

}  // namespace chromix::verified
