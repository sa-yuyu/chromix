// SPDX-License-Identifier: GPL-3.0-or-later
#include "native_features.h"
#include "devtools_cbor.h"
#include "devtools_locator.h"
#include "devtools_shadow.h"
#include "inheritance_jni.h"
#include "page_restore.h"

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

verified::PageCapability g_page{};
std::atomic<uint64_t> g_page_seeded{0}, g_page_skipped{0};
std::atomic<const char*> g_page_last_skip{"none"};

constexpr uint32_t kFlagAttachWorkers = 2u;

struct RawObserver {
    uintptr_t vptr = 0;
};

std::mutex g_state_mutex;
InheritanceCache g_cache;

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

// Scans root_session->session_state_cookie_->browser_originating_session_state->scripts_to_evaluate_on_new_document
// for our per-connection sentinel "/*cp:<secret>*/" and returns the matching secret if opted in.
template <class Match>
bool matchOptedInRoot(void* root_session, Match match) {
    if (!root_session) return false;
    void* cookie = nullptr;
    std::memcpy(&cookie, static_cast<const uint8_t*>(root_session) + g_loc.session_state_cookie_offset, sizeof(cookie));
    if (!cookie) return false;

    std::lock_guard<std::mutex> lock(g_state_mutex);
    if (g_cache.emptyRoots()) return false;
    return visitCookieScripts(
            cookie, g_loc.script_entry_stride, g_loc.script_entry_id_offset,
            g_loc.script_entry_source_offset, g_loc.script_entry_is_set_offset,
            [&](std::string_view /*id*/, std::string_view source) {
                if (source.size() < 40 || source.compare(0, 5, "/*cp:") != 0) return false;
                const size_t end = source.find("*/", 5);
                if (end == std::string_view::npos || end > 80) return false;
                return match(std::string(source.substr(5, end - 5)));
            });
}

using CommandFn = void (*)(void*, const uint8_t*, size_t);
CommandFn originalCommand = nullptr;

// Browser UI thread. Observe only the calibration interval of a registered ad root.
// The existing AttachSession callback remains the sole writer of child state.
void observeCommand(void* session, const uint8_t* data, size_t length) {
    if (session && data && length <= 128 && length >= 16) {
        const auto step = page_restore::sampleForCommand(
                std::string_view(reinterpret_cast<const char*>(data), length));
        if (step != page_restore::Sample::None && gettid() == getpid()) {
            const auto* bytes = static_cast<const uint8_t*>(session);
            if (!page_restore::pointer(bytes + g_loc.root_session_offset)) {
                matchOptedInRoot(session, [&](const std::string& secret) {
                    if (!g_cache.wantsPageSample(secret, step)) return false;
                    const auto* cookie = page_restore::pointer(bytes + g_loc.session_state_cookie_offset);
                    const auto state = page_restore::snapshot(cookie, g_loc.cookie_renderer_state_offset);
                    return g_cache.observePage(secret, step, state, g_page.enabled_key);
                });
            }
        }
    }
    originalCommand(session, data, length);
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
        // AttachSession has not finished wiring up the child. Page.enable can re-enter
        // Chrome here and crash. Both CDP clients enable Page after attachedToTarget.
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
        g_cache.putInherited(std::move(sid), std::move(record));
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
    if (!matchOptedInRoot(root_session, [&](const std::string& secret) {
            return g_cache.findRoot(secret, spec);
        })) return true;

    void* child_cookie = nullptr;
    std::memcpy(&child_cookie, static_cast<const uint8_t*>(session) + g_loc.session_state_cookie_offset, sizeof(child_cookie));
    if (!child_cookie) return true;

    void* child_renderer_state = nullptr;
    std::memcpy(&child_renderer_state,
                static_cast<const uint8_t*>(child_cookie) + g_loc.cookie_renderer_state_offset,
                sizeof(child_renderer_state));
    if (child_renderer_state != nullptr) return true;

    std::string_view child_sid;
    if (!readLibcxxString(static_cast<const uint8_t*>(session) + g_loc.session_id_offset, child_sid)
            || child_sid.empty()) {
        return true;
    }

    std::string sid(child_sid);
    // Register each subframe preload script into child_session via Chromium's own
    // DevToolsSession::HandleCommand -> PageHandler::AddScriptToEvaluateOnNewDocument,
    // then read the assigned identifier back from child_cookie instead of guessing.
    using HandleCommandFn = void (*)(void*, const uint8_t*, size_t);
    auto handle_command = reinterpret_cast<HandleCommandFn>(g_loc.handle_command);
    if (!handle_command) return true;
    InheritedRecord record;
    record.root_secret = spec.secret;
    std::vector<std::string> seen_ids;
    visitCookieScripts(child_cookie, g_loc.script_entry_stride, g_loc.script_entry_id_offset,
                       g_loc.script_entry_source_offset, g_loc.script_entry_is_set_offset,
                       [&](std::string_view id, std::string_view /*source*/) {
                           if (!id.empty()) seen_ids.emplace_back(id);
                           return false;
                       });
    bool has_scriptlet = false;
    std::string materialized;
    for (const auto& item : spec.scripts) {
        if (item.key.empty()) continue;
        const std::string_view source = item.sourceView(materialized);
        const int32_t call_id = g_synthetic_call_id.fetch_sub(1, std::memory_order_relaxed);
        const auto cbor_cmd = chromix::cbor::encodeAddScriptOnNewDocument(call_id, source, item.world_name);
        if (cbor_cmd.empty()) continue;
        handle_command(session, cbor_cmd.data(), cbor_cmd.size());
        std::string assigned = findNewCookieScriptId(
                child_cookie, g_loc.script_entry_stride, g_loc.script_entry_id_offset,
                g_loc.script_entry_source_offset, g_loc.script_entry_is_set_offset,
                source, seen_ids);
        if (assigned.empty()) {
            __android_log_print(ANDROID_LOG_WARN, kTag,
                                "Subframe script registration missing id for key=%s", item.key.c_str());
            continue;
        }
        seen_ids.push_back(assigned);
        if (!source.empty() && page_restore::isScriptlet(item.key)) has_scriptlet = true;
        record.registrations.emplace_back(item.key, std::move(assigned));
    }
    if (!spec.scripts.empty() && record.registrations.empty()) return true;

    if (has_scriptlet && spec.flags == (kFlagEnableFetch | kFlagAttachWorkers | page_restore::kFlagRestore)) {
        const char* error = page_restore::seed(g_page, g_loc, root_session, child_cookie, spec.page);
        if (error) g_page_last_skip.store(error, std::memory_order_relaxed);
        (error ? g_page_skipped : g_page_seeded).fetch_add(1, std::memory_order_relaxed);
        record.registrations.emplace_back("__page_restore__", error ? error : "seeded");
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

std::string prepare(devtools::Image& image, uintptr_t base, const std::string& build_id, bool supported_host,
                    int chrome_major, const verified::LocatorCache* cached,
                    verified::LocatorCache* updated, bool* cache_hit) {
    Located loc{};
    bool inh_hit = false;
    if (const char* error = verified::resolveInheritance(
            image, base, build_id, supported_host, loc, chrome_major, cached, updated, &inh_hit)) {
        return unavailable(build_id, error);
    }
    __android_log_print(ANDROID_LOG_INFO, kTag, "inheritance locator=%s slots=%u",
                        inh_hit ? "cache" : "dynamic", loc.rfh_vtable_slots);

    const auto page = verified::resolvePage(
            image, base, build_id, supported_host, loc, CHROMIX_PAGE_RESTORE, chrome_major, cached, updated);
    __android_log_print(ANDROID_LOG_INFO, kTag, "page locator=%s allocator=%u",
                        page.error ? page.error : (page.cached ? "cache" : "dynamic"),
                        static_cast<unsigned>(page.allocator));
    if (cache_hit) *cache_hit = inh_hit;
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
        g_page = page;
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

void detectPageField(NativeHook hook) {
    if (!g_installed || g_page.error || originalCommand) return;
    if (!hook || hook(reinterpret_cast<void*>(g_loc.handle_command),
                      reinterpret_cast<void*>(observeCommand),
                      reinterpret_cast<void**>(&originalCommand)) != 0 || !originalCommand) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        g_page.error = "page_detector_unavailable";
    }
}

bool updateRoot(JNIEnv* env, jstring jsecret, jobjectArray jkeys, jobjectArray jworlds,
                jintArray jchunk_counts, jobjectArray jchunk_blob_keys, jobjectArray jchunk_bytes,
                jint jflags) {
    auto spec = readChunkedRootSpec<jbyteArray>(
            env, jsecret, jkeys, jworlds, jchunk_counts, jchunk_blob_keys, jchunk_bytes,
            static_cast<uint32_t>(jflags));
    if (!spec) return true;  // Invalid JNI input: do not trigger caller retry loop.
    std::lock_guard<std::mutex> lock(g_state_mutex);
    return g_cache.updateRootChunks(std::move(*spec));
}

void removeRoot(JNIEnv* env, jstring jsecret) {
    std::string secret;
    if (!readString(env, jsecret, secret) || secret.empty()) return;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_cache.removeRoot(secret);
}

jobjectArray takeInherited(JNIEnv* env, jstring jsid) {
    std::string sid;
    if (!readString(env, jsid, sid) || sid.empty()) return nullptr;
    InheritedRecord rec;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        if (!g_cache.takeInherited(sid, rec)) return nullptr;
    }
    auto clearJniError = [&]() -> jobjectArray {
        if (env->ExceptionCheck()) env->ExceptionClear();
        return nullptr;
    };
    jclass str_cls = env->FindClass("java/lang/String");
    if (!str_cls || env->ExceptionCheck()) return clearJniError();
    const jsize len = static_cast<jsize>(rec.registrations.size() * 2);
    jobjectArray arr = env->NewObjectArray(len, str_cls, nullptr);
    env->DeleteLocalRef(str_cls);
    if (!arr || env->ExceptionCheck()) return clearJniError();
    for (size_t i = 0; i < rec.registrations.size(); ++i) {
        jstring k = env->NewStringUTF(rec.registrations[i].first.c_str());
        if (!k || env->ExceptionCheck()) {
            if (k) env->DeleteLocalRef(k);
            env->DeleteLocalRef(arr);
            return clearJniError();
        }
        jstring v = env->NewStringUTF(rec.registrations[i].second.c_str());
        if (!v || env->ExceptionCheck()) {
            if (v) env->DeleteLocalRef(v);
            env->DeleteLocalRef(k);
            env->DeleteLocalRef(arr);
            return clearJniError();
        }
        env->SetObjectArrayElement(arr, static_cast<jsize>(i * 2), k);
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(k);
            env->DeleteLocalRef(v);
            env->DeleteLocalRef(arr);
            return clearJniError();
        }
        env->SetObjectArrayElement(arr, static_cast<jsize>(i * 2 + 1), v);
        env->DeleteLocalRef(k);
        env->DeleteLocalRef(v);
        if (env->ExceptionCheck()) {
            env->DeleteLocalRef(arr);
            return clearJniError();
        }
    }
    return arr;
}

std::string status() {
    std::string st, bid, page;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        st = g_status;
        bid = g_build_id;
        page = g_page.error ? g_page.error : "ready";
    }
    std::string out = "status=" + st
            + " build=" + (bid.empty() ? "none" : bid)
            + " hosts=" + std::to_string(g_hosts_patched_count.load(std::memory_order_relaxed))
            + " inherited=" + std::to_string(g_children_inherited_count.load(std::memory_order_relaxed))
            + " nested=" + std::to_string(g_nested_armed_count.load(std::memory_order_relaxed));
    out += " pageRestore=" + page + " pageSeeded=" + std::to_string(g_page_seeded.load(std::memory_order_relaxed))
            + " pageSkipped=" + std::to_string(g_page_skipped.load(std::memory_order_relaxed))
            + " pageLastSkip=" + g_page_last_skip.load(std::memory_order_relaxed);
    return out;
}
}  // namespace chromix::inheritance
