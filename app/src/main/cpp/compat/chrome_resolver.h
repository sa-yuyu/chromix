// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include "chrome_158.h"
#include "chrome_159.h"
#include "chrome_cache.h"
#include "chrome_dynamic.h"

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
    FramePort frame_port{};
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

inline bool validInheritanceLayout(const devtools::Image& image, const devtools::Located& loc) {
    if (!loc.handle_command || !loc.add_observer || !loc.rfh_attach_session || !loc.rfh_vtable) return false;
    devtools::Function cmd{}, obs{}, att{};
    if (!image.function(loc.handle_command, cmd, true) || !image.function(loc.add_observer, obs, true)
            || !image.function(loc.rfh_attach_session, att, true)) return false;
    if (loc.rfh_vtable_slots < 38u || loc.rfh_vtable_slots > 128u || (loc.attach_session_offset & 3u)
            || loc.attach_session_offset / 4u >= loc.rfh_vtable_slots
            || !image.contains(loc.rfh_vtable, loc.rfh_vtable_slots * 4u)
            || image.entry(loc.rfh_vtable, loc.attach_session_offset / 4u) != loc.rfh_attach_session) {
        return false;
    }
    for (uint32_t slot = 0; slot < loc.rfh_vtable_slots; ++slot) {
        const uintptr_t target = image.entry(loc.rfh_vtable, slot);
        if ((target & 3u) || !image.contains(target, 4, PF_R | PF_X)) return false;
    }
    if (loc.root_session_offset == 0 || loc.root_session_offset > 0x100u || (loc.root_session_offset & 7u)
            || loc.session_id_offset != loc.root_session_offset + 8u
            || loc.session_state_cookie_offset < 0x80u || loc.session_state_cookie_offset > 0x400u
            || (loc.session_state_cookie_offset & 7u)
            || loc.script_entry_stride < 0x40u || loc.script_entry_stride > 0x80u
            || (loc.script_entry_stride & 7u)
            || loc.script_entry_id_offset + 24u > loc.script_entry_stride
            || loc.script_entry_source_offset + 24u > loc.script_entry_stride
            || loc.script_entry_is_set_offset + 4u > loc.script_entry_stride
            || loc.script_entry_id_offset + 24u > loc.script_entry_source_offset
            || (loc.cookie_renderer_state_offset & 7u) != 0
            || loc.observer_force_slot_offset != 0x08u
            || loc.observer_attached_slot_offset != 0x18u) {
        return false;
    }
    return true;
}

inline uintptr_t checkedOffset(uintptr_t base, uint64_t off) {
    if (!off || off > UINTPTR_MAX - base) return 0;
    return base + static_cast<uintptr_t>(off);
}

inline bool verifyCachedDownload(const devtools::Image& image, uintptr_t base,
                                 const LocatorCache& cache, DownloadPair& out) {
    if (!(cache.flags & LocatorCache::kHasDownload)) return false;
    const uintptr_t entry = checkedOffset(base, cache.download_off);
    const uintptr_t release = checkedOffset(base, cache.release_off);
    if (!entry || !release || !detail::downloadBody(image, entry)
            || detail::directCall(image, entry + 0xe8) != release
            || !detail::releasesState(image, entry, release)) return false;
    out = {entry, release};
    return true;
}

inline bool verifyCachedInheritance(const devtools::Image& image, uintptr_t base,
                                    const LocatorCache& cache, devtools::Located& out) {
    if (!(cache.flags & LocatorCache::kHasInheritance)) return false;
    devtools::Located loc{};
    loc.handle_command = checkedOffset(base, cache.handle_command_off);
    loc.add_observer = checkedOffset(base, cache.add_observer_off);
    loc.rfh_attach_session = checkedOffset(base, cache.rfh_attach_session_off);
    loc.rfh_vtable = checkedOffset(base, cache.rfh_vtable_off);
    loc.attach_client = checkedOffset(base, cache.attach_client_off);
    const uintptr_t last_slot = checkedOffset(base, cache.last_slot_off);
    loc.rfh_vtable_slots = cache.rfh_vtable_slots;
    loc.attach_session_offset = cache.attach_session_offset;
    loc.root_session_offset = cache.root_session_offset;
    loc.session_id_offset = cache.session_id_offset;
    loc.session_state_cookie_offset = cache.session_state_cookie_offset;
    loc.script_entry_stride = cache.script_entry_stride;
    loc.script_entry_id_offset = 0x00u;
    loc.script_entry_source_offset = 0x18u;
    loc.script_entry_is_set_offset = 0x50u;
    loc.cookie_renderer_state_offset = 0x08u;
    loc.observer_force_slot_offset = 0x08u;
    loc.observer_attached_slot_offset = 0x18u;
    if (!loc.rfh_vtable || loc.rfh_vtable < 8u || !image.contains(loc.rfh_vtable - 8u, 8u)
            || image.word(loc.rfh_vtable - 8u) != 0 || image.word(loc.rfh_vtable - 4u) != 0) {
        return false;
    }
    if (!validInheritanceLayout(image, loc)) return false;
    if (!loc.attach_client || !last_slot) return false;
    bool has_attach_client = false;
    for (uint32_t s = 0; s <= 4 && s < loc.rfh_vtable_slots; ++s) {
        if (image.entry(loc.rfh_vtable, s) == loc.attach_client) { has_attach_client = true; break; }
    }
    if (!has_attach_client || image.entry(loc.rfh_vtable, loc.rfh_vtable_slots - 1) != last_slot) return false;
    out = loc;
    return true;
}

inline void storeInheritanceCache(uintptr_t base, const devtools::Located& loc, const devtools::Image& image,
                                  LocatorCache& cache) {
    if (!loc.handle_command || !loc.add_observer || !loc.rfh_attach_session || !loc.rfh_vtable
            || loc.handle_command < base || loc.add_observer < base
            || loc.rfh_attach_session < base || loc.rfh_vtable < base) return;
    const uintptr_t last_slot = image.entry(loc.rfh_vtable, loc.rfh_vtable_slots - 1);
    const uintptr_t attach_client = loc.attach_client ? loc.attach_client : image.entry(loc.rfh_vtable, 1);
    if (!attach_client || !last_slot || attach_client < base || last_slot < base) return;
    cache.handle_command_off = loc.handle_command - base;
    cache.add_observer_off = loc.add_observer - base;
    cache.rfh_attach_session_off = loc.rfh_attach_session - base;
    cache.rfh_vtable_off = loc.rfh_vtable - base;
    cache.attach_client_off = attach_client - base;
    cache.last_slot_off = last_slot - base;
    cache.rfh_vtable_slots = loc.rfh_vtable_slots;
    cache.attach_session_offset = loc.attach_session_offset;
    cache.root_session_offset = loc.root_session_offset;
    cache.session_id_offset = loc.session_id_offset;
    cache.session_state_cookie_offset = loc.session_state_cookie_offset;
    cache.script_entry_stride = loc.script_entry_stride;
    cache.flags |= LocatorCache::kHasInheritance;
}

inline Targets resolve(const devtools::Image& image, uintptr_t base, std::string_view id,
                       bool stable, bool hookAvailable, int major = 0,
                       const LocatorCache* cached = nullptr, LocatorCache* updated = nullptr,
                       bool* downloadCacheHit = nullptr) {
    if (downloadCacheHit) *downloadCacheHit = false;
    if (!stable) return {"non_stable", "non_stable"};
    if (!hookAvailable) return {"hook_unavailable", "hook_unavailable"};
    if (const char* error = checkAbi(image, base)) return {error, error};
    Targets targets;
    targets.restore_error = locateRestoreDynamic(image, targets.restore);
    const auto* build = findBuild(id);
    const auto* policy = build ? nullptr : findMajor(major);
    const bool allowFramePort = build ? build->frame_port : (policy && policy->frame_port);
    const bool allowDownload = build ? build->download : (policy && policy->download);
    if (allowFramePort) targets.frame_port = detail::locateFramePort(image);
    if (allowDownload) {
        DownloadPair pair{};
        if (cached && verifyCachedDownload(image, base, *cached, pair)) {
            if (downloadCacheHit) *downloadCacheHit = true;
        } else {
            pair = detail::locateDownload(image);
        }
        targets.download = pair.entry;
        targets.release = pair.release;
        if (!pair.entry) {
            targets.download_error = "download_signature_mismatch";
        } else if (updated && pair.entry >= base && pair.release >= base) {
            updated->download_off = pair.entry - base;
            updated->release_off = pair.release - base;
            updated->flags |= LocatorCache::kHasDownload;
        }
    } else {
        targets.download_error = "unverified_build";
    }
    return targets;
}

// Observer ABI and session layout are verified independently of the inline hooks.
inline const char* resolveInheritance(const devtools::Image& image, uintptr_t base,
                                      std::string_view id, bool stable, devtools::Located& out,
                                      int major = 0, const LocatorCache* cached = nullptr,
                                      LocatorCache* updated = nullptr, bool* cacheHit = nullptr) {
    if (cacheHit) *cacheHit = false;
    if (!stable) return "inheritance_unverified";
    if (const char* error = checkAbi(image, base)) return error;
    const auto* build = findBuild(id);
    if (build) {
        if (!build->inheritance.vtable) return "inheritance_unverified";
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
        loc.attach_client = devtools::addSigned(base, spec.attach_client);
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

    const auto* policy = findMajor(major);
    if (!policy || !policy->inheritance) return "inheritance_unverified";
    devtools::Located loc{};
    if (cached && verifyCachedInheritance(image, base, *cached, loc)) {
        if (cacheHit) *cacheHit = true;
        out = loc;
        if (updated) storeInheritanceCache(base, loc, image, *updated);
        return nullptr;
    }
    const auto status = image.locate(loc);
    if (status != devtools::LocateStatus::Found) {
        return "locate_failed:inheritance_dynamic";
    }
    if (!validInheritanceLayout(image, loc)) {
        return "locate_failed:inheritance_layout";
    }
    out = loc;
    if (updated) storeInheritanceCache(base, loc, image, *updated);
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

inline bool verifyCachedPage(const devtools::Image& image, uintptr_t base, const LocatorCache& cache,
                             const devtools::Located& loc, PageMatch& out) {
    if (!(cache.flags & LocatorCache::kHasPage)) return false;
    const uintptr_t anchor = checkedOffset(base, cache.page_anchor_off);
    const uintptr_t alloc = checkedOffset(base, cache.page_allocate_off);
    const uintptr_t copy = checkedOffset(base, cache.page_copy_off);
    if (!anchor || !alloc || !copy) return false;
    PageMatch matched{};
    if (!detail::matchPageAnchor(image, anchor, loc.session_state_cookie_offset,
                                 loc.cookie_renderer_state_offset, matched)) return false;
    if (matched.allocate != alloc || matched.copy != copy
            || static_cast<uint32_t>(matched.allocator) != cache.page_allocator
            || matched.allocation_tag != cache.page_allocation_tag
            || matched.state_cookie != cache.page_state_cookie) return false;
    out = matched;
    return true;
}

// Optional extension of a verified session layout. Never scan for a substitute on unverified majors.
inline PageCapability resolvePage(const devtools::Image& image, uintptr_t base, std::string_view id,
                                  bool stable, const devtools::Located& loc, bool enabled,
                                  int major = 0, const LocatorCache* cached = nullptr,
                                  LocatorCache* updated = nullptr, bool* cacheHit = nullptr) {
    if (cacheHit) *cacheHit = false;
    if (!enabled) return {"disabled"};
    if (!stable) return {"non_stable"};
    if (const char* error = checkAbi(image, base)) return {error};
    const auto* build = findBuild(id);
    if (build) {
        if (!build->page.allocate.offset) return {};
        const auto& p = build->page;
        if (!validPageLayout(p, loc)) return {"layout_mismatch"};
        const auto allocate = match(image, base, p.allocate);
        const auto copy = match(image, base, p.copy);
        if (!allocate || !copy || !match(image, base, p.cookie) || !match(image, base, p.allocation_site)
                || !match(image, base, p.copy_site) || !match(image, base, p.copy_entry))
            return {"signature_mismatch"};
        return {nullptr, allocate, copy, p.allocation_tag, p.enabled_key, p.allocator};
    }

    const auto* policy = findMajor(major);
    if (!policy || policy->page_enabled_key.empty()) return {};
    PageMatch matched{};
    if (cached && verifyCachedPage(image, base, *cached, loc, matched)) {
        if (cacheHit) *cacheHit = true;
    } else {
        matched = detail::locatePage(image, loc.session_state_cookie_offset, loc.cookie_renderer_state_offset);
    }
    if (!matched.allocate || !matched.copy) return {"signature_mismatch"};
    PageRestore check{};
    check.state_cookie = matched.state_cookie;
    check.cookie_renderer_state = matched.cookie_renderer_state;
    check.allocator = matched.allocator;
    check.allocation_tag = matched.allocation_tag;
    check.enabled_key = policy->page_enabled_key;
    if (!validPageLayout(check, loc)) return {"layout_mismatch"};
    if (updated && matched.copy_site + 4 >= base && matched.allocate >= base && matched.copy >= base) {
        updated->page_anchor_off = (matched.copy_site + 4) - base;
        updated->page_allocate_off = matched.allocate - base;
        updated->page_copy_off = matched.copy - base;
        updated->page_allocation_tag = matched.allocation_tag;
        updated->page_allocator = static_cast<uint32_t>(matched.allocator);
        updated->page_state_cookie = matched.state_cookie;
        updated->flags |= LocatorCache::kHasPage;
    }
    return {nullptr, matched.allocate, matched.copy, matched.allocation_tag, policy->page_enabled_key, matched.allocator};
}

}  // namespace chromix::verified
