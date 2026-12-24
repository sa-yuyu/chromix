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

// CanDownload moves the callback from x3, calls its invoke slot with the Java
// decision, then drops its state. All three cleanup sites must agree on Release.
inline bool downloadBody(const devtools::Image& image, uintptr_t entry) {
    return image.contains(entry, 0x174, PF_R | PF_X) && image.word(entry + 0x1c) == 0xaa0303f6
        && exactFunction(image, entry, 0x174)
        && image.word(entry) == 0xd503233f && image.word(entry + 4) == 0xd10283ff
        && image.word(entry + 8) == 0xa9067bfd && image.word(entry + 12) == 0xf9003bf7
        && image.word(entry + 0x20) == 0xaa0203f4 && image.word(entry + 0x2c) == 0xf9000fa3
        && image.word(entry + 0xc4) == 0xf9400fa0 && image.word(entry + 0xcc) == 0xf9001be0
        && image.word(entry + 0xd0) == 0x72001e7f && image.word(entry + 0xd4) == 0xf9000fbf
        && image.word(entry + 0xd8) == 0x1a9f07e1 && image.word(entry + 0xdc) == 0xf9400408
        && image.word(entry + 0xe0) == 0xd63f0100 && image.word(entry + 0xe4) == 0x9100c3e0;
}

inline bool releasesState(const devtools::Image& image, uintptr_t entry, uintptr_t release) {
    return release && directCall(image, entry + 0x118) == release && directCall(image, entry + 0x15c) == release
        && exactFunction(image, release, 0x138) && image.word(release) == 0xd503233f
        && image.word(release + 4) == 0xa9be7bfd && image.word(release + 0x10) == 0xf9400013
        && image.word(release + 0x14) == 0xb50000b3 && image.word(release + 0x34) == 0x7100041f
        && image.word(release + 0x3c) == 0xf9400a70; // destroy slot after the last reference
}

inline DownloadPair locateDownload(const devtools::Image& image) {
    uintptr_t candidate = 0;
    image.visitFunctionSpans(0x174, [&](uintptr_t start) {
        if (!downloadBody(image, start)) return true;
        if (candidate) {
            candidate = 0;
            return false;
        }
        candidate = start;
        return true;
    });
    if (!candidate) return {};
    const auto release = directCall(image, candidate + 0xe8);
    if (!releasesState(image, candidate, release)) return {};
    return {candidate, release};
}

// page.GetMainDocument() loads x19. The intervening agent-cluster ID store
// uses either a base register or a temporary formed from the stack pointer.
inline bool selectsMainFrame(const devtools::Image& image, uintptr_t post, uintptr_t call) {
    bool found = false;
    for (auto pc = post + 4; pc + 16 < call; pc += 4) {
        if (image.word(pc) != 0xf940ba73) continue; // ldr x19, [x19, #0x170]
        if (found || !directCall(image, pc - 4) || image.word(pc + 4) != 0x3dc00000) return false;
        auto store = pc + 8;
        if (image.word(store) == 0x9109e7e8) { // add x8, sp, #0x279
            store += 4;
            if (image.word(store) != 0x3c8ff100) return false; // stur q0, [x8, #255]
        } else if (image.word(store) != 0x3c8b82c0) return false; // stur q0, [x22, #184]
        const auto guard = image.word(store + 4);
        if ((guard & 0xff00001f) != 0xb4000013) return false; // cbz x19
        const auto skip = devtools::addSigned(store + 4, devtools::signExtend((guard >> 5) & 0x7ffffu, 19) * 4);
        if (skip <= call || skip >= post + 0x3a8) return false;
        found = true;
    }
    return found;
}

inline bool matchFramePortSite(const devtools::Image& image, uintptr_t post, uintptr_t pc, uintptr_t& dispatch) {
    if (!image.contains(post, 0x3a8, PF_R | PF_X) || pc < post + 0x280 || pc >= post + 0x3a8) return false;
    if (image.word(pc - 12) != 0xaa1303e0 || image.word(pc - 8) != 0xaa1403e2
            || image.word(pc - 4) != 0xaa1703e3) return false;
    const auto target = directCall(image, pc);
    if (!target || !selectsMainFrame(image, post, pc) || !exactFunction(image, target, 0x130)
            || image.word(target) != 0xd503233f || image.word(target + 4) != 0xa9bc7bfd
            || image.word(target + 8) != 0xa9015ffc || image.word(target + 12) != 0x910003fd
            || image.word(target + 0x20) != 0xb9415081 || image.word(target + 0x30) != 0xaa0003f6
            || image.word(target + 0x44) != 0xf944eec8
            || !image.contains(directCall(image, target + 0xa0), 4, PF_R | PF_X)) return false;
    dispatch = target;
    return true;
}

// RenderFrameHostAndroid holds the frame pointer at +8. Check the loads in
// two JNI cases before accepting the WebContents message delivery path.
inline FramePort locateFramePort(const devtools::Image& image) {
    const auto frames = image.findDynamicSymbol("Java_J_N_OJ");
    if (!exactFunction(image, frames, 0x1548) || image.word(frames + 0x80) != 0xf9400668
            || image.word(frames + 0x638) != 0xf9400660) return {};
    devtools::Function jni{};
    if (!image.function(image.findDynamicSymbol("Java_J_N_VJOOOO"), jni, true)
            || jni.size > 0x4000) return {};
    uintptr_t post = 0;
    for (uint32_t off = 20; off < jni.size; off += 4) {
        const auto pc = jni.start + off;
        const auto target = directCall(image, pc);
        if (!target || image.word(pc - 4) != 0xaa1403e1 || image.word(pc - 8) != 0x910083e5
                || image.word(pc - 12) != 0x9100c3e4 || image.word(pc - 16) != 0x910003e3
                || image.word(pc - 20) != 0xd10063a2 || !exactFunction(image, target, 0x3a8)
                || image.word(target) != 0xd503233f || image.word(target + 0x38) != 0xaa0003f3) continue;
        if (post) return {};
        post = target;
    }
    if (!post) return {};
    // Find the unique call passing the selected main frame and the two origins.
    FramePort route{};
    for (uint32_t off = 0x280; off < 0x3a8; off += 4) {
        const auto pc = post + off;
        uintptr_t target = 0;
        if (!matchFramePortSite(image, post, pc, target)) continue;
        if (route.dispatch) return {};
        route = {target, pc + 4};
    }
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

inline PageMatch locatePage(const devtools::Image& image, const devtools::Located& loc) {
    devtools::Function fn{};
    if (loc.cookie_renderer_state_offset != 8 || !loc.session_state_cookie_offset
            || !image.function(loc.attach_to_agent, fn, true) || fn.size > 0x4000) return {};
    PageMatch found{};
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
