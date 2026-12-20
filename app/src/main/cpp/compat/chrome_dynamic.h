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

// Match the two verified AttachToAgent Page-clone shapes (SizeOnly and Tagged).
// Never matches generic allocators without the enclosing cookie + renderer_state + copy_entry proof.
inline bool matchPageAnchor(const devtools::Image& image, uintptr_t anchor_pc,
                            uint32_t expected_cookie, uint32_t expected_renderer_state, PageMatch& out) {
    if (expected_renderer_state != 0x08u || (anchor_pc & 3u) || anchor_pc < 0x800u
            || !image.contains(anchor_pc, 16, PF_R | PF_X)) return false;
    if (image.word(anchor_pc) != 0xd10123a1u || image.word(anchor_pc + 4) != 0xaa0003f5u
            || image.word(anchor_pc + 8) != 0xd10123b7u) return false;
    const uintptr_t call = anchor_pc + 12;
    const uintptr_t copy_site = call - 16;
    if (!image.contains(copy_site, 20, PF_R | PF_X)) return false;
    const uintptr_t allocate = directCall(image, copy_site);
    const uintptr_t copy = directCall(image, call);
    if (!allocate || !copy || !image.contains(allocate, 0x34, PF_R | PF_X)
            || !image.contains(copy, 0x70, PF_R | PF_X)) return false;
    if (image.word(allocate) != 0xd503233fu || image.word(copy) != 0xd503233fu
            || image.word(copy + 0x24) != 0xf9400439u) return false;

    PageAllocator abi = PageAllocator::None;
    uintptr_t site = 0;
    uint32_t inner = 0;
    uint64_t tag = 0;
    const uint32_t alloc_2c = image.word(allocate + 0x2c);
    const uint32_t alloc_30 = image.word(allocate + 0x30);
    if (call >= 20 && image.contains(call - 20, 4, PF_R | PF_X)
            && image.word(call - 20) == 0x52800300u
            && alloc_2c == 0xaa0003f3u && alloc_30 == 0xf94002c8u) {
        abi = PageAllocator::SizeOnly;
        site = call - 20;
        inner = 0x58;
    } else if (call >= 36 && image.contains(call - 36, 20, PF_R | PF_X)
            && image.word(call - 32) == 0x52800300u
            && alloc_2c == 0xaa0103f3u && alloc_30 == 0xaa0003f4u) {
        abi = PageAllocator::Tagged;
        site = call - 36;
        inner = 0x68;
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
    if (!image.contains(copy + inner, 4, PF_R | PF_X)
            || !image.contains(entry, 0x64, PF_R | PF_X)) return false;
    if (directCall(image, copy + inner) != allocate
            || image.word(entry) != 0x3940c109u
            || image.word(entry + 16) != 0xa9418d01u
            || image.word(entry + 32) != 0x9100e2f7u
            || image.word(entry + 96) != 0xf9000668u) return false;
    const uintptr_t entry_callee = directCall(image, entry + 24);
    if (!entry_callee || !image.contains(entry_callee, 4, PF_R | PF_X)
            || image.word(entry_callee) != 0xd503233fu) return false;

    if (site < 304 + 0x600) return false;
    const uintptr_t stride = site - 44;
    const uintptr_t renderer = site - 304;
    if (!image.contains(renderer, 304, PF_R | PF_X)) return false;
    const uint32_t renderer_w = image.word(renderer);
    if (image.word(stride) != 0x9100e2b5u
            || (renderer_w != 0xf9400748u && renderer_w != 0xf9400768u)
            || image.word(renderer + 4) != 0xb40001a8u) return false;

    const unsigned reg = (renderer_w >> 5) & 31u;
    const uintptr_t scan_begin = renderer - 0x600;
    if (!image.contains(scan_begin, 0x600, PF_R | PF_X)) return false;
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
    if (!cookie || (expected_cookie && state_cookie != expected_cookie)) return false;

    out = {cookie, site, copy_site, allocate, copy, entry, state_cookie, 0x08u, abi, tag};
    return true;
}

inline PageMatch locatePage(const devtools::Image& image, uint32_t expected_cookie,
                            uint32_t expected_renderer_state) {
    PageMatch found{};
    size_t hits = 0;
    image.codeRegions([&](uintptr_t begin, uintptr_t end) {
        if (hits > 1) return;
        begin = (begin + 3u) & ~uintptr_t(3);
        for (uintptr_t pc = begin; pc + 16 <= end; pc += 4) {
            if (image.word(pc) != 0xd10123a1u) continue;
            PageMatch cand{};
            if (!matchPageAnchor(image, pc, expected_cookie, expected_renderer_state, cand)) continue;
            if (++hits > 1) return;
            found = cand;
        }
    });
    return hits == 1 ? found : PageMatch{};
}

}  // namespace detail
}  // namespace chromix::verified
