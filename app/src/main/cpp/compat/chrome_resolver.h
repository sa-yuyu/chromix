// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "chrome_158.h"
#include "chrome_159.h"
#include "../devtools_locator.h"

namespace chromix::verified {

inline const Build* findBuild(std::string_view id) {
    for (const auto& build : chrome159) {
        if (build.id == id) return &build;
    }
    for (const auto& build : chrome158) {
        if (build.id == id) return &build;
    }
    return nullptr;
}

inline const char* checkAbi(const devtools::Image& image, uintptr_t base) {
    Elf64_Ehdr header{};
    if (!image.read(base, header)) return "missing_elf_header";
    if (header.e_machine != EM_AARCH64 || header.e_ident[EI_CLASS] != ELFCLASS64
            || header.e_ident[EI_DATA] != ELFDATA2LSB) return "unsupported_abi";
    return nullptr;
}

inline uintptr_t match(const devtools::Image& image, uintptr_t base, const Signature& sig) {
    if (!sig.offset || sig.offset > UINTPTR_MAX - base || !sig.words[0].expected) return 0;
    const uintptr_t p = base + sig.offset;
    if (!image.contains(p, sig.length, PF_R | PF_X)) return 0;
    for (const auto& [at, expected] : sig.words) {
        if (!expected) continue;
        if (size_t(at) + 4 > sig.length || image.word(p + at) != expected) return 0;
    }
    return p;
}

struct Targets {
    const char* restore_error = nullptr;
    const char* download_error = nullptr;
    uintptr_t restore = 0, download = 0, release = 0;
    bool restore_dynamic = false;
};

namespace detail {

inline bool isSafePrologueInsn(uint32_t w) {
    if (!w) return false;
    if (w == 0xd503233fu || w == 0xd503245fu || w == 0xd50324dfu || w == 0xd503201fu) return true;
    if (((w >> 26) & 0x7u) == 0x5u) return false;  // branches / system
    if ((w & 0x1f000000u) == 0x10000000u) return false;  // ADR / ADRP
    if ((w & 0x3b000000u) == 0x18000000u) return false;  // LDR / PRFM literal
    return true;
}

inline bool hasValidRestorePrologue(const devtools::Image& image, const devtools::Function& fn) {
    if (fn.size < 0x40 || !image.contains(fn.start, 20, PF_R | PF_X)) return false;
    const uint32_t w0 = image.word(fn.start);
    const bool valid_start =
            w0 == 0xd503233fu                                  // paciasp
            || w0 == 0xd503245fu                               // bti c
            || w0 == 0xd50324dfu                               // bti jc
            || (w0 & 0xffc003ffu) == 0xd10003ffu               // sub sp, sp, #imm
            || (w0 & 0xffc003e0u) == 0xa98003e0u               // stp ..., [sp, #imm]!
            || (w0 & 0xffc003e0u) == 0xa90003e0u;              // stp ..., [sp, #imm]
    if (!valid_start) return false;
    for (uint32_t off = 0; off < 20; off += 4) {
        if (!isSafePrologueInsn(image.word(fn.start + off))) return false;
    }
    return true;
}

inline bool writesArgReg1to7(uint32_t w) {
    if ((w & 0xfffff000u) == 0xd5032000u) return false;        // hint (bti / autiasp / paciasp / nop)
    if (((w >> 26) & 0x7u) == 0x5u) return true;               // disallow intermediate branches/calls
    const unsigned base = (w >> 5) & 31u;
    const bool argBase = base >= 1 && base <= 7;
    if ((w & 0x3a000000u) == 0x38000000u) {                    // single register load/store
        // Do not classify atomic operations or authenticated loads as simple stores.
        if ((w & 0x01200000u) == 0x00200000u && (w & 0xc00u) != 0x800u) return true;
        if (argBase && (w & 0x01200400u) == 0x00000400u) return true;
        if (w & 0x04000000u) return false;                      // SIMD/FP data register
        if ((w & 0x00c00000u) == 0) return false;               // GPR store
    }
    if ((w & 0x3e000000u) == 0x2c000000u) return argBase && (w & 0x00800000u); // SIMD pair
    if ((w & 0x0e800000u) == 0x0c800000u) return argBase;       // SIMD structure post-index
    if ((w & 0x3e400000u) == 0x28000000u) {                    // GPR stp/stnp
        if ((w & 0x00800000u) != 0u) {                         // pre/post-index writeback updates Rn
            const unsigned rn = (w >> 5) & 31u;
            return rn >= 1 && rn <= 7;
        }
        return false;
    }
    if ((w & 0x3e400000u) == 0x28400000u) {                    // GPR ldp/ldnp
        const unsigned rt = w & 31u;
        const unsigned rt2 = (w >> 10) & 31u;
        const unsigned rn = (w >> 5) & 31u;
        const bool wb = (w & 0x00800000u) != 0u;
        return (rt >= 1 && rt <= 7) || (rt2 >= 1 && rt2 <= 7) || (wb && rn >= 1 && rn <= 7);
    }
    const unsigned rd = w & 31u;
    return rd >= 1 && rd <= 7;
}

inline bool isSinglePtrTailCall(const devtools::Image& image, const devtools::Function& vj, uint32_t b_off) {
    bool saw_epilogue = false;
    bool saw_x0_load = false;
    for (uint32_t back = 4; back <= 40 && back <= b_off; back += 4) {
        const uint32_t w = image.word(vj.start + b_off - back);
        if (w == 0xd503249fu || w == 0xd65f03c0u
                || (w & 0xfc000000u) == 0x14000000u
                || (w & 0xfffffc1fu) == 0xd61f0000u) {
            break;  // previous case boundary (bti j / ret / b / br)
        }
        if (writesArgReg1to7(w)) return false;
        if (w == 0xd50323bfu || (w & 0xffc003ffu) == 0x910003ffu) saw_epilogue = true;
        if ((w & 0xffc0001fu) == 0xf9400000u || (w & 0xffe0ffffu) == 0xaa0003e0u) saw_x0_load = true;
    }
    return saw_epilogue && saw_x0_load;
}

inline bool followSinglePtrThunk(const devtools::Image& image, const devtools::Function& fn,
                                 devtools::Function& out) {
    if (fn.size > 0x20 || !image.contains(fn.start, fn.size, PF_R | PF_X)) return false;
    uintptr_t target = 0;
    for (uint32_t off = 0; off + 4 <= fn.size; off += 4) {
        const uint32_t w = image.word(fn.start + off);
        if (w == 0xd503233fu || w == 0xd503245fu || w == 0xd50324dfu
                || w == 0xd503241fu || w == 0xd503201fu) {
            continue;
        }
        if ((w & 0xffc003ffu) == 0xf9400000u) continue;  // ldr x0, [x0, #imm]
        bool is_bl = false;
        const uintptr_t dst = devtools::Image::decodeBranchTarget(fn.start + off, w, &is_bl);
        if (!is_bl && dst && off + 4 == fn.size) {
            target = dst;
            break;
        }
        return false;
    }
    return target && image.function(target, out, true);
}

inline bool referencesNulString(const devtools::Image& image, const devtools::Function& fn,
                                std::string_view needle) {
    if (fn.size < 8 || !image.contains(fn.start, fn.size, PF_R | PF_X)) return false;
    for (uint32_t off = 0; off + 8 <= fn.size; off += 4) {
        unsigned rd = 0;
        uintptr_t page = 0;
        if (!devtools::Image::decodeAdrp(fn.start + off, image.word(fn.start + off), rd, page)) continue;
        for (uint32_t d = 4; d <= 16 && off + d + 4 <= fn.size; d += 4) {
            unsigned dst = 0;
            uint32_t imm = 0;
            const uint32_t w = image.word(fn.start + off + d);
            if (devtools::Image::decodeAddImm12(w, rd, dst, imm)) {
                if (imm <= UINTPTR_MAX - page) {
                    const uintptr_t addr = page + imm;
                    if (addr > 0 && image.contains(addr - 1, needle.size() + 2)) {
                        const auto* p = reinterpret_cast<const char*>(addr - 1);
                        if (p[0] == '\0' && std::memcmp(p + 1, needle.data(), needle.size()) == 0
                                && p[needle.size() + 1] == '\0') {
                            return true;
                        }
                    }
                }
                if (dst == rd) break;
            } else {
                unsigned nrd = 0;
                uintptr_t np = 0;
                if (devtools::Image::decodeAdrp(fn.start + off + d, w, nrd, np) && nrd == rd) break;
            }
        }
    }
    return false;
}

}  // namespace detail

// Resolves NavigationControllerImpl::LoadIfNecessary via Java_J_N_VJ without full-library scans.
inline const char* locateRestoreDynamic(const devtools::Image& image, uintptr_t& out) {
    out = 0;
    const uintptr_t vj = image.findDynamicSymbol("Java_J_N_VJ");
    devtools::Function vj_fn{};
    if (!vj || !image.function(vj, vj_fn, true) || !image.contains(vj_fn.start, vj_fn.size, PF_R | PF_X)) {
        return "restore_not_found";
    }
    uintptr_t first = 0;
    for (uint32_t off = 0; off + 4 <= vj_fn.size; off += 4) {
        bool is_bl = false;
        const uintptr_t dst = devtools::Image::decodeBranchTarget(vj_fn.start + off, image.word(vj_fn.start + off), &is_bl);
        if (is_bl || !dst || (dst >= vj_fn.start && dst < vj_fn.start + vj_fn.size)) continue;
        if (!detail::isSinglePtrTailCall(image, vj_fn, off)) continue;
        devtools::Function cand{};
        if (!image.function(dst, cand, true)) continue;
        if (cand.size <= 0x20) {
            devtools::Function thunked{};
            if (!detail::followSinglePtrThunk(image, cand, thunked)) continue;
            cand = thunked;
        }
        if (first && cand.start == first) continue;
        if (detail::referencesNulString(image, cand, "Navigation.LoadIfNecessaryType")) {
            if (!first) first = cand.start;
            else return "restore_ambiguous";
        }
    }
    if (!first) return "restore_not_found";
    devtools::Function unique{};
    if (!image.function(first, unique, true) || !detail::hasValidRestorePrologue(image, unique))
        return "restore_not_found";
    out = first;
    return nullptr;
}

inline Targets resolve(const devtools::Image& image, uintptr_t base, std::string_view id,
                       bool stable, bool hookAvailable) {
    if (!stable) return {"non_stable", "non_stable"};
    if (!hookAvailable) return {"hook_unavailable", "hook_unavailable"};
    if (const char* error = checkAbi(image, base)) return {error, error};
    const auto* build = findBuild(id);
    Targets targets;
    if (build && build->restore.offset) {
        targets.restore = match(image, base, build->restore);
        if (!targets.restore) targets.restore_error = "restore_signature_mismatch";
    } else {
        targets.restore_error = locateRestoreDynamic(image, targets.restore);
        targets.restore_dynamic = targets.restore != 0;
    }
    if (!build) {
        targets.download_error = "unverified_build";
        return targets;
    }
    const auto download = match(image, base, build->download);
    const auto release = match(image, base, build->release);
    if (download && release) {
        targets.download = download;
        targets.release = release;
    } else {
        targets.download_error = "download_signature_mismatch";
    }
    return targets;
}

// Observer ABI and session layout are verified independently of the inline hooks.
inline const char* resolveInheritance(const devtools::Image& image, uintptr_t base,
                                      std::string_view id, bool stable, devtools::Located& out) {
    const auto* build = stable ? findBuild(id) : nullptr;
    if (!build || !build->inheritance.vtable) return "inheritance_unverified";
    if (const char* error = checkAbi(image, base)) return error;
    const auto& spec = build->inheritance;
    devtools::Located loc{};
    loc.handle_command = match(image, base, spec.command);
    loc.add_observer = match(image, base, spec.observer);
    loc.rfh_attach_session = match(image, base, spec.attach);
    if (!loc.handle_command || !loc.add_observer || !loc.rfh_attach_session) {
        return "locate_failed:inheritance_signature";
    }

    loc.rfh_vtable = devtools::addSigned(base, spec.vtable);
    loc.rfh_vtable_slots = spec.slots;
    loc.attach_session_offset = spec.attach_offset;
    if (spec.slots < 38 || spec.slots > 128 || (spec.attach_offset & 3u)
            || spec.attach_offset / 4u >= spec.slots
            || !image.contains(loc.rfh_vtable, spec.slots * 4u)
            || image.entry(loc.rfh_vtable, 1) != devtools::addSigned(base, spec.attach_client)
            || image.entry(loc.rfh_vtable, spec.attach_offset / 4u) != loc.rfh_attach_session
            || image.entry(loc.rfh_vtable, spec.slots - 1) != devtools::addSigned(base, spec.last_slot)) {
        return "locate_failed:inheritance_vtable";
    }
    for (uint32_t slot = 0; slot < spec.slots; ++slot) {
        const uintptr_t target = image.entry(loc.rfh_vtable, slot);
        if ((target & 3u) || !image.contains(target, 4, PF_R | PF_X)) {
            return "locate_failed:inheritance_slot";
        }
    }
    if (spec.script_stride < 0x40 || spec.script_id + 24u > spec.script_stride
            || spec.script_source + 24u > spec.script_stride
            || spec.script_is_set + 4u > spec.script_stride
            || spec.script_id + 24u > spec.script_source
            || (spec.cookie_renderer_state & 7u) != 0
            || spec.observer_force_slot != 0x08u || spec.observer_attached_slot != 0x18u) {
        return "locate_failed:inheritance_layout";
    }
    loc.root_session_offset = spec.root_session;
    loc.session_id_offset = spec.session_id;
    loc.session_state_cookie_offset = spec.state_cookie;
    loc.script_entry_stride = spec.script_stride;
    loc.script_entry_id_offset = spec.script_id;
    loc.script_entry_source_offset = spec.script_source;
    loc.script_entry_is_set_offset = spec.script_is_set;
    loc.cookie_renderer_state_offset = spec.cookie_renderer_state;
    loc.observer_force_slot_offset = spec.observer_force_slot;
    loc.observer_attached_slot_offset = spec.observer_attached_slot;
    out = loc;
    return nullptr;
}

struct PageCapability {
    const char* error = "unverified_build";
    uintptr_t allocate = 0, copy = 0;
    uint64_t allocation_tag = 0;
    std::string_view enabled_key{};
    PageAllocator allocator = PageAllocator::None;
};

inline bool validPageLayout(const PageRestore& p, const devtools::Located& loc) {
    // Compare the independently observed AttachToAgent loads with the inheritance layout.
    if (!p.state_cookie || (p.state_cookie & 7u) || p.state_cookie != loc.session_state_cookie_offset
            || !p.cookie_renderer_state || (p.cookie_renderer_state & 7u)
            || p.cookie_renderer_state != loc.cookie_renderer_state_offset
            || p.enabled_key.empty() || p.enabled_key.size() > 22) return false;
    return (p.allocator == PageAllocator::SizeOnly && !p.allocation_tag)
        || (p.allocator == PageAllocator::Tagged && p.allocation_tag);
}

// Optional extension of a verified session layout. Never scan for a substitute.
inline PageCapability resolvePage(const devtools::Image& image, uintptr_t base, std::string_view id,
                                  bool stable, const devtools::Located& loc, bool enabled) {
    if (!enabled) return {"disabled"};
    if (!stable) return {"non_stable"};
    const auto* build = findBuild(id);
    if (!build || !build->page.allocate.offset) return {};
    if (const char* error = checkAbi(image, base)) return {error};
    const auto& p = build->page;
    if (!validPageLayout(p, loc)) return {"layout_mismatch"};
    const auto allocate = match(image, base, p.allocate);
    const auto copy = match(image, base, p.copy);
    if (!allocate || !copy || !match(image, base, p.cookie) || !match(image, base, p.allocation_site)
            || !match(image, base, p.copy_site) || !match(image, base, p.copy_entry))
        return {"signature_mismatch"};
    return {nullptr, allocate, copy, p.allocation_tag, p.enabled_key, p.allocator};
}

}  // namespace chromix::verified
