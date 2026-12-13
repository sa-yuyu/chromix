// SPDX-License-Identifier: GPL-3.0-or-later
#include "native_features.h"
#include "devtools_locator.h"
#include "compat/chrome_resolver.h"

#include <android/log.h>
#include <link.h>

using namespace chromix;

using OnLibraryLoaded = void (*)(const char*, void*);
struct NativeEntries {
    uint32_t version;
    NativeHook hook;
    int (*unhook)(void*);
};
static decltype(NativeEntries::hook) native_hook;
extern "C" JNIEXPORT OnLibraryLoaded native_init(const NativeEntries* entries) {
    if (entries && entries->version == 2) native_hook = entries->hook;
    return nullptr;
}

namespace {
using namespace chromix::devtools;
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
    search->build_id = extractBuildId(search->base, search->phdr, search->phnum);
    search->found = true;
    return 1;
}

std::string prepare(bool stable) {
    if (inheritance::prepared()) return "prepared";
    PhdrSearch search;
    dl_iterate_phdr(phdrCallback, &search);
    if (!search.found) return inheritance::unavailable({}, "libchrome_not_loaded");
    Image image;
    if (!image.init(search.base, search.phdr, search.phnum)) {
        return inheritance::unavailable(search.build_id, "invalid_elf_image");
    }
    const auto targets = verified::resolve(image, search.base, search.build_id, stable, native_hook != nullptr);
    if (targets.skipped) {
        __android_log_print(ANDROID_LOG_INFO, "ChromixDevTools", "restore/download skipped: %s build=%s",
                            targets.skipped, search.build_id.c_str());
    } else {
        restore::prepare(targets.restore);
        download::prepare(targets.download, targets.release);
    }
    return inheritance::prepare(image, search.base, search.build_id, stable);
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativePrepare(JNIEnv* env, jclass, jboolean stable) {
    return env->NewStringUTF(prepare(stable).c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeActivateOnUiThread(JNIEnv* env, jclass) {
    download::activateOnUiThread(native_hook);
    return env->NewStringUTF(inheritance::activateOnUiThread().c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_beginRestore(JNIEnv*, jclass) {
    return restore::begin(native_hook);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_restoreHeld(JNIEnv*, jclass, jboolean release) {
    return restore::held(release);
}

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeHoldDownload(JNIEnv*, jclass) {
    return download::hold();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_finishDownload(JNIEnv*, jclass, jlong id, jboolean allow) {
    return download::finish(id, allow);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_chromix_host_NativeDevToolsBridge_nativeUpdateRoot(JNIEnv* env, jclass,
                                                                 jstring jsecret,
                                                                 jobjectArray jkeys,
                                                                 jobjectArray jsources,
                                                                 jobjectArray jworlds,
                                                                 jint jflags) {
    inheritance::updateRoot(env, jsecret, jkeys, jsources, jworlds, jflags);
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
