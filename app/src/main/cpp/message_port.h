// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

// Android stable 159.0.8154.107. Only the WebContents call that transfers our
// temporary endpoint may address a child. Chrome retains origin checks and ownership.
#include <unistd.h>
#include <sys/syscall.h>

namespace chromix::ports {
using Dispatch = void(*)(void*, const void*, const void*, const void*, void*);
struct Route {
    void* main;
    void* target;
    bool delivered = false;
};
thread_local Route* in_flight = nullptr;
std::atomic<uintptr_t> checked_entry{};
void* previous_dispatch = nullptr;

void prepare(const devtools::Image& image, uintptr_t base, const std::string& id, bool stable) {
#if defined(__aarch64__)
    if (!stable || verified::checkAbi(image,base) || id!="1291ae5a10324018e84b8c302bb0bef26c29a813") return;
    struct Instruction { uintptr_t address; uint32_t word; };
    constexpr Instruction expected[] = {
        {0x73fe348,0xf9400660},{0x73fdd90,0xf9400668},
        {0x2718958,0x943ca15e},{0x3640ed0,0xd503233f},{0x3640f08,0xaa0003f3},
        {0x3641140,0xf940ba73},{0x364117c,0xaa1303e0},{0x3641188,0x94043702},
        {0x374ed90,0xd503233f},{0x374ed94,0xa9bc7bfd},{0x374ed98,0xa9015ffc},
        {0x374ed9c,0x910003fd},{0x374edb0,0xb9415081},{0x374edc0,0xaa0003f6},
        {0x374edd4,0xf944eec8},{0x374ee30,0x97e89e00}
    };
    for (auto spec : expected)
        if (!image.contains(base+spec.address,4,PF_R|PF_X) || image.word(base+spec.address)!=spec.word) return;
    checked_entry.store(base+0x374ed90,std::memory_order_release);
#endif
}

void dispatchMessage(void* frame, const void* src_frame, const void* src, const void* dst, void* msg) {
    // Check the caller as well as the UI-thread dynamic scope of our own WebContents call.
    auto* route=in_flight;
    auto caller=reinterpret_cast<uintptr_t>(__builtin_extract_return_addr(__builtin_return_address(0)));
    if (route && !route->delivered && frame==route->main && !src && dst && msg &&
            caller==checked_entry.load(std::memory_order_acquire)-0x374ed90+0x364118c) {
        frame=route->target;
        route->delivered=true;
        in_flight=nullptr;
    }
    auto forward=reinterpret_cast<Dispatch>(__atomic_load_n(&previous_dispatch,__ATOMIC_ACQUIRE));
    if (forward) forward(frame,src_frame,src,dst,msg);
}

// RenderFrameHostAndroid owns the native association. These values only exist
// during the synchronous browser UI call. Chrome retains ownership of the message.
void* nativeFrame(JNIEnv* env,jobject jframe,jmethodID getPtr) {
    auto address=static_cast<uintptr_t>(env->CallLongMethod(jframe,getPtr));
    if (env->ExceptionCheck() || !address || (address&7))return nullptr;
    if (address > UINTPTR_MAX - 16) return nullptr;
    void* ptr=nullptr;
    std::memcpy(&ptr,reinterpret_cast<void*>(address+8),sizeof(ptr));
    return (reinterpret_cast<uintptr_t>(ptr) & 7) == 0 ? ptr : nullptr;
}
}
extern "C" JNIEXPORT jint JNICALL
Java_io_github_chromix_host_ChromeMessagePort_sendToFrame(JNIEnv* env,jclass,jobject wc,jobject root,jobject chosen,
    jobject payload,jstring source,jstring origin,jobjectArray array) {
    using namespace chromix::ports;
    if(in_flight || syscall(SYS_gettid)!=getpid() || !root || !chosen || !wc || !origin ||
       !array || env->GetArrayLength(array)!=1 || env->IsSameObject(root,chosen))return 1;
    auto entry=checked_entry.load(std::memory_order_acquire);
    if (!entry || !native_hook)return 2;
    auto frameClass=env->GetObjectClass(root);
    if(!frameClass)return 3;
    auto get=env->GetMethodID(frameClass,"getNativePointer","()J");
    if(!get || !env->IsInstanceOf(chosen,frameClass))return 3;
    auto wcClass=env->GetObjectClass(wc);
    if(!wcClass)return 4;
    auto post=env->GetMethodID(wcClass,"W2","(Lorg/chromium/content_public/browser/MessagePayload;Ljava/lang/String;Ljava/lang/String;[Lorg/chromium/content_public/browser/MessagePort;)V");
    if(!post)return 4;
    auto* main=nativeFrame(env,root,get);
    if(!main)return 5;
    auto* child=nativeFrame(env,chosen,get);
    if(!child || main==child || std::memcmp(main,child,sizeof(void*)))return 6;
    static bool installed=false;
    if (!installed) {
        if (native_hook(reinterpret_cast<void*>(entry),reinterpret_cast<void*>(dispatchMessage),&previous_dispatch)!=0 ||
            !__atomic_load_n(&previous_dispatch,__ATOMIC_ACQUIRE))return 7;
        installed=true;
    }
    Route once{main,child};
    in_flight=&once;
    env->CallVoidMethod(wc,post,payload,source,origin,array);
    in_flight=nullptr;
    return once.delivered && !env->ExceptionCheck()?0:8;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_chromix_host_ChromeMessagePort_supported(JNIEnv*, jclass) {
    return chromix::ports::checked_entry.load(std::memory_order_acquire) != 0;
}
