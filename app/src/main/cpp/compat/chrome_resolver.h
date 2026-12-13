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
    const char* skipped = nullptr;
    uintptr_t restore = 0, download = 0, release = 0;
};

inline Targets resolve(const devtools::Image& image, uintptr_t base, std::string_view id,
                       bool stable, bool hookAvailable) {
    if (!stable) return {"non_stable"};
    if (!hookAvailable) return {"hook_unavailable"};
    if (const char* error = checkAbi(image, base)) return {error};
    const auto* build = findBuild(id);
    if (!build) return {"unverified_build"};
    Targets targets;
    targets.restore = match(image, base, build->restore);
    const auto download = match(image, base, build->download);
    const auto release = match(image, base, build->release);
    if (download && release) {
        targets.download = download;
        targets.release = release;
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

}  // namespace chromix::verified
