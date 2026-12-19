// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "../devtools_locator.h"

namespace chromix::verified {

struct FramePort {
    uintptr_t dispatch = 0, caller = 0;
};

struct DownloadPair {
    uintptr_t entry = 0, release = 0;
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
        if (image.word(pc - 12) != 0xaa1303e0 || image.word(pc - 8) != 0xaa1403e2
                || image.word(pc - 4) != 0xaa1703e3) continue;
        const auto target = directCall(image, pc);
        if (route.dispatch || !selectsMainFrame(image, post, pc) || !exactFunction(image, target, 0x130)
                || image.word(target) != 0xd503233f || image.word(target + 4) != 0xa9bc7bfd
                || image.word(target + 8) != 0xa9015ffc || image.word(target + 12) != 0x910003fd
                || image.word(target + 0x20) != 0xb9415081 || image.word(target + 0x30) != 0xaa0003f6
                || image.word(target + 0x44) != 0xf944eec8
                || !image.contains(directCall(image, target + 0xa0), 4, PF_R | PF_X)) return {};
        route = {target, pc + 4};
    }
    return route;
}

}  // namespace detail
}  // namespace chromix::verified
