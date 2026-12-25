// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "chrome_resolver.h"

namespace chromix::verified {

// Both Android ServerStartedOnUI shapes receive a two-register WeakPtr and
// four owners. The short form keeps the handler in a saved register and
// calls IsValid once. The long form checks it again on dereference.
inline constexpr uint32_t kSingleCheckSpan = 0x118;
inline constexpr uint32_t kDoubleCheckSpan = 0x134;

inline bool serviceSpan(uintptr_t size) {
    return size == kSingleCheckSpan || size == kDoubleCheckSpan;
}

inline bool serviceSignature(const devtools::Image& image, uintptr_t p) {
    devtools::Function fn{};
    if (!image.function(p, fn, true) || !serviceSpan(fn.size)
            || !detail::hasValidRestorePrologue(image, fn)) return false;
    const bool single = fn.size == kSingleCheckSpan;
    auto word = [&](unsigned i) { return image.word(p + 4 * i); };
    auto call = [&](unsigned i) {
        const auto dest = detail::directCall(image, p + 4 * i);
        return dest && (dest < p || dest >= p + fn.size) && image.contains(dest, 4, PF_R | PF_X)
                ? dest : uintptr_t{};
    };
    constexpr uint32_t prologue[] = {
        0xd503233f, 0xd10143ff, 0xa9017bfd, 0xf90013f7, 0xa90357f6, 0xa9044ff4, 0x910043fd
    };
    for (unsigned i = 0; i < std::size(prologue); ++i)
        if (word(i) != prologue[i]) return false;

    // Follow each owner from its argument register to a distinct saved
    // register, then check the same register at every use in both paths.
    auto mov = [](unsigned dst, unsigned src) { return 0xaa0003e0u | (src << 16) | dst; };
    unsigned used = 0;
    auto saved = [&](unsigned i, unsigned src) {
        const unsigned reg = word(i) & 31u;
        if (reg < 19 || reg > 23 || word(i) != mov(reg, src) || (used & (1u << reg))) return 0u;
        used |= 1u << reg;
        return reg;
    };
    const unsigned pair = single ? 9 : 8;
    const unsigned handler = single ? saved(7, 1) : word(26) & 31u;
    const unsigned thread = saved(pair - 1, 2);
    const unsigned address = saved(pair + 4, 5);
    const unsigned factory = saved(pair + 5, 4);
    const unsigned server = saved(pair + 6, 3);
    if (handler < 19 || handler > 23 || !thread || !address || !factory || !server
            || (!single && (used & (1u << handler)))
            || word(pair) != 0xa90007e0 || word(pair + 1) != 0x91007fa0
            || word(pair + 2) != 0x2a1f03e1 || word(pair + 3) != 0x528013e2
            || !call(pair + 7) || word(pair + 8) != 0x910003e0) return false;
    const auto weak = call(pair + 9);
    if (!weak) return false;
    if (single) {
        // Without a second call to compare, verify WeakReference::IsValid
        // directly, including its null branch and acquire load of the flag.
        constexpr uint32_t valid[] = {
            0xd503245f, 0xf9400008, 0xb40000c8, 0x91001108, 0x08dffd08,
            0x7100011f, 0x1a9f17e0, 0xd65f03c0, 0x2a1f03e0, 0xd65f03c0
        };
        if (!detail::exactFunction(image, weak, sizeof(valid))) return false;
        for (unsigned i = 0; i < std::size(valid); ++i)
            if (image.word(weak + 4 * i) != valid[i]) return false;
        if (word(19) != 0x360005c0 || word(20) != (0xb40005a0u | thread)
                || word(21) != (0xb4000580u | server)) return false;
    } else if (word(18) != 0x36000680 || word(19) != 0xf94007e8 || word(20) != 0xb4000648
            || word(21) != (0xb4000620u | thread) || word(22) != (0xb4000600u | server)
            || word(23) != 0x910003e0 || call(24) != weak || word(25) != 0x36000640
            || word(26) != (0xf94007e0u | handler) || word(75) != 0xd4200000
            || word(76) != 0xd4400000) return false;

    // Common inlined ServerStarted followed by destruction and TerminateOnUI.
    const unsigned body = single ? 22 : 27;
    const unsigned base = handler << 5;
    const uint32_t checks[][2] = {
        {0, 0xf9401000u | base}, {1, 0xf9001000u | base | thread}, {2, 0xb40000a0},
        {3, 0xf9400008}, {4, 0xb9800909}, {5, 0x8b090108}, {6, 0xd63f0100},
        {7, 0xf9402000u | base}, {8, 0xf9002000u | base | server}, {9, 0xb50003c0},
        {10, 0xf9403800u | base}, {11, 0xf9003800u | base | factory}, {12, 0xb50003a0},
        {13, 0xf9402400u | base | factory}, {14, 0xf9002400u | base | address},
        {15, 0xb40000c0u | factory}, {16, mov(0, factory)}, {18, mov(0, factory)},
        {19, 0x52800381}, {21, mov(address, 31)}, {22, 0x91007fa0},
        {24, 0xb40000c0u | address}, {25, mov(0, address)}, {27, mov(0, address)},
        {28, 0x52800381}, {30, 0x910003e0}, {32, 0xa9444ff4}, {33, 0xf94013f7},
        {34, 0xa94357f6}, {35, 0xa9417bfd}, {36, 0x910143ff}, {37, 0xd50323bf},
        {38, 0xd65f03c0}, {40, 0x17ffffe2}, {42, 0x17ffffe3},
        {43, mov(0, thread)}, {44, mov(1, server)}, {45, mov(2, factory)}, {47, 0x17ffffe7}
    };
    for (const auto& [index, expected] : checks)
        if (word(body + index) != expected) return false;
    const auto destroy = call(body + 17), release = call(body + 20), terminate = call(body + 46);
    return destroy && destroy == call(body + 23) && destroy == call(body + 26)
            && release && release == call(body + 29) && release != destroy && terminate
            && terminate != weak && terminate != destroy && terminate != release
            && call(body + 31) && call(body + 39) && call(body + 41);
}

struct ServiceCallback {
    uintptr_t entry;
    const char* status;
};

inline ServiceCallback serviceCallback(const devtools::Image& image, uintptr_t base,
        std::string_view build, int major, const LocatorCache* cache) {
    if (const char* error = checkAbi(image, base)) return {0, error};
    if (!validBuildId(build)) return {0, "invalid_build_id"};
    if (cache && cache->matches(build, major) && (cache->flags & LocatorCache::kHasService)) {
        const auto candidate = checkedOffset(base, cache->service_off);
        if (candidate && serviceSignature(image, candidate)) return {candidate, "cached"};
    }
    ServiceCallback result{0, "signature_mismatch"};
    image.visitFunctionSpansIf(serviceSpan, [&](uintptr_t p) {
        if (!serviceSignature(image, p)) return true;
        if (result.entry) { result = {0, "ambiguous"}; return false; }
        result = {p, "located"};
        return true;
    });
    return result;
}
}  // namespace chromix::verified
