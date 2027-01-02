// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <array>
#include <cstdint>
#include <cstring>
#include <elf.h>
#include <limits>
#include <string>
#include <string_view>

namespace chromix::devtools {

inline uintptr_t addSigned(uintptr_t p, int64_t d) {
    if (d >= 0) return static_cast<uint64_t>(d) <= UINTPTR_MAX - p ? p + static_cast<uintptr_t>(d) : 0;
    const uint64_t n = static_cast<uint64_t>(-(d + 1)) + 1;
    return n <= p ? p - static_cast<uintptr_t>(n) : 0;
}

inline int64_t signExtend(uint32_t value, unsigned bits) {
    return (value & (uint32_t(1) << (bits - 1)))
               ? static_cast<int64_t>(value) - (int64_t(1) << bits)
               : static_cast<int64_t>(value);
}

struct Region {
    uintptr_t begin = 0;
    uintptr_t end = 0;
    uint32_t flags = 0;
};

struct Function {
    uintptr_t start = 0;
    uint32_t size = 0;
};

struct Located {
    uintptr_t devtools_manager_get_instance = 0;
    uintptr_t delegate_vtable = 0;
    uintptr_t client_attached = 0;
    uintptr_t allow_inspecting_target = 0;
    uintptr_t attach_internal = 0;
    uintptr_t attach_to_agent = 0;
    uintptr_t attach_client = 0;
    uintptr_t attach_child_session = 0;
    uintptr_t handle_command_internal = 0;
    uintptr_t handle_command = 0;
    uintptr_t get_devtools_observers = 0;
    uintptr_t add_observer = 0;
    uintptr_t remove_observer = 0;
    uintptr_t rfh_vtable = 0;
    uintptr_t rfh_attach_session = 0;
    uintptr_t rfh_get_title = 0;
    uint32_t rfh_vtable_slots = 0;
    uint32_t attach_session_offset = 0;
    uint32_t get_title_offset = 0;
    uint32_t get_type_offset = 0;
    uint32_t root_session_offset = 0;
    uint32_t session_id_offset = 0;
    uint32_t session_state_cookie_offset = 0;
    uint32_t script_entry_stride = 0;
    uint32_t script_entry_id_offset = 0x00;
    uint32_t script_entry_source_offset = 0x18;
    uint32_t script_entry_is_set_offset = 0x50;
    uint32_t cookie_renderer_state_offset = 0x08;
    uint32_t observer_force_slot_offset = 0;
    uint32_t observer_attached_slot_offset = 0;
};

enum class LocateStatus {
    Found,
    InvalidImage,
    ManagerMissing,
    DelegateVtableMissing,
    AttachInternalMissing,
    AttachCallersMissing,
    SessionOffsetsMissing,
    CookieOffsetMissing,
    HandleCommandMissing,
    ObserversMissing,
    RfhVtableMissing,
    BuildTargetInfoMissing,
};

inline const char* statusName(LocateStatus status) {
    switch (status) {
        case LocateStatus::Found: return "found";
        case LocateStatus::InvalidImage: return "invalid_image";
        case LocateStatus::ManagerMissing: return "manager_missing";
        case LocateStatus::DelegateVtableMissing: return "delegate_vtable_missing";
        case LocateStatus::AttachInternalMissing: return "attach_internal_missing";
        case LocateStatus::AttachCallersMissing: return "attach_callers_missing";
        case LocateStatus::SessionOffsetsMissing: return "session_offsets_missing";
        case LocateStatus::CookieOffsetMissing: return "cookie_offset_missing";
        case LocateStatus::HandleCommandMissing: return "handle_command_missing";
        case LocateStatus::ObserversMissing: return "observers_missing";
        case LocateStatus::RfhVtableMissing: return "rfh_vtable_missing";
        case LocateStatus::BuildTargetInfoMissing: return "build_target_info_missing";
    }
    return "unknown";
}

inline std::string extractBuildId(uintptr_t base, const Elf64_Phdr* phdr, size_t phnum) {
    for (size_t i = 0; i < phnum; ++i) {
        if (phdr[i].p_type != PT_NOTE) continue;
        const auto& note = phdr[i];
        if (note.p_vaddr > UINTPTR_MAX - base || note.p_memsz > UINTPTR_MAX - base - note.p_vaddr) continue;
        bool readable = false;
        for (size_t j = 0; j < phnum; ++j) {
            const auto& load = phdr[j];
            if (load.p_type != PT_LOAD || !(load.p_flags & PF_R) || note.p_vaddr < load.p_vaddr) continue;
            const auto offset = note.p_vaddr - load.p_vaddr;
            if (offset <= load.p_memsz && note.p_memsz <= load.p_memsz - offset) { readable = true; break; }
        }
        if (!readable) continue;
        const auto* p = reinterpret_cast<const uint8_t*>(base + note.p_vaddr);
        size_t remaining = note.p_memsz;
        while (remaining >= 12) {
            uint32_t namesz = 0, descsz = 0, type = 0;
            std::memcpy(&namesz, p, 4);
            std::memcpy(&descsz, p + 4, 4);
            std::memcpy(&type, p + 8, 4);
            const size_t name_off = 12;
            const size_t desc_off = name_off + ((size_t(namesz) + 3) & ~size_t(3));
            const size_t next_off = desc_off + ((size_t(descsz) + 3) & ~size_t(3));
            if (next_off > remaining) break;
            remaining -= next_off;
            if (type == NT_GNU_BUILD_ID && namesz == 4 && std::memcmp(p + name_off, "GNU\0", 4) == 0 && descsz <= 64) {
                static constexpr char hex[] = "0123456789abcdef";
                std::string out;
                out.reserve(descsz * 2);
                for (uint32_t j = 0; j < descsz; ++j) {
                    const uint8_t b = p[desc_off + j];
                    out.push_back(hex[b >> 4]);
                    out.push_back(hex[b & 0xf]);
                }
                return out;
            }
            p += next_off;
        }
    }
    return {};
}

// Allocation-free view of mapped arm64 ELF segments + .eh_frame_hdr.
// Never uses hardcoded Chrome version offsets or unmapped section headers.
class Image {
    std::array<Region, 16> loads_{};
    size_t loads_count_ = 0;
    uintptr_t eh_ = 0;
    uintptr_t entries_ = 0;
    uintptr_t first_function_ = 0;
    uintptr_t dynamic_ = 0;
    size_t dynamic_size_ = 0;
    uint32_t count_ = 0;
    bool valid_ = false;

public:
    uintptr_t bias = 0;

    bool init(uintptr_t base, const Elf64_Phdr* phdr, size_t count) {
        *this = Image{};
        bias = base;
        if (!phdr || !count || count > 128 || (base & 4095u)) return false;
        size_t eh_count = 0;
        uint64_t eh_size = 0;
        uint64_t total = 0;
        for (size_t i = 0; i < count; ++i) {
            const auto& p = phdr[i];
            if (p.p_vaddr > UINTPTR_MAX - base || p.p_memsz > UINTPTR_MAX - base - p.p_vaddr) return false;
            if (p.p_type == PT_DYNAMIC && p.p_memsz >= sizeof(Elf64_Dyn)
                    && p.p_memsz <= std::numeric_limits<size_t>::max()) {
                dynamic_ = base + p.p_vaddr;
                dynamic_size_ = static_cast<size_t>(p.p_memsz);
            }
            if (p.p_type == PT_GNU_EH_FRAME) {
                eh_ = base + p.p_vaddr;
                eh_size = p.p_memsz;
                ++eh_count;
            }
            if (p.p_type != PT_LOAD) continue;
            if (loads_count_ == loads_.size() || p.p_filesz > p.p_memsz || p.p_memsz > 1024ull * 1024 * 1024)
                return false;
            total += p.p_memsz;
            if (total > 1024ull * 1024 * 1024) return false;
            Region next{base + p.p_vaddr, base + p.p_vaddr + p.p_memsz, p.p_flags};
            for (size_t j = 0; j < loads_count_; ++j) {
                if (next.begin < loads_[j].end && loads_[j].begin < next.end) return false;
            }
            loads_[loads_count_++] = next;
        }
        if (eh_count != 1 || eh_size < 12 || !contains(eh_, eh_size) || word(eh_) != 0x3b031b01u) return false;
        count_ = word(eh_ + 8);
        entries_ = eh_ + 12;
        if (!count_ || count_ > 2000000 || static_cast<uint64_t>(count_) * 8 > eh_size - 12) return false;
        uintptr_t prev = 0;
        for (uint32_t i = 0; i < count_; ++i) {
            const auto p = functionStart(i);
            if (p <= prev || (p & 3u) || !contains(p, 4, PF_R | PF_X)) return false;
            prev = p;
        }
        first_function_ = functionStart(0);
        if (eh_ >= first_function_) return false;
        valid_ = true;
        return true;
    }

    bool valid() const { return valid_; }

    bool contains(uintptr_t p, size_t n, unsigned flags = PF_R) const {
        if (!p || n > UINTPTR_MAX - p) return false;
        for (size_t i = 0; i < loads_count_; ++i) {
            const auto& s = loads_[i];
            if ((s.flags & flags) == flags && p >= s.begin && p + n <= s.end) return true;
        }
        return false;
    }

    template <class T>
    bool read(uintptr_t p, T& out) const {
        if (!contains(p, sizeof(T))) return false;
        std::memcpy(&out, reinterpret_cast<const void*>(p), sizeof(T));
        return true;
    }

    uint32_t word(uintptr_t p) const { uint32_t w = 0; read(p, w); return w; }
    int32_t delta(uintptr_t p) const { int32_t w = 0; read(p, w); return w; }

    uintptr_t entry(uintptr_t table, uint32_t slot) const {
        const uintptr_t addr = table + static_cast<uint64_t>(slot) * 4;
        return contains(addr, 4) ? addSigned(table, delta(addr)) : 0;
    }

    /** Resolves an exported STT_FUNC symbol via mapped PT_DYNAMIC tables (no section headers). */
    uintptr_t findDynamicSymbol(std::string_view name) const {
        if (!valid_ || name.empty() || !dynamic_ || dynamic_size_ < sizeof(Elf64_Dyn)
                || !contains(dynamic_, dynamic_size_)) {
            return 0;
        }
        uintptr_t strtab = 0, symtab = 0, gnu_hash = 0, sysv_hash = 0;
        size_t strsz = 0, syment = sizeof(Elf64_Sym);
        for (size_t off = 0; off + sizeof(Elf64_Dyn) <= dynamic_size_; off += sizeof(Elf64_Dyn)) {
            Elf64_Dyn d{};
            if (!read(dynamic_ + off, d) || d.d_tag == DT_NULL) break;
            switch (d.d_tag) {
                case DT_STRTAB: strtab = static_cast<uintptr_t>(d.d_un.d_ptr); break;
                case DT_SYMTAB: symtab = static_cast<uintptr_t>(d.d_un.d_ptr); break;
                case DT_STRSZ: strsz = static_cast<size_t>(d.d_un.d_val); break;
                case DT_SYMENT: syment = static_cast<size_t>(d.d_un.d_val); break;
                case DT_GNU_HASH: gnu_hash = static_cast<uintptr_t>(d.d_un.d_ptr); break;
                case DT_HASH: sysv_hash = static_cast<uintptr_t>(d.d_un.d_ptr); break;
                default: break;
            }
        }
        auto norm = [&](uintptr_t p) -> uintptr_t {
            if (!p) return 0;
            if (p <= UINTPTR_MAX - bias && contains(bias + p, 4)) return bias + p;
            return contains(p, 4) ? p : 0;
        };
        strtab = norm(strtab);
        symtab = norm(symtab);
        gnu_hash = norm(gnu_hash);
        sysv_hash = norm(sysv_hash);
        if (!strtab || !symtab || !strsz || syment != sizeof(Elf64_Sym) || !contains(strtab, strsz)) return 0;

        auto checkSym = [&](uint32_t idx) -> uintptr_t {
            const uint64_t sym_off = static_cast<uint64_t>(idx) * sizeof(Elf64_Sym);
            if (sym_off > UINTPTR_MAX - symtab) return 0;
            Elf64_Sym sym{};
            if (!read(symtab + static_cast<uintptr_t>(sym_off), sym)) return 0;
            if (sym.st_shndx == SHN_UNDEF || !sym.st_value || ELF64_ST_TYPE(sym.st_info) != STT_FUNC) return 0;
            if (name.size() >= strsz || sym.st_name > strsz - name.size() - 1) return 0;
            const uintptr_t name_addr = strtab + sym.st_name;
            if (!contains(name_addr, name.size() + 1)) return 0;
            const auto* s = reinterpret_cast<const char*>(name_addr);
            if (std::memcmp(s, name.data(), name.size()) != 0 || s[name.size()] != '\0') return 0;
            if (sym.st_value > UINTPTR_MAX - bias) return 0;
            const uintptr_t addr = bias + static_cast<uintptr_t>(sym.st_value);
            return contains(addr, 4, PF_R | PF_X) ? addr : 0;
        };

        if (gnu_hash && contains(gnu_hash, 16)) {
            uint32_t hdr[4]{};
            if (read(gnu_hash, hdr)) {
                const uint32_t nbuckets = hdr[0], symoffset = hdr[1], bloom_size = hdr[2];
                if (nbuckets > 0 && nbuckets < 1000000 && bloom_size > 0 && bloom_size < 1000000) {
                    const uint64_t bloom_bytes = static_cast<uint64_t>(bloom_size) * sizeof(uint64_t);
                    const uint64_t bucket_bytes = static_cast<uint64_t>(nbuckets) * sizeof(uint32_t);
                    if (16u + bloom_bytes <= UINTPTR_MAX - gnu_hash) {
                        const uintptr_t buckets = gnu_hash + 16u + static_cast<uintptr_t>(bloom_bytes);
                        if (bucket_bytes <= UINTPTR_MAX - buckets
                                && contains(buckets, static_cast<size_t>(bucket_bytes))) {
                            const uintptr_t chains = buckets + static_cast<uintptr_t>(bucket_bytes);
                            uint32_t h = 5381;
                            for (unsigned char c : name) h = (h << 5) + h + c;
                            uint32_t idx = 0;
                            if (read(buckets + static_cast<uintptr_t>(h % nbuckets) * 4u, idx)
                                    && idx >= symoffset) {
                                for (uint32_t step = 0; step < 1024; ++step, ++idx) {
                                    const uint64_t chain_off = static_cast<uint64_t>(idx - symoffset) * 4u;
                                    if (chain_off > UINTPTR_MAX - chains) break;
                                    uint32_t chain = 0;
                                    if (!read(chains + static_cast<uintptr_t>(chain_off), chain)) break;
                                    if ((chain | 1u) == (h | 1u)) {
                                        if (const uintptr_t res = checkSym(idx)) return res;
                                    }
                                    if (chain & 1u) break;
                                }
                            }
                        }
                    }
                }
            }
        }

        if (sysv_hash && contains(sysv_hash, 8)) {
            uint32_t hdr[2]{};
            if (read(sysv_hash, hdr)) {
                const uint32_t nbuckets = hdr[0], nchains = hdr[1];
                if (nbuckets > 0 && nbuckets < 1000000 && nchains > 0 && nchains < 2000000) {
                    const uint64_t bucket_bytes = static_cast<uint64_t>(nbuckets) * 4u;
                    const uintptr_t buckets = sysv_hash + 8u;
                    if (bucket_bytes <= UINTPTR_MAX - buckets
                            && contains(buckets, static_cast<size_t>(bucket_bytes))) {
                        const uintptr_t chains = buckets + static_cast<uintptr_t>(bucket_bytes);
                        if (static_cast<uint64_t>(nchains) * 4u <= UINTPTR_MAX - chains
                                && contains(chains, static_cast<size_t>(nchains) * 4u)) {
                            uint32_t h = 0;
                            for (unsigned char c : name) {
                                h = (h << 4) + c;
                                const uint32_t g = h & 0xf0000000u;
                                if (g) h ^= g >> 24;
                                h &= ~g;
                            }
                            uint32_t idx = 0;
                            if (read(buckets + static_cast<uintptr_t>(h % nbuckets) * 4u, idx)) {
                                for (uint32_t step = 0; idx && idx < nchains && step < 1024; ++step) {
                                    if (const uintptr_t res = checkSym(idx)) return res;
                                    if (!read(chains + static_cast<uintptr_t>(idx) * 4u, idx)) break;
                                }
                            }
                        }
                    }
                }
            }
        }
        return 0;
    }

    uintptr_t functionStart(uint32_t i) const {
        return i < count_ ? addSigned(eh_, delta(entries_ + static_cast<uint64_t>(i) * 8)) : 0;
    }

    // Only a prefilter. The caller must verify the FDE and executable range with function().
    template <class F>
    void visitFunctionSpans(uint32_t bytes, F visit) const {
        visitFunctionSpansIf([bytes](uintptr_t size) { return size == bytes; }, visit);
    }

    template <class Accept, class F>
    void visitFunctionSpansIf(Accept accept, F visit) const {
        if (!valid_) return;
        uintptr_t start = first_function_;
        for (uint32_t i = 1; i < count_; ++i) {
            const uintptr_t next = functionStart(i);
            if (accept(next - start) && !visit(start)) return;
            start = next;
        }
        // The final entry has no successor to bound its size.
        Function last{};
        if (function(start, last, true) && accept(last.size)) visit(start);
    }

    bool function(uintptr_t p, Function& out, bool exact = false) const {
        if (!valid_ || p < first_function_) return false;
        uint32_t lo = 0, hi = count_;
        while (lo < hi) {
            const auto mid = lo + (hi - lo) / 2;
            if (functionStart(mid) <= p) lo = mid + 1;
            else hi = mid;
        }
        if (!lo) return false;
        const auto start = functionStart(lo - 1);
        const auto fde = addSigned(eh_, delta(entries_ + static_cast<uint64_t>(lo - 1) * 8 + 4));
        if (!contains(fde, 16)) return false;
        const auto length = word(fde);
        if (length < 12 || length > 65536 || !contains(fde, static_cast<uint64_t>(length) + 4)) return false;
        const auto size = word(fde + 12);
        if (addSigned(fde + 8, delta(fde + 8)) != start || !size || (size & 3u)
                || !contains(start, size, PF_R | PF_X) || p - start >= size || (exact && start != p)) {
            return false;
        }
        out = {start, size};
        return true;
    }

    template <class F>
    void rodataRegions(F visit) const {
        for (size_t i = 0; i < loads_count_; ++i) {
            const auto& s = loads_[i];
            if (!(s.flags & PF_R) || (s.flags & PF_W) || s.begin >= eh_) continue;
            visit(s.begin, s.end < eh_ ? s.end : eh_);
        }
    }

    template <class F>
    void codeRegions(F visit) const {
        for (size_t i = 0; i < loads_count_; ++i) {
            const auto& s = loads_[i];
            if ((s.flags & (PF_R | PF_X)) != (PF_R | PF_X) || s.end <= first_function_) continue;
            visit(s.begin < first_function_ ? first_function_ : s.begin, s.end);
        }
    }

    // Finds N unique NUL-delimited strings in a single rodata sweep before .eh_frame_hdr.
    template <size_t N>
    void findUniqueStrings(const std::array<std::string_view, N>& texts,
                           std::array<uintptr_t, N>& out) const {
        out.fill(0);
        std::array<size_t, N> hits{};
        rodataRegions([&](uintptr_t begin, uintptr_t end) {
            const auto* bytes = reinterpret_cast<const char*>(begin);
            const size_t len = end - begin;
            for (size_t i = 0; i < N; ++i) {
                if (hits[i] > 1 || len < texts[i].size() + 2) continue;
                const auto text = texts[i];
                size_t pos = 1;
                while (pos + text.size() < len) {
                    const void* match = std::memchr(bytes + pos, text[0], len - pos - text.size());
                    if (!match) break;
                    const size_t idx = static_cast<size_t>(static_cast<const char*>(match) - bytes);
                    if (bytes[idx - 1] == '\0' && bytes[idx + text.size()] == '\0'
                            && std::memcmp(bytes + idx, text.data(), text.size()) == 0) {
                        out[i] = begin + idx;
                        if (++hits[i] > 1) {
                            out[i] = 0;
                            break;
                        }
                    }
                    pos = idx + 1;
                }
            }
        });
        for (size_t i = 0; i < N; ++i) {
            if (hits[i] != 1) out[i] = 0;
        }
    }

    // Finds a unique NUL-delimited string in rodata before .eh_frame_hdr.
    uintptr_t findUniqueString(std::string_view text) const {
        std::array<uintptr_t, 1> out{};
        findUniqueStrings<1>({text}, out);
        return out[0];
    }

    static bool decodeAdrp(uintptr_t pc, uint32_t w, unsigned& rd, uintptr_t& page) {
        if ((w & 0x9f000000u) != 0x90000000u) return false;
        const uint32_t imm = ((w >> 29) & 3u) | (((w >> 5) & 0x7ffffu) << 2);
        rd = w & 31u;
        page = addSigned(pc & ~uintptr_t(4095), signExtend(imm, 21) << 12);
        return page != 0;
    }

    static bool decodeAddImm12(uint32_t w, unsigned rn, unsigned& rd, uint32_t& imm12) {
        if ((w & 0xffc003e0u) != (0x91000000u | (rn << 5))) return false;
        rd = w & 31u;
        imm12 = (w >> 10) & 0xfffu;
        return true;
    }

    static uintptr_t decodeBranchTarget(uintptr_t pc, uint32_t w, bool* is_bl = nullptr) {
        if ((w & 0x7c000000u) != 0x14000000u) return 0;
        if (is_bl) *is_bl = (w & 0x80000000u) != 0;
        return addSigned(pc, signExtend(w & 0x03ffffffu, 26) << 2);
    }

    // Finds all ADRP+ADD references for up to N targets in a single code sweep.
    // Only stops scanning the ADRP window when `rd` itself is overwritten so hoisted shared-page ADRP
    // sequences (`adrp x8, page; add x0, x8, #off1; add x1, x8, #off2`) match every consumer.
    template <size_t N, class F>
    void findAdrpAddRefsBatch(const std::array<uintptr_t, N>& target_vas, F visit) const {
        std::array<uintptr_t, N> pages{};
        std::array<uint32_t, N> offs{};
        for (size_t i = 0; i < N; ++i) {
            pages[i] = target_vas[i] & ~uintptr_t(4095);
            offs[i] = static_cast<uint32_t>(target_vas[i] & 4095u);
        }
        codeRegions([&](uintptr_t begin, uintptr_t end) {
            begin = (begin + 3u) & ~uintptr_t(3);
            for (uintptr_t pc = begin; pc + 8 <= end; pc += 4) {
                unsigned rd = 0;
                uintptr_t page = 0;
                if (!decodeAdrp(pc, word(pc), rd, page)) continue;
                uint32_t page_mask = 0;
                for (size_t i = 0; i < N; ++i) {
                    if (target_vas[i] && pages[i] == page) page_mask |= (uint32_t(1) << i);
                }
                if (!page_mask) continue;
                for (uintptr_t off = 4; off <= 32 && pc + off + 4 <= end; off += 4) {
                    const uint32_t w = word(pc + off);
                    unsigned dst = 0;
                    uint32_t imm = 0;
                    if (decodeAddImm12(w, rd, dst, imm)) {
                        for (size_t i = 0; i < N; ++i) {
                            if ((page_mask & (uint32_t(1) << i)) && imm == offs[i]) {
                                visit(i, pc);
                            }
                        }
                        if (dst == rd) break;
                    } else {
                        unsigned next_rd = 0;
                        uintptr_t next_page = 0;
                        if (decodeAdrp(pc + off, w, next_rd, next_page) && next_rd == rd) break;
                    }
                }
            }
        });
    }

    // Finds all ADRP+ADD references to target_va inside code regions.
    template <class F>
    void findAdrpAddRefs(uintptr_t target_va, F visit) const {
        findAdrpAddRefsBatch<1>({target_va}, [&](size_t, uintptr_t pc) { visit(pc); });
    }

    // Finds all direct BL/B calls targeting target_fn.
    template <class F>
    void findDirectCallers(uintptr_t target_fn, F visit) const {
        codeRegions([&](uintptr_t begin, uintptr_t end) {
            begin = (begin + 3u) & ~uintptr_t(3);
            for (uintptr_t pc = begin; pc + 4 <= end; pc += 4) {
                bool is_bl = false;
                if (decodeBranchTarget(pc, word(pc), &is_bl) == target_fn) {
                    visit(pc, is_bl);
                }
            }
        });
    }

    bool callsFunction(const Function& fn, uintptr_t target_fn) const {
        for (uint32_t off = 0; off + 4 <= fn.size; off += 4) {
            if (decodeBranchTarget(fn.start + off, word(fn.start + off)) == target_fn) return true;
        }
        return false;
    }

    // Decodes a relative vtable call pattern: ldrsw xR, [xBase, #slot_off]; add ..., xBase, xR; blr ...
    // Returns true if found at pc..pc+12.
    bool matchRelVcallAt(uintptr_t pc, uint32_t& slot_off) const {
        const uint32_t w0 = word(pc);
        const uint32_t w1 = word(pc + 4);
        // ldrsw xRt, [xRn, #imm12*4]: 0xb9800000
        if ((w0 & 0xffc00000u) != 0xb9800000u) return false;
        const unsigned base = (w0 >> 5) & 31u;
        const unsigned delta_reg = w0 & 31u;
        const uint32_t imm = ((w0 >> 10) & 0xfffu) * 4u;
        // add xDest, xBase, xDelta (shifted register LSL #0): 0x8b000000
        const uint32_t expected_add1 = 0x8b000000u | (delta_reg << 16) | (base << 5);
        const uint32_t expected_add2 = 0x8b000000u | (base << 16) | (delta_reg << 5);
        if ((w1 & 0xffffffe0u) != expected_add1 && (w1 & 0xffffffe0u) != expected_add2) return false;
        const unsigned dest = w1 & 31u;
        // Look ahead up to 2 instructions (an argument setup like sub x8, x29, #off may sit between add and blr).
        for (uint32_t skip = 8; skip <= 16; skip += 4) {
            const uint32_t w_br = word(pc + skip);
            if (w_br == (0xd63f0000u | (dest << 5)) || w_br == (0xd61f0000u | (dest << 5))) {
                slot_off = imm;
                return true;
            }
        }
        return false;
    }

    // Match the session_id_ argument of AttachDevToolsSession, not just an
    // address calculation. The preceding Mojo arguments can exhaust x0..x7.
    bool hasSessionArgument(const Function& fn, uint32_t field) const {
        if (fn.size > 0x4000 || !contains(fn.start, fn.size, PF_R | PF_X)) return false;
        unsigned matches = 0;
        for (uint32_t off = 0; off + 20 <= fn.size; off += 4) {
            const auto pc = fn.start + off;
            unsigned reg;
            uint32_t imm;
            if (!decodeAddImm12(word(pc), 19, reg, imm) || imm != field) continue;
            uintptr_t call;
            if (reg == 7 && word(pc + 4) == 0x1a9f07e8u     // cset w8, ne
                    && word(pc + 8) == 0xaa1403e0u            // mov x0, x20
                    && word(pc + 12) == 0x390003e8u) {        // strb w8, [sp]
                call = pc + 16;
            } else if (reg == 8 && off >= 12 && off + 32 <= fn.size
                    && word(pc - 12) == 0x12000007u           // and w7, w0, #1
                    && word(pc - 8) == 0xaa1403e0u
                    && word(pc - 4) == 0xf100011fu            // cmp x8, #0
                    && word(pc + 4) == 0xaa1603e3u            // mov x3, x22
                    && word(pc + 8) == 0x1a9f07e9u            // cset w9, ne
                    && word(pc + 12) == 0xaa1503e4u
                    && word(pc + 16) == 0xaa1703e5u
                    && word(pc + 20) == 0x390023e9u           // strb w9, [sp, #8]
                    && word(pc + 24) == 0xf90003e8u) {        // str x8, [sp]
                call = pc + 28;
            } else continue;
            bool link = false;
            const auto dst = decodeBranchTarget(call, word(call), &link);
            Function target{};
            if (!link || !function(dst, target, true) || word(dst) != 0xd503233fu) return false;
            // Confirm that the callee reads both incoming stack slots via fp.
            if (reg == 8 && (target.size < 0x3c || word(dst + 4) != 0xd10483ffu
                    || word(dst + 0x20) != 0x910303fdu         // fp = sp + 0xc0
                    || word(dst + 0x34) != 0x3941a3bbu         // ldrb w27, [fp, #0x68]
                    || word(dst + 0x38) != 0xf94033b5u)) return false;
            if (++matches > 1) return false;
        }
        return matches == 1;
    }

    LocateStatus locate(Located& out) const {
        out = Located{};
        if (!valid_) return LocateStatus::InvalidImage;

        // Pass 1 (single .rodata sweep): locate all 4 independent unique anchor strings together.
        std::array<uintptr_t, 4> anchor_strs{};
        findUniqueStrings<4>(
                {"DevToolsManager",
                 "Script not found",
                 "Inspected target navigated or closed",
                 "DevToolsSession::HandleCommand in Browser"},
                anchor_strs);
        if (!anchor_strs[0]) return LocateStatus::ManagerMissing;
        if (!anchor_strs[1]) return LocateStatus::CookieOffsetMissing;
        if (!anchor_strs[2]) return LocateStatus::SessionOffsetsMissing;
        if (!anchor_strs[3]) return LocateStatus::HandleCommandMissing;

        // Pass 2 (single .text sweep): locate ADRP+ADD references for all 4 anchor strings together.
        Function manager_fn{};
        size_t manager_hits = 0;
        size_t remove_hits = 0;
        Function attach_to_agent{};
        size_t ata_hits = 0;
        Function hc_internal{};
        size_t hci_hits = 0;
        findAdrpAddRefsBatch<4>(anchor_strs, [&](size_t idx, uintptr_t pc) {
            Function fn{};
            if (!function(pc, fn)) return;
            if (idx == 0) {
                if (manager_hits == 0 || fn.start != manager_fn.start) {
                    manager_fn = fn;
                    ++manager_hits;
                }
            } else if (idx == 1) {
                if (fn.size > 512) return;
                uint32_t cookie_off = 0, stride = 0;
                for (uint32_t off = 0; off + 12 <= fn.size; off += 4) {
                    const uint32_t w0 = word(fn.start + off);
                    const uint32_t w1 = word(fn.start + off + 4);
                    const uint32_t w2 = word(fn.start + off + 8);
                    // After `bl session()`, look for `ldr xA, [x0, #off]` followed within 2 insns by `ldr xB, [xA]`.
                    if (!cookie_off && (w0 & 0xffc003e0u) == 0xf9400000u) {
                        const unsigned a = w0 & 31u;
                        const uint32_t cand_off = ((w0 >> 10) & 0xfffu) * 8u;
                        if (cand_off >= 0x80 && cand_off <= 0x200) {
                            if ((w1 & 0xffffffe0u) == (0xf9400000u | (a << 5))
                                    || (w2 & 0xffffffe0u) == (0xf9400000u | (a << 5))) {
                                cookie_off = cand_off;
                            }
                        }
                    }
                    // mov wR, #imm (0x52800000) where imm is 0x40..0x80 (ScriptToEvaluateOnNewDocument map stride)
                    if (!stride && (w0 & 0xffe00000u) == 0x52800000u) {
                        const uint32_t imm = (w0 >> 5) & 0xffffu;
                        if (imm >= 0x40 && imm <= 0x80 && (imm & 7u) == 0) stride = imm;
                    }
                }
                if (cookie_off && stride) {
                    out.session_state_cookie_offset = cookie_off;
                    out.script_entry_stride = stride;
                    ++remove_hits;
                }
            } else if (idx == 2) {
                if (fn.size > 1500 && (ata_hits == 0 || fn.start != attach_to_agent.start)) {
                    attach_to_agent = fn;
                    ++ata_hits;
                }
            } else if (idx == 3) {
                if (hci_hits == 0 || fn.start != hc_internal.start) {
                    hc_internal = fn;
                    ++hci_hits;
                }
            }
        });
        if (manager_hits != 1) return LocateStatus::ManagerMissing;
        if (remove_hits != 1) return LocateStatus::CookieOffsetMissing;
        if (ata_hits != 1) return LocateStatus::SessionOffsetsMissing;
        if (hci_hits != 1) return LocateStatus::HandleCommandMissing;
        out.devtools_manager_get_instance = manager_fn.start;
        out.handle_command_internal = hc_internal.start;

        // 2. Inside DevToolsManager::GetInstance(), locate CreateDevToolsManagerDelegate()
        //    (the BL right before `str x0, [xR, #0x8]`), then follow its ctor BL to get
        //    DevToolsManagerDelegateAndroid's relative vtable.
        uintptr_t create_delegate = 0;
        for (uint32_t off = 0; off + 8 <= manager_fn.size; off += 4) {
            bool is_bl = false;
            const uintptr_t dst = decodeBranchTarget(manager_fn.start + off, word(manager_fn.start + off), &is_bl);
            if (!is_bl || !dst) continue;
            const uint32_t next = word(manager_fn.start + off + 4);
            // str x0, [xRn, #8]: 0xf9000400 with Rt=0, imm12=1 (8 bytes)
            if ((next & 0xfffffc1fu) == 0xf9000400u) {
                create_delegate = dst;
                break;
            }
        }
        Function create_fn{};
        if (!create_delegate || !function(create_delegate, create_fn, true) || create_fn.size > 256)
            return LocateStatus::DelegateVtableMissing;

        // Second BL in CreateDevToolsManagerDelegate is DevToolsManagerDelegateAndroid::ctor.
        uintptr_t delegate_ctor = 0;
        size_t bl_seen = 0;
        for (uint32_t off = 0; off + 4 <= create_fn.size; off += 4) {
            bool is_bl = false;
            const uintptr_t dst = decodeBranchTarget(create_fn.start + off, word(create_fn.start + off), &is_bl);
            if (is_bl && dst) {
                ++bl_seen;
                if (bl_seen == 2) { delegate_ctor = dst; break; }
            }
        }
        Function ctor_fn{};
        if (!delegate_ctor || !function(delegate_ctor, ctor_fn, true) || ctor_fn.size > 128)
            return LocateStatus::DelegateVtableMissing;

        uintptr_t delegate_vt = 0;
        for (uint32_t off = 0; off + 8 <= ctor_fn.size; off += 4) {
            unsigned rd = 0;
            uintptr_t page = 0;
            if (!decodeAdrp(ctor_fn.start + off, word(ctor_fn.start + off), rd, page)) continue;
            unsigned dst = 0;
            uint32_t imm = 0;
            if (decodeAddImm12(word(ctor_fn.start + off + 4), rd, dst, imm)) {
                const uintptr_t cand = page + imm;
                if (contains(cand, 24 * 4) && word(cand - 8) == 0 && word(cand - 4) == 0) {
                    delegate_vt = cand;
                    break;
                }
            }
        }
        if (!delegate_vt) return LocateStatus::DelegateVtableMissing;
        out.delegate_vtable = delegate_vt;

        // Pass 3 (single .text sweep): find callers of delegate slots 14..22 (for AttachInternal)
        // AND callers of HandleCommandInternal (for HandleCommand).
        constexpr uint32_t kSlotFirst = 14, kSlotLast = 22;
        constexpr size_t kSlotCount = kSlotLast - kSlotFirst + 1;
        uintptr_t slot_targets[kSlotCount]{};
        Function slot_caller[kSlotCount]{};
        size_t slot_caller_count[kSlotCount]{};
        for (size_t i = 0; i < kSlotCount; ++i) {
            const uintptr_t t = entry(delegate_vt, kSlotFirst + static_cast<uint32_t>(i));
            Function f{};
            if (t && function(t, f, true)) slot_targets[i] = t;
        }
        Function hc_fn{};
        size_t hc_hits = 0;
        codeRegions([&](uintptr_t begin, uintptr_t end) {
            begin = (begin + 3u) & ~uintptr_t(3);
            for (uintptr_t pc = begin; pc + 4 <= end; pc += 4) {
                bool is_bl = false;
                const uintptr_t dst = decodeBranchTarget(pc, word(pc), &is_bl);
                if (!dst) continue;
                if (dst == out.handle_command_internal && is_bl) {
                    Function fn{};
                    if (function(pc, fn) && fn.size >= 160 && fn.size <= 600
                            && !callsFunction(fn, out.devtools_manager_get_instance)) {
                        // HandleCommand checks `cbz x2` (empty span) near prologue.
                        bool has_cbz_x2 = false;
                        for (uint32_t o = 0; o < 64 && o + 4 <= fn.size; o += 4) {
                            if ((word(fn.start + o) & 0xff00001fu) == 0xb4000002u) { has_cbz_x2 = true; break; }
                        }
                        if (has_cbz_x2 && (hc_hits == 0 || fn.start != hc_fn.start)) {
                            hc_fn = fn;
                            ++hc_hits;
                        }
                    }
                }
                for (size_t i = 0; i < kSlotCount; ++i) {
                    if (slot_targets[i] != dst) continue;
                    Function fn{};
                    if (function(pc, fn) && (slot_caller_count[i] == 0 || fn.start != slot_caller[i].start)) {
                        slot_caller[i] = fn;
                        ++slot_caller_count[i];
                    }
                    break;
                }
            }
        });
        if (hc_hits != 1) return LocateStatus::HandleCommandMissing;
        out.handle_command = hc_fn.start;

        Function attach_internal{};
        size_t attach_internal_hits = 0;
        for (size_t i = 0; i < kSlotCount; ++i) {
            if (!slot_targets[i] || slot_caller_count[i] != 1) continue;
            const Function& caller = slot_caller[i];
            if (!callsFunction(caller, out.devtools_manager_get_instance)) continue;
            uintptr_t allow_fn = 0;
            for (size_t j = 0; j < kSlotCount; ++j) {
                if (j == i || !slot_targets[j]) continue;
                if (callsFunction(caller, slot_targets[j])) {
                    allow_fn = slot_targets[j];
                    break;
                }
            }
            if (!allow_fn) continue;
            uint32_t attach_sess_off = 0;
            for (uint32_t off = 0; off + 20 <= caller.size; off += 4) {
                uint32_t voff = 0;
                if (matchRelVcallAt(caller.start + off, voff)) {
                    for (uint32_t k = 12; k <= 20 && off + k < caller.size; k += 4) {
                        if ((word(caller.start + off + k) & 0xfff8001fu) == 0x36000000u) {
                            attach_sess_off = voff;
                            break;
                        }
                    }
                    if (attach_sess_off) break;
                }
            }
            if (!attach_sess_off) continue;
            attach_internal = caller;
            out.client_attached = slot_targets[i];
            out.allow_inspecting_target = allow_fn;
            out.attach_session_offset = attach_sess_off;
            ++attach_internal_hits;
        }
        if (attach_internal_hits != 1) return LocateStatus::AttachInternalMissing;
        out.attach_internal = attach_internal.start;

        // Locate GetDevtoolsObservers() from NotifyAttached inside AttachInternal
        // (observer slot +0x18) before Pass 4 so we can scan its callers alongside AttachInternal's.
        uintptr_t get_observers = 0;
        for (uint32_t off = 0; off + 24 <= attach_internal.size; off += 4) {
            uint32_t voff = 0;
            if (matchRelVcallAt(attach_internal.start + off, voff) && voff == 0x18) {
                out.observer_attached_slot_offset = voff;
                for (uint32_t back = 4; back <= 256 && off >= back; back += 4) {
                    bool is_bl = false;
                    const uintptr_t cand = decodeBranchTarget(attach_internal.start + off - back,
                                                              word(attach_internal.start + off - back), &is_bl);
                    if (!is_bl || !cand) continue;
                    const uint32_t w_after = word(attach_internal.start + off - back + 4);
                    const uint32_t w_after2 = word(attach_internal.start + off - back + 8);
                    if ((w_after & 0x9f000000u) == 0x90000000u && (w_after2 & 0xffc00000u) == 0xf9400000u) {
                        get_observers = cand;
                        break;
                    }
                }
                break;
            }
        }
        if (!get_observers) return LocateStatus::ObserversMissing;
        out.get_devtools_observers = get_observers;

        // Pass 4 (single .text sweep): find callers of AttachInternal (AttachClient & AttachChildSession)
        // AND callers of GetDevtoolsObservers (AddObserver & RemoveObserver).
        Function attach_client{}, attach_child{};
        size_t small_hits = 0, large_hits = 0;
        size_t add_hits = 0, rem_hits = 0;
        // The shadow Observer implements ten slots. Check the notifications
        // reached from GetDevtoolsObservers in the existing caller pass.
        uint32_t notifications = 0;
        constexpr uint32_t required = (1u << 3) | (1u << 4) | (1u << 5)
                | (1u << 6) | (1u << 8) | (1u << 9);
        codeRegions([&](uintptr_t begin, uintptr_t end) {
            begin = (begin + 3u) & ~uintptr_t(3);
            for (uintptr_t pc = begin; pc + 4 <= end; pc += 4) {
                bool is_bl = false;
                const uintptr_t dst = decodeBranchTarget(pc, word(pc), &is_bl);
                if (dst == out.attach_internal) {
                    Function fn{};
                    if (!function(pc, fn)) continue;
                    if (fn.size <= 512) {
                        if (small_hits == 0 || fn.start != attach_client.start) {
                            attach_client = fn;
                            ++small_hits;
                        }
                    } else {
                        if (large_hits == 0 || fn.start != attach_child.start) {
                            attach_child = fn;
                            ++large_hits;
                        }
                    }
                } else if (dst == get_observers && is_bl) {
                    Function fn{};
                    if (!function(pc, fn)) continue;
                    for (uintptr_t at = pc + 4; at <= pc + 512 && at + 20 <= fn.start + fn.size; at += 4) {
                        uint32_t slot = 0;
                        if (!matchRelVcallAt(at, slot)) continue;
                        if (slot >= 40) notifications |= 1u << 31;
                        else notifications |= 1u << (slot / 4);
                    }
                    if (fn.size < 160 || fn.size > 700) continue;
                    bool calls_slot8 = false;
                    bool has_sub1 = false;
                    for (uint32_t off = 0; off < 96 && off + 16 <= fn.size; off += 4) {
                        uint32_t voff = 0;
                        if (matchRelVcallAt(fn.start + off, voff) && voff == 0x08) calls_slot8 = true;
                        // sub wD, wN, #1: 0x51000400
                        if ((word(fn.start + off) & 0xfffffc00u) == 0x51000400u) has_sub1 = true;
                    }
                    if (!calls_slot8) continue;
                    if (has_sub1) {
                        if (rem_hits == 0 || fn.start != out.remove_observer) {
                            out.remove_observer = fn.start;
                            ++rem_hits;
                        }
                    } else {
                        if (add_hits == 0 || fn.start != out.add_observer) {
                            out.add_observer = fn.start;
                            out.observer_force_slot_offset = 0x08;
                            ++add_hits;
                        }
                    }
                }
            }
        });
        if (small_hits != 1 || large_hits != 1) return LocateStatus::AttachCallersMissing;
        if (add_hits != 1 || rem_hits != 1 || (notifications & ~(1u << 7)) != required)
            return LocateStatus::ObserversMissing;
        out.attach_client = attach_client.start;
        out.attach_child_session = attach_child.start;

        // 5. Extract DevToolsSession::root_session_ offset from AttachChildSession:
        //    `ldr xR, [xP, #off]; ...; cmp xR, #0; csel xDst, xP, xR, eq`
        for (uint32_t off = 0; off + 16 <= attach_child.size; off += 4) {
            const uint32_t w0 = word(attach_child.start + off);
            // ldr xRt, [xRn, #imm12*8]
            if ((w0 & 0xffc00000u) != 0xf9400000u) continue;
            const unsigned rt = w0 & 31u;
            const unsigned rn = (w0 >> 5) & 31u;
            const uint32_t field_off = ((w0 >> 10) & 0xfffu) * 8u;
            if (field_off == 0 || field_off > 0x100) continue;
            for (uint32_t gap = 4; gap <= 12 && off + gap + 4 < attach_child.size; gap += 4) {
                const uint32_t w1 = word(attach_child.start + off + gap);
                const uint32_t w2 = word(attach_child.start + off + gap + 4);
                // cmp xRt, #0  (subs xzr, xRt, #0): 0xf100001f | (rt << 5)
                if (w1 != (0xf100001fu | (rt << 5))) continue;
                // csel xD, xRn, xRt, eq: 0x9a800000 | (rt << 16) | (0 << 12) | (rn << 5)
                // or csel xD, xRt, xRn, ne: 0x9a801000 | (rn << 16) | (rt << 5)
                if ((w2 & 0xffffffe0u) == (0x9a800000u | (rt << 16) | (rn << 5))
                        || (w2 & 0xffffffe0u) == (0x9a801000u | (rn << 16) | (rt << 5))) {
                    out.root_session_offset = field_off;
                    break;
                }
            }
            if (out.root_session_offset) break;
        }
        if (!out.root_session_offset) return LocateStatus::SessionOffsetsMissing;

        // Cross-check session_state_cookie_offset and extract session_id_offset from AttachToAgent.
        out.attach_to_agent = attach_to_agent.start;
        bool cookie_confirmed = false;
        for (uint32_t off = 0; off + 4 <= attach_to_agent.size; off += 4) {
            const uint32_t w = word(attach_to_agent.start + off);
            if ((w & 0xffc00000u) == 0xf9400000u
                    && ((w >> 10) & 0xfffu) * 8u == out.session_state_cookie_offset) {
                cookie_confirmed = true;
            }
        }
        if (hasSessionArgument(attach_to_agent, out.root_session_offset + 8u))
            out.session_id_offset = out.root_session_offset + 8u;
        if (!cookie_confirmed || !out.session_id_offset) return LocateStatus::SessionOffsetsMissing;

        // Pass 5 (final .text sweep): Locate TargetHandler::Session::Attach (unique caller of AttachChildSession)
        // -> BuildTargetInfo -> exact virtual offsets for GetTitle (+0x44) and GetType (+0x40).
        Function session_attach{};
        size_t sa_hits = 0;
        findDirectCallers(out.attach_child_session, [&](uintptr_t pc, bool is_bl) {
            if (!is_bl) return;
            Function fn{};
            if (function(pc, fn) && (sa_hits == 0 || fn.start != session_attach.start)) {
                session_attach = fn;
                ++sa_hits;
            }
        });
        if (sa_hits != 1) return LocateStatus::BuildTargetInfoMissing;

        // Inside Session::Attach, find BuildTargetInfo: a BL target that itself calls DevToolsManager::GetInstance()
        // and makes >= 3 virtual calls on its first argument (GetTitle, GetURL, GetType).
        Function build_info{};
        size_t bi_hits = 0;
        for (uint32_t off = 0; off + 4 <= session_attach.size; off += 4) {
            bool is_bl = false;
            const uintptr_t dst = decodeBranchTarget(session_attach.start + off, word(session_attach.start + off), &is_bl);
            if (!is_bl || !dst) continue;
            Function cand{};
            if (!function(dst, cand, true) || cand.size < 600 || cand.size > 3000) continue;
            if (!callsFunction(cand, out.devtools_manager_get_instance)) continue;
            // Collect first 3 virtual call offsets on agent_host inside BuildTargetInfo:
            // order in target_handler.cc BuildTargetInfo: GetTitle, GetURL, GetType (slots +0x44, +0x4c, +0x40).
            uint32_t voffs[3]{};
            size_t vcount = 0;
            for (uint32_t o = 0; o + 16 <= cand.size && vcount < 3; o += 4) {
                uint32_t voff = 0;
                if (matchRelVcallAt(cand.start + o, voff) && voff >= 0x30 && voff <= 0x60) {
                    voffs[vcount++] = voff;
                }
            }
            if (vcount == 3 && voffs[0] == voffs[2] + 4u && voffs[1] == voffs[2] + 12u) {
                build_info = cand;
                out.get_title_offset = voffs[0];
                out.get_type_offset = voffs[2];
                ++bi_hits;
            }
        }
        if (bi_hits != 1) return LocateStatus::BuildTargetInfoMissing;

        // 10. Locate RenderFrameDevToolsAgentHost's relative vtable:
        //     - Header [-2]==0, [-1]==0
        //     - Contains AttachClient at slot 1..4
        //     - GetType slot points to a function that calls DevToolsManager::GetInstance()
        //       (unique to RenderFrameDevToolsAgentHost among DevToolsAgentHostImpl subclasses!)
        size_t rfh_hits = 0;
        rodataRegions([&](uintptr_t begin, uintptr_t end) {
            begin = (begin + 3u) & ~uintptr_t(3);
            for (uintptr_t vt = begin + 8; vt + out.attach_session_offset + 16 <= end; vt += 4) {
                if (word(vt - 8) != 0 || word(vt - 4) != 0) continue;
                bool has_attach_client = false;
                for (uint32_t s = 0; s <= 4; ++s) {
                    if (entry(vt, s) == out.attach_client) { has_attach_client = true; break; }
                }
                if (!has_attach_client) continue;
                const uintptr_t get_type_fn = entry(vt, out.get_type_offset / 4u);
                const uintptr_t attach_sess_fn = entry(vt, out.attach_session_offset / 4u);
                const uintptr_t get_title_fn = entry(vt, out.get_title_offset / 4u);
                Function gt{}, as{}, gti{};
                if (!function(get_type_fn, gt, true) || !function(attach_sess_fn, as, true)
                        || !function(get_title_fn, gti, true)) continue;
                if (!callsFunction(gt, out.devtools_manager_get_instance)) continue;
                // Count contiguous valid function slots starting from 0.
                uint32_t slots = 0;
                while (slots < 128 && vt + static_cast<uint64_t>(slots + 1) * 4 <= end) {
                    Function f{};
                    if (!function(entry(vt, slots), f, true)) break;
                    ++slots;
                }
                if (slots <= out.attach_session_offset / 4u) continue;
                out.rfh_vtable = vt;
                out.rfh_attach_session = attach_sess_fn;
                out.rfh_get_title = get_title_fn;
                out.rfh_vtable_slots = slots;
                ++rfh_hits;
            }
        });
        if (rfh_hits != 1) return LocateStatus::RfhVtableMissing;

        return LocateStatus::Found;
    }
};

}  // namespace chromix::devtools
