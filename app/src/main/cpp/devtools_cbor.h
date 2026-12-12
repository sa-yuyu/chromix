// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <cstdint>
#include <string_view>
#include <vector>

namespace chromix::cbor {

// Minimal Chromium crdtp CBOR encoder (third_party/inspector_protocol/crdtp/cbor.cc).
// Maps and arrays are wrapped in tag-24 32-bit-length byte-string envelopes
// (0xD8, 0x18, 0x5A, u32be length) with indefinite-length start (0xBF / 0x9F)
// and stop (0xFF) markers.

inline void writeTokenStart(uint8_t major, uint64_t value, std::vector<uint8_t>& out) {
    const uint8_t hi = static_cast<uint8_t>(major << 5);
    if (value < 24) {
        out.push_back(static_cast<uint8_t>(hi | value));
    } else if (value <= 0xffu) {
        out.push_back(static_cast<uint8_t>(hi | 24u));
        out.push_back(static_cast<uint8_t>(value));
    } else if (value <= 0xffffu) {
        out.push_back(static_cast<uint8_t>(hi | 25u));
        out.push_back(static_cast<uint8_t>(value >> 8));
        out.push_back(static_cast<uint8_t>(value));
    } else if (value <= 0xffffffffu) {
        out.push_back(static_cast<uint8_t>(hi | 26u));
        out.push_back(static_cast<uint8_t>(value >> 24));
        out.push_back(static_cast<uint8_t>(value >> 16));
        out.push_back(static_cast<uint8_t>(value >> 8));
        out.push_back(static_cast<uint8_t>(value));
    } else {
        out.push_back(static_cast<uint8_t>(hi | 27u));
        for (int shift = 56; shift >= 0; shift -= 8) {
            out.push_back(static_cast<uint8_t>(value >> shift));
        }
    }
}

inline void encodeInt32(int32_t value, std::vector<uint8_t>& out) {
    if (value >= 0) {
        writeTokenStart(0u, static_cast<uint64_t>(value), out);
    } else {
        const uint64_t rep = static_cast<uint64_t>(-(static_cast<int64_t>(value) + 1));
        writeTokenStart(1u, rep, out);
    }
}

inline void encodeBool(bool value, std::vector<uint8_t>& out) {
    out.push_back(value ? 0xf5u : 0xf4u);
}

// Encodes UTF-8 / ASCII text as CBOR STRING8 (major type 3).
inline void encodeString8(std::string_view text, std::vector<uint8_t>& out) {
    writeTokenStart(3u, text.size(), out);
    out.insert(out.end(),
               reinterpret_cast<const uint8_t*>(text.data()),
               reinterpret_cast<const uint8_t*>(text.data()) + text.size());
}

struct Envelope {
    std::vector<uint8_t>& out;
    size_t size_pos = 0;

    Envelope(std::vector<uint8_t>& buffer, uint8_t container_start) : out(buffer) {
        out.push_back(0xd8u);
        out.push_back(0x18u);
        out.push_back(0x5au);
        size_pos = out.size();
        out.resize(size_pos + 4, 0);
        out.push_back(container_start);
    }

    bool finish() {
        out.push_back(0xffu);
        const uint64_t payload = out.size() - (size_pos + 4);
        if (payload > 0x7fffffffu) return false;
        out[size_pos + 0] = static_cast<uint8_t>(payload >> 24);
        out[size_pos + 1] = static_cast<uint8_t>(payload >> 16);
        out[size_pos + 2] = static_cast<uint8_t>(payload >> 8);
        out[size_pos + 3] = static_cast<uint8_t>(payload);
        return true;
    }
};

inline std::vector<uint8_t> encodeAddScriptOnNewDocument(int32_t call_id,
                                                         std::string_view source,
                                                         std::string_view world_name) {
    std::vector<uint8_t> out;
    out.reserve(source.size() + world_name.size() + 128);
    Envelope root(out, 0xbfu);
    encodeString8("id", out);
    encodeInt32(call_id, out);
    encodeString8("method", out);
    encodeString8("Page.addScriptToEvaluateOnNewDocument", out);
    encodeString8("params", out);
    {
        Envelope params(out, 0xbfu);
        encodeString8("source", out);
        encodeString8(source, out);
        if (!world_name.empty()) {
            encodeString8("worldName", out);
            encodeString8(world_name, out);
        }
        encodeString8("runImmediately", out);
        encodeBool(false, out);
        if (!params.finish()) return {};
    }
    if (!root.finish()) return {};
    return out;
}

inline std::vector<uint8_t> encodeSetAutoAttach(int32_t call_id, bool include_workers, bool wait = false) {
    std::vector<uint8_t> out;
    out.reserve(256);
    Envelope root(out, 0xbfu);
    encodeString8("id", out);
    encodeInt32(call_id, out);
    encodeString8("method", out);
    encodeString8("Target.setAutoAttach", out);
    encodeString8("params", out);
    {
        Envelope params(out, 0xbfu);
        encodeString8("autoAttach", out);
        encodeBool(true, out);
        encodeString8("waitForDebuggerOnStart", out);
        encodeBool(wait, out);
        encodeString8("flatten", out);
        encodeBool(true, out);
        encodeString8("filter", out);
        {
            Envelope filter(out, 0x9fu);
            {
                Envelope allow_iframe(out, 0xbfu);
                encodeString8("type", out);
                encodeString8("iframe", out);
                encodeString8("exclude", out);
                encodeBool(false, out);
                if (!allow_iframe.finish()) return {};
            }
            if (include_workers) {
                for (const char* wtype : {"worker", "service_worker", "shared_worker"}) {
                    Envelope allow_worker(out, 0xbfu);
                    encodeString8("type", out);
                    encodeString8(wtype, out);
                    encodeString8("exclude", out);
                    encodeBool(false, out);
                    if (!allow_worker.finish()) return {};
                }
            }
            {
                Envelope deny_rest(out, 0xbfu);
                encodeString8("exclude", out);
                encodeBool(true, out);
                if (!deny_rest.finish()) return {};
            }
            if (!filter.finish()) return {};
        }
        if (!params.finish()) return {};
    }
    if (!root.finish()) return {};
    return out;
}

inline std::vector<uint8_t> encodeSetAutoAttachIframes(int32_t call_id) {
    return encodeSetAutoAttach(call_id, false);
}

inline std::vector<uint8_t> encodeFetchEnableAll(int32_t call_id) {
    std::vector<uint8_t> out;
    out.reserve(192);
    Envelope root(out, 0xbfu);
    encodeString8("id", out);
    encodeInt32(call_id, out);
    encodeString8("method", out);
    encodeString8("Fetch.enable", out);
    encodeString8("params", out);
    {
        Envelope params(out, 0xbfu);
        encodeString8("patterns", out);
        {
            Envelope patterns(out, 0x9fu);
            {
                Envelope pat(out, 0xbfu);
                encodeString8("urlPattern", out);
                encodeString8("*", out);
                encodeString8("requestStage", out);
                encodeString8("Request", out);
                if (!pat.finish()) return {};
            }
            if (!patterns.finish()) return {};
        }
        encodeString8("handleAuthRequests", out);
        encodeBool(false, out);
        if (!params.finish()) return {};
    }
    if (!root.finish()) return {};
    return out;
}

}  // namespace chromix::cbor
