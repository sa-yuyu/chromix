// SPDX-License-Identifier: GPL-3.0-or-later
#include "native_features.h"
#include "devtools_locator.h"
#include "compat/chrome_resolver.h"
#include "compat/service_callback.h"
#include "service_hook.h"

#include <android/log.h>
#include <atomic>
#include <link.h>
#include <mutex>

using namespace chromix;

using OnLibraryLoaded = void (*)(const char*, void*);
struct NativeEntries {
    uint32_t version;
    NativeHook hook;
    int (*unhook)(void*);
};
static decltype(NativeEntries::hook) native_hook;
#include "message_port.h"
extern "C" JNIEXPORT OnLibraryLoaded native_init(const NativeEntries* entries) {
    if (entries && entries->version == 2) native_hook = entries->hook;
    return nullptr;
}

namespace {
using namespace chromix::devtools;
std::atomic<const char*> restore_status{"not_prepared"}, download_status{"not_prepared"};
std::mutex prepare_mutex;
bool inline_resolved = false;
bool inheritance_resolved = false;
std::string inheritance_result;
struct PhdrSearch {
    uintptr_t base = 0;
    const Elf64_Phdr* phdr = nullptr;
    size_t phnum = 0;
    std::string build_id;
    bool found = false;
};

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
    search->found = true;
    return 1;
}

std::string prepare(bool supported_host, int chrome_major, const std::string& cache_path, bool watch_service) {
    std::lock_guard<std::mutex> lock(prepare_mutex);
    if (inline_resolved && !watch_service && !inheritance_resolved) return "disabled";
    if (inline_resolved && inheritance_resolved) {
        return inheritance::prepared() ? "prepared" : inheritance_result;
    }
    PhdrSearch search;
    dl_iterate_phdr(phdrCallback, &search);
    if (!search.found) {
        if (!inline_resolved) restore_status = download_status = "libchrome_not_loaded";
        return inheritance_resolved ? inheritance_result : inheritance::unavailable({}, "libchrome_not_loaded");
    }
    Image image;
    if (!image.init(search.base, search.phdr, search.phnum)) {
        if (!inline_resolved) restore_status = download_status = "invalid_elf_image";
        return inheritance_resolved ? inheritance_result : inheritance::unavailable(search.build_id, "invalid_elf_image");
    }
    search.build_id = extractBuildId(search.base, search.phdr, search.phnum);

    verified::LocatorCacheSession cache(cache_path, search.build_id, chrome_major, supported_host);
    // Service startup and child-frame inheritance have the same consumers.
    cache.preserveUnscanned(inline_resolved, watch_service);
    bool dl_hit = false;
    bool inh_hit = false;

    if (!inline_resolved) {
        inline_resolved = true;
        if (watch_service) {
            const auto callback = !supported_host ? verified::ServiceCallback{0, "unsupported_host"}
                    : !native_hook ? verified::ServiceCallback{0, "hook_unavailable"}
                    : verified::serviceCallback(image, search.base, search.build_id, chrome_major, cache.current());
            service::entry = callback.entry;
            service::status = callback.status;
            __android_log_print(ANDROID_LOG_INFO, "ChromixDevTools", "service callback=%s", callback.status);
        }
        cache.service(search.base, service::entry.load(), watch_service);
        const auto targets = verified::resolve(
                image, search.base, search.build_id, supported_host, native_hook != nullptr,
                chrome_major, cache.current(), cache.update(), &dl_hit);
        ports::prepare(targets.frame_port);
        if (std::string_view(restore_status.load()) != "installed_dynamic") {
            restore::prepare(targets.restore);
            restore_status = targets.restore_error ? targets.restore_error : "prepared_dynamic";
        }
        if (std::string_view(download_status.load()) != "installed") {
            download::prepare(targets.download, targets.release);
            download_status = targets.download && targets.release
                    ? "prepared"
                    : (targets.download_error ? targets.download_error : "download_signature_mismatch");
        }
        __android_log_print(ANDROID_LOG_INFO, "ChromixDevTools",
                            "inline prepared restore=%s download=%s build=%s major=%d cache=%s framePort=%s"
                            " restoreCache=%s framePortCache=%s",
                            restore_status.load(), download_status.load(), search.build_id.c_str(),
                            chrome_major, dl_hit ? "hit" : (cache.current() ? "stale" : "miss"),
                            targets.frame_port.dispatch ? "located" : "unavailable",
                            targets.restore_cached ? "hit" : "miss", targets.frame_port_cached ? "hit" : "miss");
    }
    if (watch_service && !inheritance_resolved) {
        inheritance_result = inheritance::prepare(
                image, search.base, search.build_id, supported_host, chrome_major, cache.current(), cache.update(), &inh_hit);
        inheritance_resolved = true;
    }
    if (!cache.commit()) {
        __android_log_print(ANDROID_LOG_WARN, "ChromixDevTools", "locator cache update failed");
    }
    return inheritance_resolved ? inheritance_result : "disabled";
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativePrepare(
        JNIEnv* env, jclass, jboolean supported_host, jint chrome_major, jstring jcache_path, jboolean watch_service) {
    std::string cache_path;
    if (jcache_path) {
        const char* chars = env->GetStringUTFChars(jcache_path, nullptr);
        if (chars) {
            cache_path.assign(chars);
            env->ReleaseStringUTFChars(jcache_path, chars);
        } else if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }
    return env->NewStringUTF(prepare(supported_host, chrome_major, cache_path, watch_service).c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeWatchService(JNIEnv* env, jclass cls) {
    if (service::entry.load()) {
        service::status = service::install(env, cls, native_hook)
                ? (std::string_view(service::status.load()) == "cached" ? "installed_cached" : "installed_dynamic")
                : "install_failed";
    }
    return env->NewStringUTF(service::status.load());
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeInlineStatus(JNIEnv* env, jclass, jboolean download) {
    return env->NewStringUTF(download ? download_status.load() : restore_status.load());
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeActivateDownload(JNIEnv* env, jclass) {
    if (std::string_view(download_status.load()) == "prepared") {
        download_status = download::activateOnUiThread(native_hook);
    }
    return env->NewStringUTF(download_status.load());
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeDetectPageField(JNIEnv*, jclass) {
    inheritance::detectPageField(native_hook);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeActivateOnUiThread(JNIEnv* env, jclass) {
    return env->NewStringUTF(inheritance::activateOnUiThread().c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeBeginRestore(JNIEnv*, jclass) {
    const std::string_view cur(restore_status.load());
    const bool armed = restore::begin(native_hook);
    if (armed) restore_status = "installed_dynamic";
    else if (cur == "prepared_dynamic") restore_status = "install_failed";
    return armed;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeRestoreHeld(JNIEnv*, jclass, jboolean release) {
    return restore::held(release);
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeHoldDownload(JNIEnv*, jclass) {
    return download::hold();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeFinishDownload(JNIEnv*, jclass, jlong id, jboolean allow) {
    return download::finish(id, allow);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeUpdateRoot(JNIEnv* env, jclass,
                                                                 jstring jsecret,
                                                                 jobjectArray jkeys,
                                                                 jobjectArray jworlds,
                                                                 jintArray jchunk_counts,
                                                                 jobjectArray jchunk_blob_keys,
                                                                 jobjectArray jchunk_bytes,
                                                                 jint jflags) {
    return inheritance::updateRoot(
            env, jsecret, jkeys, jworlds, jchunk_counts, jchunk_blob_keys, jchunk_bytes, jflags)
            ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeRemoveRoot(JNIEnv* env, jclass, jstring jsecret) {
    inheritance::removeRoot(env, jsecret);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeTakeInherited(JNIEnv* env, jclass, jstring jsid) {
    return inheritance::takeInherited(env, jsid);
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeStatus(JNIEnv* env, jclass) {
    return env->NewStringUTF(inheritance::status().c_str());
}
