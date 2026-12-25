// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <bit>
#include <cstdint>
#include <string>
#include <string_view>
#include <utility>

namespace chromix::page_restore {

enum class Sample { None, Before, After };

// Only the two small root commands sent on either side of the enable acknowledgement.
// Require the method at the top level, before params. Never search a script or request body.
inline Sample sampleForCommand(std::string_view cbor) {
    if (cbor.size() < 16 || cbor.size() > 128 || !cbor.starts_with("\xd8\x18\x5a")
            || cbor[7] != '\xbf' || cbor.back() != '\xff') return Sample::None;
    uint32_t length = 0;
    for (size_t i = 3; i < 7; ++i) length = (length << 8) | static_cast<uint8_t>(cbor[i]);
    if (length != cbor.size() - 7) return Sample::None;
    cbor.remove_prefix(8);
    if (!cbor.starts_with("\x62id")) return Sample::None;
    cbor.remove_prefix(3);
    const auto id = static_cast<uint8_t>(cbor.front());
    const unsigned bytes = id < 24 ? 1 : id == 24 ? 2 : id == 25 ? 3 : id == 26 ? 5 : 0;
    if (!bytes || cbor.size() <= bytes) return Sample::None;
    cbor.remove_prefix(bytes);
    if (cbor.starts_with("\x66method\x6bPage.enable")) return Sample::Before;
    if (cbor.starts_with("\x66method\x71Page.getFrameTree")) return Sample::After;
    return Sample::None;
}

struct Snapshot {
    uint64_t fields = 0;
    bool valid = false;
};

// One calibration per owned root. Only value copies survive a command callback.
struct PageField {
    Snapshot before{};
    std::string key{};
    const char* error = "page_before_missing";

    void observe(Sample step, Snapshot state, std::string_view expected) {
        if (step == Sample::None) return;
        if (step == Sample::Before) {
            key.clear();
            before = state;
            error = state.valid ? "page_after_missing" : "page_before_invalid";
            return;
        }
        if (!before.valid) return;
        const auto old = before.fields;
        before = {};
        const auto added = state.fields & ~old;
        if (!state.valid || (old & ~state.fields)) {
            error = "page_after_invalid";
        } else if (!std::has_single_bit(added)) {
            error = added ? "page_ambiguous" : "page_unchanged";
        } else {
            auto candidate = "Page." + std::to_string(std::countr_zero(added)) + "/";
            if (!expected.empty() && expected != candidate) {
                error = "page_key_mismatch";
                return;
            }
            key = std::move(candidate);
            error = nullptr;
        }
    }
};

}  // namespace chromix::page_restore
