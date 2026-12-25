// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "../devtools_locator.h"
#include "chrome_build.h"

namespace chromix::verified {

struct FramePort {
    uintptr_t dispatch = 0, caller = 0;
};

struct DownloadPair {
    uintptr_t entry = 0, release = 0;
};

struct PageMatch {
    uintptr_t cookie = 0;
    uintptr_t allocation_site = 0;
    uintptr_t copy_site = 0;
    uintptr_t allocate = 0;
    uintptr_t copy = 0;
    uintptr_t copy_entry = 0;
    uint32_t state_cookie = 0;
    uint32_t cookie_renderer_state = 0;
    PageAllocator allocator = PageAllocator::None;
    uint64_t allocation_tag = 0;
};

namespace detail {

inline uintptr_t directCall(const devtools::Image& image, uintptr_t pc) {
    bool link = false;
    const auto target = devtools::Image::decodeBranchTarget(pc, image.word(pc), &link);
    return link ? target : 0;
}

inline bool exactFunction(const devtools::Image& image, uintptr_t start, uint32_t size) {
    devtools::Function fn{};
    return image.function(start, fn, true) && fn.size == size;
}

// All layouts consume x3 exactly once, passing the Java decision or true
// when the delegate is absent. Keep the three cleanup sites tied to the body.
struct DownloadLayout {
    uint32_t span, decision, cleanup, fallback;
};
inline constexpr DownloadLayout downloadLayouts[] = {
    {0x174, 0xe8, 0x118, 0x15c},
    {0x178, 0xd8, 0x124, 0x160},
    {0x158, 0xb4, 0x100, 0x140},
};

inline bool legacyDownloadBody(const devtools::Image& image, uintptr_t entry) {
    return image.word(entry + 0x1c) == 0xaa0303f6
        && image.word(entry) == 0xd503233f && image.word(entry + 4) == 0xd10283ff
        && image.word(entry + 8) == 0xa9067bfd && image.word(entry + 12) == 0xf9003bf7
        && image.word(entry + 0x20) == 0xaa0203f4 && image.word(entry + 0x2c) == 0xf9000fa3
        && image.word(entry + 0xc4) == 0xf9400fa0 && image.word(entry + 0xcc) == 0xf9001be0
        && image.word(entry + 0xd0) == 0x72001e7f && image.word(entry + 0xd4) == 0xf9000fbf
        && image.word(entry + 0xd8) == 0x1a9f07e1 && image.word(entry + 0xdc) == 0xf9400408
        && image.word(entry + 0xe0) == 0xd63f0100 && image.word(entry + 0xe4) == 0x9100c3e0;
}

inline const DownloadLayout* downloadBody(const devtools::Image& image, uintptr_t entry) {
    devtools::Function fn{};
    if (!image.function(entry, fn, true)) return nullptr;
    const DownloadLayout* layout = nullptr;
    for (const auto& item : downloadLayouts)
        if (item.span == fn.size) layout = &item;
    if (!layout) return nullptr;
    if (fn.size == 0x174) return legacyDownloadBody(image, entry) ? layout : nullptr;

    // The compact layout consumes the JNI return in w0 directly, the
    // other one preserves it in w24 across a local-reference cleanup.
    const bool compact = fn.size == 0x158;
    auto word = [&](unsigned offset) { return image.word(entry + offset); };
    if (word(0) != 0xd503233f || word(4) != (compact ? 0xd10143ffu : 0xd10203ffu)
            || word(8) != (compact ? 0xa9017bfdu : 0xa9047bfdu)
            || word(12) != (compact ? 0xf90013f7u : 0xa9055ff8u)
            || word(0x1c) != 0xaa0303f5 || word(0x20) != 0xaa0203f7
            || word(0x24) != 0xaa0103f6 || word(0x28) != 0xaa0003f4
            || word(compact ? 0x40 : 0x44) != (compact ? 0xb4000700u : 0xb4000800u)
            || word(compact ? 0x54 : 0x58) != 0x39805ee2) return nullptr;
    const unsigned java = compact ? 0x8c : 0xa8;
    if (word(java - 8) != 0xaa1603e3 || word(java - 4) != 0xaa1703e4
            || !directCall(image, entry + java)
            || (!compact && (word(0x2c) != 0xf90007e3 || word(java + 4) != 0x2a0003f8
                             || !directCall(image, entry + java + 12)))) return nullptr;
    auto invokes = [&](unsigned site, bool fallback) {
        const unsigned load = site - (compact ? 0x1c : 0x18);
        const auto guard = fallback ? (compact ? 0xb4000195u : 0xb4000175u)
                                    : (compact ? 0xb40005d5u : 0xb4000595u);
        return word(load - (fallback ? 4 : 8)) == guard
            && (fallback || word(load - 4) == (compact ? 0x72001c1fu : 0x72001f1fu))
            && word(load) == 0xf94006a8 && word(load + 4) == 0xaa1503e0
            && word(load + 8) == (fallback ? 0x52800021u : 0x1a9f07e1u)
            && word(load + 12) == (compact ? 0xf9000fb5u : 0xa900d7ffu)
            && (!compact || word(load + 16) == 0xf90007ff)
            && word(site - 8) == 0xd63f0100
            && word(site - 4) == (compact ? 0x910063a0u : 0x910043e0u);
    };
    if (!invokes(layout->decision, false) || !invokes(layout->fallback, true)
            || word(layout->cleanup - 4) != 0x910023e0
            || word(layout->fallback + 4) != (compact ? 0x17ffffeeu : 0x17ffffefu)) return nullptr;
    return layout;
}

inline uintptr_t downloadRelease(const devtools::Image& image, uintptr_t entry, const DownloadLayout& layout) {
    const auto release = directCall(image, entry + layout.decision);
    const bool checked = layout.span != 0x174;
    if (!release || directCall(image, entry + layout.cleanup) != release
            || directCall(image, entry + layout.fallback) != release
            || !exactFunction(image, release, checked ? 0x148 : 0x138)
            || image.word(release) != 0xd503233f || image.word(release + 4) != 0xa9be7bfd
            || image.word(release + 0x10) != 0xf9400013 || image.word(release + 0x14) != 0xb50000b3)
        return 0;
    // Checked release traps when the pre-decrement count is nonpositive.
    if (checked && (image.word(release + 0x34) != 0x7100001f || image.word(release + 0x38) != 0x5400036d
            || image.word(release + 0xa4) != 0xd4200000 || image.word(release + 0xa8) != 0xd4400000)) return 0;
    const auto last = release + (checked ? 0x3c : 0x34);
    if (image.word(last) != 0x7100041f || image.word(last + 8) != 0xf9400a70
            || (checked && image.word(last + 4) != 0x54fffec1)) return 0;
    return release;
}

inline DownloadPair locateDownload(const devtools::Image& image) {
    uintptr_t candidate = 0;
    const DownloadLayout* layout = nullptr;
    image.visitFunctionSpansIf([](uintptr_t bytes) {
        for (const auto& item : downloadLayouts) if (item.span == bytes) return true;
        return false;
    }, [&](uintptr_t start) {
        const auto* matched = downloadBody(image, start);
        if (!matched) return true;
        if (candidate) {
            candidate = 0;
            return false;
        }
        candidate = start;
        layout = matched;
        return true;
    });
    if (!candidate) return {};
    const auto release = downloadRelease(image, candidate, *layout);
    return release ? DownloadPair{candidate, release} : DownloadPair{};
}

// Tie the JNI case, saved Page, origin slot and main-document load to
// one observed calling convention. Never combine unrelated matches.
enum class PortLayout { Registers, Stack, Paired, Compact };

inline bool framePointerCases(const devtools::Image& image, PortLayout layout) {
    devtools::Function fn{};
    if (!image.function(image.findDynamicSymbol("Java_J_N_OJ"), fn, true)
            || fn.size < 0x50 || fn.size > 0x4000) return false;
    const bool x20 = layout == PortLayout::Paired || layout == PortLayout::Compact;
    const bool compact = layout == PortLayout::Compact;
    if (x20 && (image.word(fn.start + 0x40) != 0xaa0303f4
            || image.word(fn.start + 0x44) != 0xaa0003f3)) return false;
    const auto end = fn.start + fn.size;
    unsigned member = 0, invoke = 0;
    for (auto pc = fn.start + 4; pc + 24 < end; pc += 4) {
        if (image.word(pc) == (x20 ? 0xf9400688u : 0xf9400668u)
                && image.word(pc - 4) == 0xd503249f && image.word(pc + 4) == 0x91064101) {
            const auto jump = pc + (compact ? 16 : 8);
            if (compact && (image.word(pc + 8) != 0xaa1303e0 || !directCall(image, pc + 12))) return false;
            const auto branch = image.word(jump);
            if ((branch >> 26) != 5 || image.word(jump + 4) != 0xd503249f) return false;
            const auto dest = devtools::Image::decodeBranchTarget(jump, branch);
            if (dest <= jump + 4 || dest >= end) return false;
            ++member;
        }
        if (image.word(pc) != (x20 ? 0xf9400680u : 0xf9400660u)) continue;
        if (compact) {
            if (image.word(pc - 4) == 0x910063a1 && image.word(pc + 4) == 0x910003f4
                    && image.word(pc + 8) == 0xf9000fb4 && directCall(image, pc + 12)
                    && image.word(pc + 16) == 0x910003e1 && image.word(pc + 20) == 0xaa1303e0
                    && directCall(image, pc + 24)) ++invoke;
        } else {
            const bool stack = layout != PortLayout::Registers;
            if (image.word(pc - 4) == (stack ? 0xd10063a1u : 0x910023e1u)
                    && image.word(pc + 4) == (stack ? 0xf81e83a8u : 0xf90007e8u)
                    && directCall(image, pc + 8)
                    && image.word(pc + 12) == (stack ? 0xf94007e1u : 0xf94017e1u)) ++invoke;
        }
    }
    return member == 1 && invoke == 1;
}

struct PortSignature {
    PortLayout layout;
    uint32_t size;
    // Reference stores followed by addresses passed in x2..x5.
    uint32_t refs[4], args[4];
    uint32_t mainLoad;
};
inline constexpr PortSignature portSignatures[] = {
    {PortLayout::Registers, 0x3a8, {0xf9001bf8, 0xf81e83b7, 0xf90003f6, 0xf90013f5},
        {0xd10063a2, 0x910003e3, 0x9100c3e4, 0x910083e5}, 0xf940ba73},
    {PortLayout::Stack, 0x494, {0xf9000be4, 0xf81e03b7, 0xf9001ff6, 0xf81f83b5},
        {0xd10083a2, 0x9100e3e3, 0x910043e4, 0xd10023a5}, 0xf940bb33},
    {PortLayout::Paired, 0x4a0, {0xd503249f, 0xf90013e4, 0xa93e5fb5, 0xf90003f6},
        {0xd10063a2, 0x910003e3, 0x910083e4, 0xd10083a5}, 0xf940bb33},
    {PortLayout::Compact, 0x4a0, {0xf90007f8, 0xf81e03b7, 0xf90017f6, 0xf81f83b5},
        {0xd10083a2, 0x9100a3e3, 0x910023e4, 0xd10023a5}, 0xf940b333},
};

inline bool messageArguments(const devtools::Image& image, uintptr_t pc, const PortSignature& sig) {
    // Paired stores use one fewer instruction. Their BTI is in refs[0].
    if (sig.layout != PortLayout::Paired && image.word(pc - 48) != 0xd503249f) return false;
    if (image.word(pc - 4) != 0xaa1403e1 || image.word(pc - 28) != 0xf9400260
            || !directCall(image, pc - 24)) return false;
    for (unsigned i = 0; i < 4; ++i) {
        if (image.word(pc - 44 + 4 * i) != sig.refs[i]
                || image.word(pc - 20 + 4 * i) != sig.args[i]) return false;
    }
    return true;
}

inline bool selectsMainFrame(const devtools::Image& image, const devtools::Function& post,
                             uintptr_t call, const PortSignature& sig) {
    const bool spilled = sig.layout != PortLayout::Registers;
    const bool shortSlot = sig.layout == PortLayout::Paired || sig.layout == PortLayout::Compact;
    const auto save = post.start + (spilled ? 0x3c : 0x38);
    if (image.word(save) != (spilled ? 0xaa0003f9u : 0xaa0003f3u)) return false;
    bool found = false, source = false;
    for (auto pc = save + 4; pc + 16 < call; pc += 4) {
        if (spilled && image.word(pc) == (shortSlot ? 0xf9000be8u : 0xf9000fe8u)) {
            if (source || found || image.word(pc - 4) != 0x9a9f1108
                    || image.word(pc - 8) != (shortSlot ? 0x9103e3e8u : 0x910423e8u)
                    || image.word(pc - 12) != 0x7100011f) return false;
            source = true;
        }
        if (image.word(pc) != sig.mainLoad) continue;
        if (found || !directCall(image, pc - 4) || image.word(pc + 4) != 0x3dc00000) return false;
        auto store = pc + 8;
        const auto temp = shortSlot ? 0x910a27e8u : (spilled ? 0x910a67e8u : 0x9109e7e8u);
        if (image.word(store) == temp) {
            store += 4;
            if (image.word(store) != 0x3c8ff100) return false;
        } else if (spilled || image.word(store) != 0x3c8b82c0) return false;
        const auto guard = image.word(store + 4);
        if ((guard & 0xff00001f) != 0xb4000013) return false;
        const auto skip = devtools::addSigned(store + 4, devtools::signExtend((guard >> 5) & 0x7ffffu, 19) * 4);
        if (skip <= call || skip >= post.start + post.size || call - store != (spilled ? 48u : 60u))
            return false;
        found = true;
    }
    return found && (!spilled || source);
}

inline bool matchFramePortSite(const devtools::Image& image, const devtools::Function& post,
                               uintptr_t pc, const PortSignature& sig, uintptr_t& dispatch) {
    if (sig.layout != PortLayout::Registers) {
        const bool shortSlot = sig.layout != PortLayout::Stack;
        if (image.word(pc - 20) != (shortSlot ? 0xf9400be2u : 0xf9400fe2u)
                || image.word(pc - 16) != (shortSlot ? 0x910ae3e1u : 0x910b23e1u)
                || image.word(pc - 12) != (shortSlot ? 0x910543e4u : 0x910583e4u)
                || image.word(pc - 8) != 0xaa1303e0 || image.word(pc - 4) != 0xaa1403e3) return false;
    } else if (image.word(pc - 12) != 0xaa1303e0 || image.word(pc - 8) != 0xaa1403e2
            || image.word(pc - 4) != 0xaa1703e3) return false;
    if (!selectsMainFrame(image, post, pc, sig)) return false;
    const auto target = directCall(image, pc);
    if (!target || !exactFunction(image, target, 0x130)
            || image.word(target) != 0xd503233f || image.word(target + 4) != 0xa9bc7bfd
            || image.word(target + 8) != 0xa9015ffc || image.word(target + 12) != 0x910003fd
            || image.word(target + 0x20) != 0xb9415081 || image.word(target + 0x30) != 0xaa0003f6
            || image.word(target + 0x44) != 0xf944eec8
            || !image.contains(directCall(image, target + 0xa0), 4, PF_R | PF_X)) return false;
    dispatch = target;
    return true;
}

inline FramePort locateFramePort(const devtools::Image& image, FramePort hint = {}, bool* hit = nullptr) {
    if (hit) *hit = false;
    devtools::Function jni{}, post{};
    if (!image.function(image.findDynamicSymbol("Java_J_N_VJOOOO"), jni, true)
            || jni.size > 0x4000) return {};
    const PortSignature* signature = nullptr;
    for (uint32_t off = 48; off < jni.size; off += 4) {
        const auto pc = jni.start + off;
        const auto target = directCall(image, pc);
        if (!target || image.word(pc - 4) != 0xaa1403e1) continue;
        devtools::Function candidate{};
        if (!image.function(target, candidate, true) || image.word(target) != 0xd503233f) continue;
        for (const auto& sig : portSignatures) {
            if (candidate.size != sig.size || !messageArguments(image, pc, sig)) continue;
            if (signature) return {};
            post = candidate;
            signature = &sig;
        }
    }
    if (!signature || !framePointerCases(image, signature->layout)) return {};
    FramePort route{};
    // Keep the JNI route, frame selection and unique return-address checks
    // even when the cached site lets us skip searching the entire body.
    uintptr_t target = 0;
    const bool cached = hint.dispatch && !(hint.caller & 3u)
            && hint.caller >= post.start + 24 && hint.caller <= post.start + post.size
            && matchFramePortSite(image, post, hint.caller - 4, *signature, target)
            && target == hint.dispatch;
    if (cached) {
        route = hint;
    } else {
        for (uint32_t off = 20; off < post.size; off += 4) {
            const auto pc = post.start + off;
            if (!matchFramePortSite(image, post, pc, *signature, target)) continue;
            if (route.dispatch) return {};
            route = {target, pc + 4};
        }
    }
    // Even a second call with different argument preparation makes the
    // verified return site ambiguous.
    if (route.dispatch) {
        for (uint32_t off = 0; off < post.size; off += 4) {
            const auto pc = post.start + off;
            if (pc + 4 != route.caller && directCall(image, pc) == route.dispatch) return {};
        }
    }
    if (hit) *hit = cached;
    return route;
}

// Match a state clone inside the AttachToAgent function identified by inheritance.
// The outer allocator and the copy loop must use the same allocation ABI.
inline bool matchPageAnchor(const devtools::Image& image, const devtools::Function& fn,
                            uintptr_t anchor, uint32_t expected_cookie, PageMatch& out) {
    if (anchor - fn.start < 24 || image.word(anchor) != 0xd10123a1u) return false;
    const bool alternate = image.word(anchor + 4) == 0xaa0003f9u && image.word(anchor + 8) == 0xd10123b4u;
    if (!alternate && (image.word(anchor + 4) != 0xaa0003f5u || image.word(anchor + 8) != 0xd10123b7u))
        return false;
    const uintptr_t call = anchor + 12;
    const uintptr_t copy_site = anchor - 4;
    const uintptr_t allocate = directCall(image, copy_site);
    const uintptr_t copy = directCall(image, call);
    devtools::Function alloc_fn{}, copy_fn{};
    if (!allocate || !copy || allocate == copy
            || !image.function(allocate, alloc_fn, true) || alloc_fn.size < 0x34
            || !image.function(copy, copy_fn, true) || copy_fn.size < 0x28
            || image.word(allocate) != 0xd503233fu || image.word(copy) != 0xd503233fu
            || image.word(copy + 0x1c) != 0xa9007c1fu || image.word(copy + 0x20) != 0xf900081fu)
        return false;
    // Older loops use an end pointer. Counted loops pass the vector length directly.
    const bool counted = image.word(copy + 0x24) == 0xf9400435u;
    if (!counted && (alternate || image.word(copy + 0x24) != 0xf9400439u)) return false;

    PageAllocator abi = PageAllocator::None;
    uintptr_t site = 0;
    uint32_t inner = 0;
    uint64_t tag = 0;
    const uint32_t alloc_2c = image.word(allocate + 0x2c);
    const uint32_t alloc_30 = image.word(allocate + 0x30);
    if (!counted && image.word(call - 20) == 0x52800300u
            && alloc_2c == 0xaa0003f3u && alloc_30 == 0xf94002c8u) {
        abi = PageAllocator::SizeOnly;
        site = call - 20;
        inner = 0x58;
    } else if (image.word(call - 32) == 0x52800300u
            && alloc_2c == 0xaa0103f3u && alloc_30 == 0xaa0003f4u) {
        abi = PageAllocator::Tagged;
        site = call - 36;
        inner = counted ? 0x64 : 0x68;
        const uint32_t chunks[4] = {
            image.word(site), image.word(site + 8), image.word(site + 12), image.word(site + 16),
        };
        if ((chunks[0] & 0xffe0001fu) != 0xd2800001u
                || (chunks[1] & 0xffe0001fu) != 0xf2a00001u
                || (chunks[2] & 0xffe0001fu) != 0xf2c00001u
                || (chunks[3] & 0xffe0001fu) != 0xf2e00001u) return false;
        for (int i = 0; i < 4; ++i) {
            tag |= static_cast<uint64_t>((chunks[i] >> 5) & 0xffffu) << (16 * i);
        }
        if (!tag) return false;
    } else {
        return false;
    }

    const uintptr_t entry = copy + inner + 0x44;
    const uintptr_t advance = entry + (counted ? 28 : 32);
    if (advance + 68 > copy + copy_fn.size || directCall(image, copy + inner) != allocate
            || image.word(entry) != 0x3940c109u                     // optional value at +48
            || image.word(entry + 4) != (counted ? 0x340000c9u : 0x340000e9u)
            || image.word(entry + 8) != 0xa9007c1fu || image.word(entry + 12) != 0xf900081fu
            || image.word(entry + 16) != (counted ? 0xa9418901u : 0xa9418d01u)
            || (!counted && image.word(entry + 20) != 0x8b030022u)
            || image.word(advance - 4) != 0x3900c338u
            || image.word(advance) != 0x9100e2f7u                  // 56-byte map entry
            || image.word(advance + 4) != (counted ? 0xd10006b5u : 0xeb17029fu)
            || image.word(advance + 56) != 0x52800709u
            || image.word(advance + 60) != 0x9ac90d08u
            || image.word(advance + 64) != 0xf9000668u) return false;
    const uintptr_t entry_callee = directCall(image, advance - 8);
    devtools::Function value_fn{};
    if (!entry_callee || entry_callee == allocate || entry_callee == copy
            || !image.function(entry_callee, value_fn, true)
            || image.word(entry_callee) != 0xd503233fu) return false;

    const unsigned distance = alternate ? 308 : 304;
    if (site - fn.start < distance) return false;
    const uintptr_t renderer = site - distance;
    const uint32_t renderer_w = image.word(renderer);
    if (image.word(site - 44) != (alternate ? 0x9100e2f7u : 0x9100e2b5u)
            || (alternate ? renderer_w != 0xf94006e8u : (renderer_w != 0xf9400748u && renderer_w != 0xf9400768u))
            || image.word(renderer + 4) != (alternate ? 0xb40001c8u : 0xb40001a8u)) return false;

    const unsigned reg = (renderer_w >> 5) & 31u;
    const uintptr_t scan_begin = renderer - fn.start > 0x600 ? renderer - 0x600 : fn.start;
    uintptr_t cookie = 0;
    uint32_t state_cookie = 0;
    for (uintptr_t p = scan_begin; p + 12 <= renderer; p += 4) {
        const uint32_t w0 = image.word(p);
        if ((w0 & 0xffc003ffu) != (0xf9400000u | (19u << 5) | reg)) continue;
        const uint32_t off = ((w0 >> 10) & 0xfffu) * 8u;
        if (off < 0x80u || off > 0x400u) continue;
        if ((image.word(p + 4) & 0xff00001fu) != (0xb4000000u | reg)) continue;
        if ((image.word(p + 8) & 0xffffffe0u) != (0xf9400000u | (reg << 5))) continue;
        if (cookie) return false;
        cookie = p;
        state_cookie = off;
    }
    if (!cookie || state_cookie != expected_cookie) return false;

    out = {cookie, site, copy_site, allocate, copy, entry, state_cookie, 0x08u, abi, tag};
    return true;
}

inline PageMatch locatePage(const devtools::Image& image, const devtools::Located& loc,
                            uintptr_t anchor = 0, bool* hit = nullptr) {
    if (hit) *hit = false;
    devtools::Function fn{};
    if (loc.cookie_renderer_state_offset != 8 || !loc.session_state_cookie_offset
            || !image.function(loc.attach_to_agent, fn, true) || fn.size > 0x4000) return {};
    PageMatch found{};
    if (!(anchor & 3u) && anchor >= fn.start + 24 && anchor - fn.start + 16 <= fn.size
            && matchPageAnchor(image, fn, anchor, loc.session_state_cookie_offset, found)) {
        if (hit) *hit = true;
        return found;
    }
    for (uint32_t offset = 24; offset + 16 <= fn.size; offset += 4) {
        PageMatch candidate{};
        if (!matchPageAnchor(image, fn, fn.start + offset, loc.session_state_cookie_offset, candidate)) continue;
        if (found.allocate) return {};
        found = candidate;
    }
    return found;
}

}  // namespace detail
}  // namespace chromix::verified
