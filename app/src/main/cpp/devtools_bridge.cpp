// SPDX-License-Identifier: GPL-3.0-or-later
#include "devtools_cbor.h"
#include "devtools_locator.h"
#include "devtools_shadow.h"
#include "download_decision.h"

#include <android/log.h>
#include <atomic>
#include <chrono>
#include <cstring>
#include <jni.h>
#include <link.h>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

using OnLibraryLoaded = void (*)(const char*, void*);
struct NativeEntries {
    uint32_t version;
    int (*hook)(void*, void*, void**);
    int (*unhook)(void*);
};
static decltype(NativeEntries::hook) native_hook;
extern "C" JNIEXPORT OnLibraryLoaded native_init(const NativeEntries* entries) {
    if (entries && entries->version == 2) native_hook = entries->hook;
    return nullptr;
}

namespace chromix::download {
using CanDownload = void (*)(void*, const void*, const void*, State*);
static CanDownload original;
static Release release;
static thread_local Decisions decisions;
static thread_local unsigned depth;

// Chrome consumes one reference synchronously. Keep a second reference until
// the delegate returns. The real OnceCallback never crosses JNI.
static void decide(State*, bool allowed) {
    decisions.decide(allowed, release);
}

static void intercept(void* self, const void* url, const void* method, State* callback) {
    ++depth;
    if (!callback || depth != 1) {
        // A nested Java delegate must not claim its caller's callback.
        original(self, url, method, callback);
        --depth;
        return;
    }
    State proxy{2, decide, [](State*) {}};
    decisions.begin(callback);
    original(self, url, method, &proxy);
    // An early return without Run must still consume Chrome's reference.
    decisions.decide(false, release);
    --depth;
}

static void install(const devtools::Image& image, uintptr_t base, const std::string& build) {
    // Chrome 158.0.8127.107 arm64 only. Verify both the synchronous invocation
    // and the matching BindState release before substituting a stack proxy.
    if (!native_hook || original || build != "12bc2fc5eb8176410e9dff1799a0dc9304705c30") return;
    const uintptr_t entry = base + 0xa5a600c, drop = base + 0x6373eb0;
    if (!image.contains(entry, 0xec, PF_R | PF_X) || !image.contains(drop, 24, PF_R | PF_X)
            || image.word(entry) != 0xd503233f || image.word(entry + 0x1c) != 0xaa0303f6
            || image.word(entry + 0xdc) != 0xf9400408 || image.word(entry + 0xe0) != 0xd63f0100
            || image.word(entry + 0xe8) != 0x96f7376f || image.word(drop) != 0xd503233f
            || image.word(drop + 0x10) != 0xf9400013) return;
    release = reinterpret_cast<Release>(drop);
    int result = native_hook(reinterpret_cast<void*>(entry), reinterpret_cast<void*>(intercept),
                               reinterpret_cast<void**>(&original));
    if (result != 0 || !original) __android_log_print(ANDROID_LOG_WARN, "ChromixDevTools",
            "Download confirmation hook unavailable: %d", result);
}
}  // namespace chromix::download

namespace chromix::restore {
using Clock = std::chrono::steady_clock;
static std::atomic<uintptr_t> entry{};
static void (*original)(void*);
static thread_local bool armed;
static thread_local void* held;
static thread_local Clock::time_point expires;

// LoadIfNecessary, Chrome 158.0.8127.107 arm64. Unknown builds retain the CDP fallback.
static void locate(const devtools::Image& image, uintptr_t base, const std::string& build) {
    if (!native_hook || build != "12bc2fc5eb8176410e9dff1799a0dc9304705c30") return;
    const uintptr_t p = base + 0x3708d24;
    if (image.contains(p, 0xc0, PF_R | PF_X) && image.word(p) == 0xd503233f
            && image.word(p + 0x18) == 0xaa0003f4 && image.word(p + 0x78) == 0x39420288
            && image.word(p + 0xb0) == 0x90fe5bc0 && image.word(p + 0xb4) == 0x91268c00) entry = p;
}

static void load(void* controller) {
    // The pointer is only an identity token. Chrome owns it and performs the replay via TabImpl.
    if ((held ? held == controller : armed) && Clock::now() < expires) {
        held = controller;
        return;
    }
    original(controller);
}
}  // namespace chromix::restore

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_beginRestore(JNIEnv*, jclass) {
    using namespace chromix::restore;
    const uintptr_t p = entry.load();
    if (!p || armed || held) return false;
    if (!original && (native_hook(reinterpret_cast<void*>(p), reinterpret_cast<void*>(load),
                                  reinterpret_cast<void**>(&original)) != 0 || !original)) return false;
    expires = Clock::now() + std::chrono::milliseconds(2400);
    armed = true;
    return true;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_restoreHeld(JNIEnv*, jclass, jboolean release) {
    using namespace chromix::restore;
    armed = false;
    const bool pending = held && Clock::now() < expires;
    if (release || !pending) held = nullptr;
    return pending;
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeHoldDownload(JNIEnv*, jclass) {
    return chromix::download::depth == 1 ? chromix::download::decisions.hold() : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_finishDownload(JNIEnv*, jclass, jlong id, jboolean allow) {
    using namespace chromix::download;
    return decisions.finish(id, allow, release);
}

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

struct PendingBorrow {
    void* host = nullptr;
    void* child_session = nullptr;
    void* child_cookie = nullptr;
    uint32_t flags = 0;
    std::string child_session_id;
    InheritedRecord record;
};

std::mutex g_state_mutex;
std::unordered_map<std::string, RootSpec> g_roots;
std::unordered_map<std::string, InheritedRecord> g_inherited;

// Browser UI thread state (AddObserver/RemoveObserver/AttachSession/GetTitle all run on BrowserThread::UI).
Located g_loc{};
ShadowBlock g_shadow{};
RawObserver g_observer{};
std::unordered_set<void*> g_patched_hosts;
PendingBorrow g_pending{};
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

void finishPendingBorrow(void* host) {
    if (!g_pending.child_session || (host && g_pending.host != host)) return;
    PendingBorrow pending = std::move(g_pending);
    g_pending = PendingBorrow{};

    // 1. Restore child_cookie->renderer_originating_session_state back to nullptr.
    if (pending.child_cookie) {
        void* null_ptr = nullptr;
        std::memcpy(static_cast<uint8_t*>(pending.child_cookie) + 8, &null_ptr, sizeof(null_ptr));
    }

    // 2. Synchronously arm Target.setAutoAttach (and optional Fetch.enable for AdBlock)
    //    on child_session BEFORE CommitNavigation so nested OOPIFs and initial subresource
    //    requests are captured without waitForDebuggerOnStart=true.
    if (g_loc.handle_command) {
        using HandleCommandFn = void (*)(void*, const uint8_t*, size_t);
        auto fn = reinterpret_cast<HandleCommandFn>(g_loc.handle_command);
        const int32_t attach_id = g_synthetic_call_id.fetch_sub(1, std::memory_order_relaxed);
        const auto cbor_attach = chromix::cbor::encodeSetAutoAttach(
                attach_id, (pending.flags & kFlagAttachWorkers) != 0);
        if (!cbor_attach.empty()) {
            fn(pending.child_session, cbor_attach.data(), cbor_attach.size());
            pending.record.auto_attach_dispatched = true;
            g_nested_armed_count.fetch_add(1, std::memory_order_relaxed);
        }
        if ((pending.flags & kFlagEnableFetch) != 0) {
            const int32_t fetch_id = g_synthetic_call_id.fetch_sub(1, std::memory_order_relaxed);
            const auto cbor_fetch = chromix::cbor::encodeFetchEnableAll(fetch_id);
            if (!cbor_fetch.empty()) {
                fn(pending.child_session, cbor_fetch.data(), cbor_fetch.size());
                pending.record.fetch_enabled = true;
                pending.record.registrations.emplace_back("__fetch__", "1");
            }
        }
    }

    // 3. Publish inherited registration map BEFORE Target.attachedToTarget reaches Java.
    if (!pending.child_session_id.empty()) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        if (g_inherited.size() > 512) g_inherited.clear();
        g_inherited[pending.child_session_id] = std::move(pending.record);
    }
    g_children_inherited_count.fetch_add(1, std::memory_order_relaxed);
}

extern "C" bool attachSessionHook(void* host, void* session) {
    // Safety: never leave an older pending borrow dangling.
    if (g_pending.child_session) finishPendingBorrow(nullptr);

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
    void* root_cookie = nullptr;
    std::memcpy(&child_cookie, static_cast<const uint8_t*>(session) + g_loc.session_state_cookie_offset, sizeof(child_cookie));
    std::memcpy(&root_cookie, static_cast<const uint8_t*>(root_session) + g_loc.session_state_cookie_offset, sizeof(root_cookie));
    if (!child_cookie || !root_cookie) return true;

    void* child_renderer_state = nullptr;
    void* root_renderer_state = nullptr;
    std::memcpy(&child_renderer_state, static_cast<const uint8_t*>(child_cookie) + 8, sizeof(child_renderer_state));
    std::memcpy(&root_renderer_state, static_cast<const uint8_t*>(root_cookie) + 8, sizeof(root_renderer_state));
    if (child_renderer_state != nullptr || root_renderer_state == nullptr) return true;

    std::string_view child_sid;
    if (!readLibcxxString(static_cast<const uint8_t*>(session) + g_loc.session_id_offset, child_sid)
            || child_sid.empty()) {
        return true;
    }

    // 1. Register each subframe preload script into child_session via Chromium's own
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

    // 2. Temporarily borrow root_session's renderer_originating_session_state (Page.2/=true, v8.0/)
    //    so DevToolsSession::AttachToAgent (called on the very next line in AttachInternal)
    //    deep-clones it into AttachDevToolsSession before CommitNavigation.
    std::memcpy(static_cast<uint8_t*>(child_cookie) + 8, &root_renderer_state, sizeof(root_renderer_state));

    g_pending.host = host;
    g_pending.child_session = session;
    g_pending.child_cookie = child_cookie;
    g_pending.flags = spec.flags;
    g_pending.child_session_id = std::string(child_sid);
    g_pending.record = std::move(record);
    return true;
}

extern "C" void getTitlePreHook(void* host) {
    finishPendingBorrow(host);
}

extern "C" void observerHostSeen(void* /*self*/, void* host) {
    patchHostVptr(host);
}

extern "C" void observerHostAttached(void* /*self*/, void* host) {
    finishPendingBorrow(host);
    patchHostVptr(host);
}

extern "C" void observerHostDestroyed(void* /*self*/, void* host) {
    if (g_pending.host == host) finishPendingBorrow(host);
    g_patched_hosts.erase(host);
}

struct PhdrSearch {
    uintptr_t base = 0;
    const Elf64_Phdr* phdr = nullptr;
    size_t phnum = 0;
    std::string build_id;
    bool found = false;
};

std::string extractBuildId(uintptr_t base, const Elf64_Phdr* phdr, size_t phnum) {
    for (size_t i = 0; i < phnum; ++i) {
        if (phdr[i].p_type != PT_NOTE) continue;
        const auto* p = reinterpret_cast<const uint8_t*>(base + phdr[i].p_vaddr);
        const auto* end = p + phdr[i].p_memsz;
        while (p + 12 <= end) {
            uint32_t namesz = 0, descsz = 0, type = 0;
            std::memcpy(&namesz, p, 4);
            std::memcpy(&descsz, p + 4, 4);
            std::memcpy(&type, p + 8, 4);
            const size_t name_off = 12;
            const size_t desc_off = name_off + ((namesz + 3u) & ~3u);
            const size_t next_off = desc_off + ((descsz + 3u) & ~3u);
            if (p + next_off > end) break;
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

int phdrCallback(struct dl_phdr_info* info, size_t /*size*/, void* data) {
    auto* search = static_cast<PhdrSearch*>(data);
    if (!info || !info->dlpi_name || !info->dlpi_phdr || !info->dlpi_phnum) return 0;
    const std::string_view name(info->dlpi_name);
    if (name.find("libchrome.so") == std::string_view::npos
            && name.find("libmonochrome") == std::string_view::npos
            && name.find("libtrichromelibrary") == std::string_view::npos) {
        return 0;
    }
    search->base = static_cast<uintptr_t>(info->dlpi_addr);
    search->phdr = info->dlpi_phdr;
    search->phnum = info->dlpi_phnum;
    search->build_id = extractBuildId(search->base, search->phdr, search->phnum);
    search->found = true;
    return 1;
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

// Background-safe: locates libchrome.so targets and allocates anonymous shadow pages.
extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativePrepare(JNIEnv* env, jclass) {
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        if (g_prepared) return env->NewStringUTF("prepared");
    }
    PhdrSearch search;
    dl_iterate_phdr(phdrCallback, &search);
    if (!search.found) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        g_status = "libchrome_not_loaded";
        return env->NewStringUTF(g_status.c_str());
    }

    Image image;
    if (!image.init(search.base, search.phdr, search.phnum)) {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        g_build_id = search.build_id;
        g_status = "invalid_elf_image";
        return env->NewStringUTF(g_status.c_str());
    }

    chromix::download::install(image, search.base, search.build_id);
    chromix::restore::locate(image, search.base, search.build_id);
    Located loc{};
    const LocateStatus ls = image.locate(loc);
    if (ls != LocateStatus::Found) {
        std::string msg = std::string("locate_failed:") + statusName(ls);
        __android_log_print(ANDROID_LOG_WARN, kTag, "locate failed: %s build=%s",
                            statusName(ls), search.build_id.c_str());
        std::lock_guard<std::mutex> lock(g_state_mutex);
        g_build_id = search.build_id;
        g_status = msg;
        return env->NewStringUTF(msg.c_str());
    }

    ShadowCallbacks cbs{};
    cbs.attach_session_hook = reinterpret_cast<uintptr_t>(&attachSessionHook);
    cbs.get_title_pre_hook = reinterpret_cast<uintptr_t>(&getTitlePreHook);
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
        std::lock_guard<std::mutex> lock(g_state_mutex);
        g_build_id = search.build_id;
        g_status = msg;
        return env->NewStringUTF(msg.c_str());
    }

    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        if (g_prepared) {
            shadow.release();
            return env->NewStringUTF("prepared");
        }
        g_loc = loc;
        g_shadow = shadow;
        g_lib_base = search.base;
        g_build_id = search.build_id;
        g_observer.vptr = g_shadow.observer_vtable;
        g_prepared = true;
        g_status = "prepared";
    }
    return env->NewStringUTF("prepared");
}

// Must run on BrowserThread::UI (Android main looper).
extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeActivateOnUiThread(JNIEnv* env, jclass) {
    if (g_installed) return env->NewStringUTF("installed");
    bool ready = false;
    {
        std::lock_guard<std::mutex> lock(g_state_mutex);
        ready = g_prepared;
    }
    if (!ready) return env->NewStringUTF("not_prepared");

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
    return env->NewStringUTF("installed");
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeUpdateRoot(JNIEnv* env, jclass,
                                                                 jstring jsecret,
                                                                 jobjectArray jkeys,
                                                                 jobjectArray jsources,
                                                                 jobjectArray jworlds,
                                                                 jint jflags) {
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

extern "C" JNIEXPORT void JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeRemoveRoot(JNIEnv* env, jclass, jstring jsecret) {
    const std::string secret = jstringToStd(env, jsecret);
    if (secret.empty()) return;
    std::lock_guard<std::mutex> lock(g_state_mutex);
    g_roots.erase(secret);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeTakeInherited(JNIEnv* env, jclass, jstring jsid) {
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
        jstring v = env->NewStringUTF(rec.registrations[i].second.c_str());
        env->SetObjectArrayElement(arr, static_cast<jsize>(i * 2), k);
        env->SetObjectArrayElement(arr, static_cast<jsize>(i * 2 + 1), v);
        env->DeleteLocalRef(k);
        env->DeleteLocalRef(v);
    }
    return arr;
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeStatus(JNIEnv* env, jclass) {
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
    return env->NewStringUTF(out.c_str());
}
