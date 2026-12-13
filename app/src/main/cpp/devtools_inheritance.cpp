// SPDX-License-Identifier: GPL-3.0-or-later
#include "native_features.h"
#include "devtools_cbor.h"
#include "devtools_locator.h"
#include "devtools_shadow.h"

#include <android/log.h>
#include <atomic>
#include <chrono>
#include <cstring>
#include <unistd.h>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace chromix::inheritance {
namespace {

constexpr const char* kTag = "ChromixDevTools";

using namespace chromix::devtools;

struct ScriptItem {
    std::string key;
    std::string source;
    std::string world_name;
};

constexpr uint32_t kFlagEnableFetch = 1u;
constexpr uint32_t kFlagAttachWorkers = 2u;

struct RootSpec {
    std::string secret;
    uint32_t flags = 0;
    std::vector<ScriptItem> scripts;
};

struct InheritedRecord {
    std::string root_secret;
    std::vector<std::pair<std::string, std::string>> registrations;  // (key, identifier)
    bool auto_attach_dispatched = false;
    bool fetch_enabled = false;
};

struct RawObserver {
    uintptr_t vptr = 0;
};

std::mutex g_state_mutex;
std::unordered_map<std::string, RootSpec> g_roots;
std::unordered_map<std::string, InheritedRecord> g_inherited;

// Browser UI thread state (observer callbacks and AttachSession).
Located g_loc{};
ShadowBlock g_shadow{};
RawObserver g_observer{};
std::unordered_set<void*> g_patched_hosts;
bool g_prepared = false;
bool g_installed = false;
uintptr_t g_lib_base = 0;
std::string g_status = "未安装";
std::string g_build_id;
std::atomic<uint64_t> g_hosts_patched_count{0};
std::atomic<uint64_t> g_children_inherited_count{0};
std::atomic<uint64_t> g_nested_armed_count{0};
std::atomic<int32_t> g_synthetic_call_id{-100000};

// Reads Chromium's arm64 libc++ std::string (little-endian SSO: high bit of byte 23 = long).
bool readLibcxxString(const void* addr, std::string_view& out) {
    if (!addr) return false;
    const auto* bytes = static_cast<const uint8_t*>(addr);
    const int8_t tag = static_cast<int8_t>(bytes[23]);
    if (tag < 0) {
        const char* data = nullptr;
        size_t size = 0;
        std::memcpy(&data, bytes, sizeof(data));
        std::memcpy(&size, bytes + 8, sizeof(size));
        if (!data || size > 32u * 1024u * 1024u) return false;
        out = std::string_view(data, size);
        return true;
    }
    const size_t size = static_cast<uint8_t>(tag);
    if (size > 22) return false;
    out = std::string_view(reinterpret_cast<const char*>(bytes), size);
    return true;
}

// Scans root_session->session_state_cookie_->browser_originating_session_state->scripts_to_evaluate_on_new_document
// for our per-connection sentinel "/*cp:<secret>*/" and returns the matching secret if opted in.
bool matchOptedInRoot(void* root_session, RootSpec& matched) {
    if (!root_session) return false;
    void* cookie = nullptr;
    std::memcpy(&cookie, static_cast<const uint8_t*>(root_session) + g_loc.session_state_cookie_offset, sizeof(cookie));
    if (!cookie) return false;
    void* browser_state = nullptr;
    std::memcpy(&browser_state, cookie, sizeof(browser_state));
    if (!browser_state) return false;
    const uint8_t* data = nullptr;
    size_t count = 0;
    std::memcpy(&data, browser_state, sizeof(data));
    std::memcpy(&count, static_cast<const uint8_t*>(browser_state) + 8, sizeof(count));
    if (!data || count == 0 || count > 2048) return false;

    std::lock_guard<std::mutex> lock(g_state_mutex);
    if (g_roots.empty()) return false;
    const uint32_t stride = g_loc.script_entry_stride;
    for (size_t i = 0; i < count; ++i) {
        const uint8_t* entry = data + i * stride;
        uint32_t is_set = 0;
        std::memcpy(&is_set, entry + 0x50, sizeof(is_set));
        if (is_set != 1) continue;
        std::string_view source;
        if (!readLibcxxString(entry + 0x18, source)) continue;
        if (source.size() < 40 || source.compare(0, 5, "/*cp:") != 0) continue;
        const size_t end = source.find("*/", 5);
        if (end == std::string_view::npos || end > 80) continue;
        std::string secret(source.substr(5, end - 5));
        auto it = g_roots.find(secret);
        if (it != g_roots.end()) {
            matched = it->second;
            return true;
        }
    }
    return false;
}

void patchHostVptr(void* host) {
    if (!g_installed || !host) return;
    uintptr_t cur = 0;
    std::memcpy(&cur, host, sizeof(cur));
    if (cur == g_loc.rfh_vtable) {
        std::memcpy(host, &g_shadow.rfh_shadow_vtable, sizeof(g_shadow.rfh_shadow_vtable));
        if (g_patched_hosts.insert(host).second) {
            g_hosts_patched_count.fetch_add(1, std::memory_order_relaxed);
        }
    }
}

void armChild(void* session, uint32_t flags, std::string sid, InheritedRecord record) {
    if (g_loc.handle_command) {
        using HandleCommandFn = void (*)(void*, const uint8_t*, size_t);
        auto fn = reinterpret_cast<HandleCommandFn>(g_loc.handle_command);
        const int32_t attach_id = g_synthetic_call_id.fetch_sub(1, std::memory_order_relaxed);
        // Only script roots wait for Page.enable. Fetch and workers must not pause.
        const auto cbor_attach = chromix::cbor::encodeSetAutoAttach(
                attach_id, (flags & kFlagAttachWorkers) != 0, flags == 0);
        if (!cbor_attach.empty()) {
            fn(session, cbor_attach.data(), cbor_attach.size());
            record.auto_attach_dispatched = true;
            g_nested_armed_count.fetch_add(1, std::memory_order_relaxed);
        }
        if ((flags & kFlagEnableFetch) != 0) {
            const int32_t fetch_id = g_synthetic_call_id.fetch_sub(1, std::memory_order_relaxed);
            const auto cbor_fetch = chromix::cbor::encodeFetchEnableAll(fetch_id);
            if (!cbor_fetch.empty()) {
                fn(session, cbor_fetch.data(), cbor_fetch.size());
                record.fetch_enabled = true;
                record.registrations.emplace_back("__fetch__", "1");
            }
        }
    }

    // Only owned values survive AttachSession. Never retain Chrome session pointers.
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        if (g_inherited.size() > 512) g_inherited.clear();
        g_inherited[std::move(sid)] = std::move(record);
    }
    g_children_inherited_count.fetch_add(1, std::memory_order_relaxed);
}

extern "C" bool attachSessionHook(void* host, void* session) {
    using AttachSessionFn = bool (*)(void*, void*);
    auto orig = reinterpret_cast<AttachSessionFn>(g_loc.rfh_attach_session);
    if (!orig(host, session)) return false;
    if (!g_installed || !session) return true;

    void* root_session = nullptr;
    std::memcpy(&root_session, static_cast<const uint8_t*>(session) + g_loc.root_session_offset, sizeof(root_session));
    if (!root_session) return true;  // Root session itself; nothing to inherit.

    RootSpec spec;
    if (!matchOptedInRoot(root_session, spec)) return true;

    void* child_cookie = nullptr;
    std::memcpy(&child_cookie, static_cast<const uint8_t*>(session) + g_loc.session_state_cookie_offset, sizeof(child_cookie));
    if (!child_cookie) return true;

    void* child_renderer_state = nullptr;
    std::memcpy(&child_renderer_state, static_cast<const uint8_t*>(child_cookie) + 8, sizeof(child_renderer_state));
    if (child_renderer_state != nullptr) return true;

    std::string_view child_sid;
    if (!readLibcxxString(static_cast<const uint8_t*>(session) + g_loc.session_id_offset, child_sid)
            || child_sid.empty()) {
        return true;
    }

    std::string sid(child_sid);
    // Register each subframe preload script into child_session via Chromium's own
    //    DevToolsSession::HandleCommand -> PageHandler::AddScriptToEvaluateOnNewDocument.
    //    Because child_session starts empty, PageHandler assigns deterministic IDs "1", "2", ...
    using HandleCommandFn = void (*)(void*, const uint8_t*, size_t);
    auto handle_command = reinterpret_cast<HandleCommandFn>(g_loc.handle_command);
    InheritedRecord record;
    record.root_secret = spec.secret;
    int next_id = 1;
    for (const auto& item : spec.scripts) {
        const int32_t call_id = g_synthetic_call_id.fetch_sub(1, std::memory_order_relaxed);
        const auto cbor_cmd = chromix::cbor::encodeAddScriptOnNewDocument(call_id, item.source, item.world_name);
        if (cbor_cmd.empty()) continue;
        handle_command(session, cbor_cmd.data(), cbor_cmd.size());
        record.registrations.emplace_back(item.key, std::to_string(next_id++));
    }

    armChild(session, spec.flags, std::move(sid), std::move(record));
    return true;
}

extern "C" void observerHostSeen(void* /*self*/, void* host) {
    patchHostVptr(host);
}

extern "C" void observerHostAttached(void* /*self*/, void* host) {
    patchHostVptr(host);
}

extern "C" void observerHostDestroyed(void* /*self*/, void* host) {
    g_patched_hosts.erase(host);
}

std::string jstringToStd(JNIEnv* env, jstring js) {
    if (!js) return {};
    const char* chars = env->GetStringUTFChars(js, nullptr);
    if (!chars) return {};
    std::string out(chars);
    env->ReleaseStringUTFChars(js, chars);
    return out;
}

std::string jbyteArrayToStd(JNIEnv* env, jbyteArray arr) {
    if (!arr) return {};
    const jsize len = env->GetArrayLength(arr);
    if (len <= 0) return {};
    std::string out(static_cast<size_t>(len), '\0');
    env->GetByteArrayRegion(arr, 0, len, reinterpret_cast<jbyte*>(out.data()));
    return out;
}

}  // namespace

bool prepared() {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_prepared;
}

std::string unavailable(const std::string& build_id, const std::string& reason) {
    std::lock_guard<std::mutex> lock(g_state_mutex);
    if (g_prepared) return "prepared";
    g_build_id = build_id;
    g_status = reason;
    return reason;
}

std::string prepare(devtools::Image& image, uintptr_t base, const std::string& build_id, bool stable) {
    // Observer ABI and ownership must be verified separately from download/restore.
    if (!stable || build_id != "12bc2fc5eb8176410e9dff1799a0dc9304705c30") {
        return unavailable(build_id, "inheritance_unverified");
    }
    Located loc{};
    const LocateStatus ls = image.locate(loc);
    if (ls != LocateStatus::Found) {
        std::string msg = std::string("locate_failed:") + statusName(ls);
        __android_log_print(ANDROID_LOG_WARN, kTag, "locate failed: %s build=%s",
                            statusName(ls), build_id.c_str());
        return unavailable(build_id, msg);
    }

    ShadowCallbacks cbs{};
    cbs.attach_session_hook = reinterpret_cast<uintptr_t>(&attachSessionHook);
    cbs.observer_seen = reinterpret_cast<uintptr_t>(&observerHostSeen);
    cbs.observer_attached = reinterpret_cast<uintptr_t>(&observerHostAttached);
    cbs.observer_destroyed = reinterpret_cast<uintptr_t>(&observerHostDestroyed);

    const long ps = sysconf(_SC_PAGESIZE);
    const int bti = btiProtection();
    ShadowBlock shadow{};
    ShadowDiag diag{};
    if (!buildShadowBlock(image, loc, cbs, ps > 0 ? static_cast<size_t>(ps) : 4096u, bti, shadow, &diag)) {
        std::string msg = std::string("shadow_vtable_failed:") + diag.stage + ":" + std::to_string(diag.err);
        __android_log_print(ANDROID_LOG_WARN, kTag,
                            "shadow failed: stage=%s errno=%d addr=%#lx rfh_vt=%#lx slots=%u bti=%#x ps=%ld",
                            diag.stage, diag.err, static_cast<unsigned long>(diag.addr),
                            static_cast<unsigned long>(loc.rfh_vtable), loc.rfh_vtable_slots, bti, ps);
        return unavailable(build_id, msg);
    }

    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        if (g_prepared) {
            shadow.release();
            return "prepared";
        }
        g_loc = loc;
        g_shadow = shadow;
        g_lib_base = base;
        g_build_id = build_id;
        g_observer.vptr = g_shadow.observer_vtable;
        g_prepared = true;
        g_status = "prepared";
    }
    return "prepared";
}

std::string activateOnUiThread() {
    if (g_installed) return "installed";
    bool ready = false;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        ready = g_prepared;
    }
    if (!ready) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        return g_status;
    }

    g_installed = true;
    using AddObserverFn = void (*)(void*);
    reinterpret_cast<AddObserverFn>(g_loc.add_observer)(&g_observer);

    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        g_status = "installed";
    }
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "installed build=%s rfh_vt=%#lx slots=%u cookie=%#x root=%#x sid=%#x",
                        g_build_id.c_str(),
                        static_cast<unsigned long>(g_loc.rfh_vtable - g_lib_base),
                        g_loc.rfh_vtable_slots,
                        g_loc.session_state_cookie_offset,
                        g_loc.root_session_offset,
                        g_loc.session_id_offset);
    return "installed";
}

void updateRoot(JNIEnv* env, jstring jsecret, jobjectArray jkeys, jobjectArray jsources,
                jobjectArray jworlds, jint jflags) {
    const std::string secret = jstringToStd(env, jsecret);
    if (secret.empty()) return;
    RootSpec spec;
    spec.secret = secret;
    spec.flags = static_cast<uint32_t>(jflags);
    const jsize n = jkeys ? env->GetArrayLength(jkeys) : 0;
    if (n > 0 && jsources && jworlds
            && env->GetArrayLength(jsources) == n && env->GetArrayLength(jworlds) == n) {
        spec.scripts.reserve(static_cast<size_t>(n));
        for (jsize i = 0; i < n; ++i) {
            auto* jk = static_cast<jstring>(env->GetObjectArrayElement(jkeys, i));
            auto* js = static_cast<jbyteArray>(env->GetObjectArrayElement(jsources, i));
            auto* jw = static_cast<jbyteArray>(env->GetObjectArrayElement(jworlds, i));
            ScriptItem item{jstringToStd(env, jk), jbyteArrayToStd(env, js), jbyteArrayToStd(env, jw)};
            if (jk) env->DeleteLocalRef(jk);
            if (js) env->DeleteLocalRef(js);
            if (jw) env->DeleteLocalRef(jw);
            spec.scripts.push_back(std::move(item));
        }
    }
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_roots[secret] = std::move(spec);
}

void removeRoot(JNIEnv* env, jstring jsecret) {
    const std::string secret = jstringToStd(env, jsecret);
    if (secret.empty()) return;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_roots.erase(secret);
}

jobjectArray takeInherited(JNIEnv* env, jstring jsid) {
    const std::string sid = jstringToStd(env, jsid);
    if (sid.empty()) return nullptr;
    InheritedRecord rec;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        auto it = g_inherited.find(sid);
        if (it == g_inherited.end()) return nullptr;
        rec = std::move(it->second);
        g_inherited.erase(it);
    }
    jclass str_cls = env->FindClass("java/lang/String");
    if (!str_cls) return nullptr;
    const jsize len = static_cast<jsize>(rec.registrations.size() * 2);
    jobjectArray arr = env->NewObjectArray(len, str_cls, nullptr);
    if (!arr) return nullptr;
    for (size_t i = 0; i < rec.registrations.size(); ++i) {
        jstring k = env->NewStringUTF(rec.registrations[i].first.c_str());
        if (!k || env->ExceptionCheck()) return nullptr;
        jstring v = env->NewStringUTF(rec.registrations[i].second.c_str());
        if (!v || env->ExceptionCheck()) return nullptr;
        env->SetObjectArrayElement(arr, static_cast<jsize>(i * 2), k);
        if (env->ExceptionCheck()) return nullptr;
        env->SetObjectArrayElement(arr, static_cast<jsize>(i * 2 + 1), v);
        if (env->ExceptionCheck()) return nullptr;
        env->DeleteLocalRef(k);
        env->DeleteLocalRef(v);
    }
    return arr;
}

std::string status() {
    std::string st, bid;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        st = g_status;
        bid = g_build_id;
    }
    std::string out = "status=" + st
            + " build=" + (bid.empty() ? "none" : bid)
            + " hosts=" + std::to_string(g_hosts_patched_count.load(std::memory_order_relaxed))
            + " inherited=" + std::to_string(g_children_inherited_count.load(std::memory_order_relaxed))
            + " nested=" + std::to_string(g_nested_armed_count.load(std::memory_order_relaxed));
    return out;
}
}  // namespace chromix::inheritance
