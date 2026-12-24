// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "chrome_resolver.h"

namespace chromix::verified {

// Android ServerStartedOnUI with a two-register WeakPtr and four owners.
// ServerStarted is inlined. Check the parameter moves, all three failure
// branches, stores of the four owners, and the cleanup path before hooking.
inline constexpr uint32_t kServiceSpan = 0x134;

inline bool serviceSignature(const devtools::Image& image, uintptr_t p) {
    devtools::Function fn{};
    if (!image.function(p, fn, true) || fn.size != kServiceSpan
            || !detail::hasValidRestorePrologue(image, fn)) return false;
    constexpr uint32_t checks[][2] = {
        {0, 0xd503233f}, {1, 0xd10143ff}, {2, 0xa9017bfd}, {3, 0xf90013f7},
        {4, 0xa90357f6}, {5, 0xa9044ff4}, {6, 0x910043fd}, {7, 0xaa0203f6}, {8, 0xa90007e0},
        {12, 0xaa0503f3}, {13, 0xaa0403f4}, {14, 0xaa0303f5},
        {16, 0x910003e0}, {18, 0x36000680}, {19, 0xf94007e8}, {20, 0xb4000648},
        {21, 0xb4000636}, {22, 0xb4000615}, {23, 0x910003e0}, {25, 0x36000640},
        {26, 0xf94007f7}, {27, 0xf94012e0}, {28, 0xf90012f6}, {29, 0xb40000a0},
        {33, 0xd63f0100}, {34, 0xf94022e0}, {35, 0xf90022f5}, {36, 0xb50003c0},
        {37, 0xf9403ae0}, {38, 0xf9003af4}, {39, 0xb50003a0}, {40, 0xf94026f4},
        {41, 0xf90026f3}, {42, 0xb40000d4}, {57, 0x910003e0}, {59, 0xa9444ff4},
        {60, 0xf94013f7}, {61, 0xa94357f6}, {62, 0xa9417bfd}, {63, 0x910143ff},
        {64, 0xd50323bf}, {65, 0xd65f03c0}, {67, 0x17ffffe2}, {69, 0x17ffffe3},
        {70, 0xaa1603e0}, {71, 0xaa1503e1}, {72, 0xaa1403e2}, {74, 0x17ffffe7},
        {75, 0xd4200000}, {76, 0xd4400000}
    };
    for (auto& check : checks) if (image.word(p + check[0] * 4) != check[1]) return false;
    // Branch displacements vary with linking. Check the shared weak-pointer
    // validation, destruction and deallocation callees and the distinct failure path.
    auto call = [&](unsigned word) {
        const auto dest = detail::directCall(image, p + word * 4);
        return dest && (dest < p || dest >= p + fn.size) && image.contains(dest, 4, PF_R | PF_X)
                ? dest : uintptr_t{};
    };
    const auto weak = call(17), destroy = call(44), release = call(47), terminate = call(73);
    return weak && weak == call(24) && destroy && destroy == call(50) && destroy == call(53)
            && release && release == call(56) && release != destroy && terminate && terminate != weak
            && terminate != destroy && terminate != release && call(15) && call(58) && call(66) && call(68);
}

struct ServiceCallback {
    uintptr_t entry;
    const char* status;
};

inline ServiceCallback serviceCallback(const devtools::Image& image, uintptr_t base,
        std::string_view build, int major, const LocatorCache* cache) {
    if (const char* error = checkAbi(image, base)) return {0, error};
    if (build.empty() || build.size() > sizeof(LocatorCache::build_id)
            || (build.size() & 1) || build.find_first_not_of("0123456789abcdef") != std::string_view::npos)
        return {0, "invalid_build_id"};
    if (cache && cache->matches(build, major) && (cache->flags & LocatorCache::kHasService)) {
        const auto candidate = checkedOffset(base, cache->service_off);
        if (candidate && serviceSignature(image, candidate)) return {candidate, "cached"};
    }
    ServiceCallback result{0, "signature_mismatch"};
    image.visitFunctionSpans(kServiceSpan, [&](uintptr_t p) {
        if (!serviceSignature(image, p)) return true;
        if (result.entry) { result = {0, "ambiguous"}; return false; }
        result = {p, "located"};
        return true;
    });
    return result;
}
}  // namespace chromix::verified
