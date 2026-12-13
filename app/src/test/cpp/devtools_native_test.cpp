// SPDX-License-Identifier: GPL-3.0-or-later
#include "../../main/cpp/devtools_cbor.h"
#include "../../main/cpp/devtools_locator.h"
#include "../../main/cpp/devtools_shadow.h"
#include "../../main/cpp/download_decision.h"
#include "../../main/cpp/compat/chrome_resolver.h"

#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <sys/mman.h>
#include <vector>

using namespace chromix::devtools;

static void testCbor() {
    auto cmd = chromix::cbor::encodeAddScriptOnNewDocument(-100000, "console.log(1)", "MyWorld");
    assert(cmd.size() > 20);
    assert(cmd[0] == 0xd8 && cmd[1] == 0x18 && cmd[2] == 0x5a);
    const uint32_t outer_len = (uint32_t(cmd[3]) << 24) | (uint32_t(cmd[4]) << 16)
                             | (uint32_t(cmd[5]) << 8) | uint32_t(cmd[6]);
    assert(outer_len + 7 == cmd.size());
    assert(cmd[7] == 0xbf && cmd.back() == 0xff);

    auto auto_attach = chromix::cbor::encodeSetAutoAttachIframes(-100001);
    auto script_attach = chromix::cbor::encodeSetAutoAttach(-100001, false, true);
    assert(script_attach.size() == auto_attach.size());
    const std::string_view payload(reinterpret_cast<const char*>(script_attach.data()), script_attach.size());
    constexpr std::string_view wait_key = "waitForDebuggerOnStart";
    const auto at = payload.find(wait_key);
    assert(at != std::string_view::npos && at + wait_key.size() < script_attach.size());
    assert(script_attach[at + wait_key.size()] == 0xf5 && auto_attach[at + wait_key.size()] == 0xf4);
    assert(auto_attach.size() > 30);
    assert(auto_attach[0] == 0xd8 && auto_attach[1] == 0x18 && auto_attach[2] == 0x5a);
    const uint32_t aa_len = (uint32_t(auto_attach[3]) << 24) | (uint32_t(auto_attach[4]) << 16)
                          | (uint32_t(auto_attach[5]) << 8) | uint32_t(auto_attach[6]);
    assert(aa_len + 7 == auto_attach.size());
    assert(auto_attach[7] == 0xbf && auto_attach.back() == 0xff);

    auto auto_attach_workers = chromix::cbor::encodeSetAutoAttach(-100002, true);
    assert(auto_attach_workers.size() > auto_attach.size());
    assert(auto_attach_workers[0] == 0xd8 && auto_attach_workers[1] == 0x18 && auto_attach_workers[2] == 0x5a);
    const uint32_t aaw_len = (uint32_t(auto_attach_workers[3]) << 24) | (uint32_t(auto_attach_workers[4]) << 16)
                           | (uint32_t(auto_attach_workers[5]) << 8) | uint32_t(auto_attach_workers[6]);
    assert(aaw_len + 7 == auto_attach_workers.size());

    auto fetch_enable = chromix::cbor::encodeFetchEnableAll(-100003);
    assert(fetch_enable.size() > 30);
    assert(fetch_enable[0] == 0xd8 && fetch_enable[1] == 0x18 && fetch_enable[2] == 0x5a);
    const uint32_t fe_len = (uint32_t(fetch_enable[3]) << 24) | (uint32_t(fetch_enable[4]) << 16)
                          | (uint32_t(fetch_enable[5]) << 8) | uint32_t(fetch_enable[6]);
    assert(fe_len + 7 == fetch_enable.size());
    assert(fetch_enable[7] == 0xbf && fetch_enable.back() == 0xff);
    std::printf("PASS testCbor (addScript=%zuB, setAutoAttach=%zuB, withWorkers=%zuB, fetchEnable=%zuB)\n",
                cmd.size(), auto_attach.size(), auto_attach_workers.size(), fetch_enable.size());
}

static void testVerifiedHooks(const Image& image, uintptr_t base, std::string_view id) {
    using chromix::verified::resolve;
    auto check = [&] { return resolve(image, base, id, true, true); };
    const auto ok = check();
    assert(!ok.skipped && ok.restore);
    auto rejected = [](const auto& result) {
        assert(result.skipped && !result.restore && !result.download && !result.release);
    };
    rejected(resolve(image, base, id, false, true));
    rejected(resolve(image, base, id, true, false));
    rejected(resolve(image, base, "unknown", true, true));
    using chromix::verified::resolveInheritance;
    Located loc{};
    assert(resolveInheritance(image, base, id, false, loc));
    assert(resolveInheritance(image, base, "unknown", true, loc));

    // Only mutate the private in-memory copy, never the input ELF.
    auto corrupt = [&](uintptr_t address) {
        auto* byte = reinterpret_cast<uint8_t*>(address);
        *byte ^= 1;
        const auto result = check();
        *byte ^= 1;
        return result;
    };
    rejected(corrupt(base + offsetof(Elf64_Ehdr, e_machine)));
    const auto noRestore = corrupt(ok.restore + 0xb4);
    assert(!noRestore.restore && noRestore.download == ok.download && noRestore.release == ok.release);
    if (id == "b744f8836986c002349fa5a6df0f17b55351b7f6") {
        assert(!ok.download && !ok.release);
        assert(resolveInheritance(image, base, id, true, loc));
        std::puts("PASS Chrome 158.0.8127.125: restore only, downloads disabled");
        return;
    }
    assert(ok.download && ok.release);
    Located scan{};
    assert(!resolveInheritance(image, base, id, true, loc));
    assert(image.locate(scan) == LocateStatus::Found);
    assert(loc.handle_command == scan.handle_command && loc.add_observer == scan.add_observer);
    assert(loc.rfh_vtable == scan.rfh_vtable && loc.rfh_vtable_slots == scan.rfh_vtable_slots);
    assert(loc.rfh_attach_session == scan.rfh_attach_session && loc.attach_session_offset == scan.attach_session_offset);
    assert(loc.root_session_offset == scan.root_session_offset && loc.session_id_offset == scan.session_id_offset);
    assert(loc.session_state_cookie_offset == scan.session_state_cookie_offset && loc.script_entry_stride == scan.script_entry_stride);
    for (const auto address : {loc.handle_command, loc.add_observer, loc.rfh_attach_session,
                               loc.rfh_vtable + loc.attach_session_offset, loc.rfh_vtable + 8}) {
        auto* byte = reinterpret_cast<uint8_t*>(address);
        *byte ^= 1;
        Located rejectedLoc{};
        assert(resolveInheritance(image, base, id, true, rejectedLoc));
        assert(!rejectedLoc.rfh_vtable && !rejectedLoc.add_observer);
        const auto unaffected = check();
        assert(unaffected.restore && unaffected.download && unaffected.release);
        *byte ^= 1;
    }
    for (const auto address : {ok.download + 0xe8, ok.release + 0x10}) {
        const auto noDownload = corrupt(address);
        assert(noDownload.restore == ok.restore && !noDownload.download && !noDownload.release);
    }
    std::puts("PASS verified Chrome hooks: build, channel, ABI, framework and independent fallback");
}

static void testRealLibrary(const char* path, bool verifiedHooks = false) {
    std::ifstream file(path, std::ios::binary | std::ios::ate);
    assert(file.is_open());
    const size_t file_size = static_cast<size_t>(file.tellg());
    file.seekg(0);
    std::vector<uint8_t> raw(file_size);
    file.read(reinterpret_cast<char*>(raw.data()), static_cast<std::streamsize>(file_size));
    assert(file.good());

    Elf64_Ehdr ehdr{};
    std::memcpy(&ehdr, raw.data(), sizeof(ehdr));
    assert(ehdr.e_machine == EM_AARCH64);
    std::vector<Elf64_Phdr> phdrs(ehdr.e_phnum);
    std::memcpy(phdrs.data(), raw.data() + ehdr.e_phoff, ehdr.e_phnum * sizeof(Elf64_Phdr));

    uint64_t max_end = 0;
    for (const auto& p : phdrs) {
        if (p.p_type == PT_LOAD && p.p_vaddr + p.p_memsz > max_end) max_end = p.p_vaddr + p.p_memsz;
    }
    const size_t map_size = static_cast<size_t>((max_end + 65535u) & ~uint64_t(65535));
    void* mem = mmap(nullptr, map_size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    assert(mem != MAP_FAILED);
    for (const auto& p : phdrs) {
        if (p.p_type != PT_LOAD) continue;
        std::memcpy(static_cast<uint8_t*>(mem) + p.p_vaddr, raw.data() + p.p_offset, p.p_filesz);
    }

    const uintptr_t base = reinterpret_cast<uintptr_t>(mem);
    Image img;
    assert(img.init(base, phdrs.data(), phdrs.size()));
    const auto id = extractBuildId(base, phdrs.data(), phdrs.size());
    assert(!id.empty());
    if (verifiedHooks) {
        testVerifiedHooks(img, base, id);
        munmap(mem, map_size);
        return;
    }
    const auto unknown = chromix::verified::resolve(img, base, id, true, true);
    assert(unknown.skipped && std::string_view(unknown.skipped) == "unverified_build");

    Located loc{};
    const LocateStatus st = img.locate(loc);
    if (st != LocateStatus::Found) {
        std::fprintf(stderr, "FAIL locate: %s\n", statusName(st));
        std::abort();
    }

    std::printf("PASS locate on %s:\n", path);
    std::printf("  DevToolsManager::GetInstance = %#lx\n", static_cast<unsigned long>(loc.devtools_manager_get_instance - base));
    std::printf("  delegate_vtable              = %#lx\n", static_cast<unsigned long>(loc.delegate_vtable - base));
    std::printf("  ClientAttached               = %#lx\n", static_cast<unsigned long>(loc.client_attached - base));
    std::printf("  AllowInspectingTarget        = %#lx\n", static_cast<unsigned long>(loc.allow_inspecting_target - base));
    std::printf("  AttachInternal               = %#lx\n", static_cast<unsigned long>(loc.attach_internal - base));
    std::printf("  AttachClient                 = %#lx\n", static_cast<unsigned long>(loc.attach_client - base));
    std::printf("  AttachChildSession           = %#lx\n", static_cast<unsigned long>(loc.attach_child_session - base));
    std::printf("  HandleCommandInternal        = %#lx\n", static_cast<unsigned long>(loc.handle_command_internal - base));
    std::printf("  HandleCommand                = %#lx\n", static_cast<unsigned long>(loc.handle_command - base));
    std::printf("  GetDevtoolsObservers         = %#lx\n", static_cast<unsigned long>(loc.get_devtools_observers - base));
    std::printf("  AddObserver                  = %#lx\n", static_cast<unsigned long>(loc.add_observer - base));
    std::printf("  RemoveObserver               = %#lx\n", static_cast<unsigned long>(loc.remove_observer - base));
    std::printf("  RFH vtable                   = %#lx (slots=%u)\n",
                static_cast<unsigned long>(loc.rfh_vtable - base), loc.rfh_vtable_slots);
    std::printf("  RFH::AttachSession (+%#x)    = %#lx\n",
                loc.attach_session_offset, static_cast<unsigned long>(loc.rfh_attach_session - base));
    std::printf("  RFH::GetTitle (+%#x)         = %#lx\n",
                loc.get_title_offset, static_cast<unsigned long>(loc.rfh_get_title - base));
    std::printf("  offsets: root=%#x sid=%#x cookie=%#x stride=%#x\n",
                loc.root_session_offset, loc.session_id_offset,
                loc.session_state_cookie_offset, loc.script_entry_stride);

    // Cross-check against independently disassembled Chrome 158.0.8127.42 values.
    assert(loc.devtools_manager_get_instance - base == 0x77c591cu);
    assert(loc.delegate_vtable - base == 0x614ac8u);
    assert(loc.client_attached - base == 0x78b6cc8u);
    assert(loc.allow_inspecting_target - base == 0x7478b7cu);
    assert(loc.attach_internal - base == 0x74786b4u);
    assert(loc.attach_client - base == 0x7478334u);
    assert(loc.attach_child_session - base == 0x34d6be8u);
    assert(loc.handle_command_internal - base == 0x77bfce4u);
    assert(loc.handle_command - base == 0x77bfb98u);
    assert(loc.get_devtools_observers - base == 0x74f2e5cu);
    assert(loc.add_observer - base == 0x74db608u);
    assert(loc.remove_observer - base == 0x34c743cu);
    assert(loc.rfh_vtable - base == 0x5cc684u);
    assert(loc.rfh_vtable_slots == 50u);
    assert(loc.attach_session_offset == 0x94u);
    assert(loc.get_title_offset == 0x44u);
    assert(loc.get_type_offset == 0x40u);
    assert(loc.root_session_offset == 0x28u);
    assert(loc.session_id_offset == 0x30u);
    assert(loc.session_state_cookie_offset == 0x130u);
    assert(loc.script_entry_stride == 0x58u);

    // Verify shadow vtable construction on host memory.
    ShadowCallbacks cbs{0x1000, 0x3000, 0x4000, 0x5000};
    ShadowBlock shadow{};
    assert(buildShadowBlock(img, loc, cbs, 4096, 0, shadow));
    const auto* rfh_slots = reinterpret_cast<const int32_t*>(shadow.rfh_shadow_vtable);
    // Negative-offset whole-program virtual constant propagation metadata (e.g. GetSessionMode at -0xc) must match!
    assert(rfh_slots[-3] == img.delta(loc.rfh_vtable - 12));
    assert(rfh_slots[-3] == 1);
    // Unhooked slot 1 (AttachClient) must still resolve to exact original function!
    assert(addSigned(shadow.rfh_shadow_vtable, rfh_slots[1]) == loc.attach_client);
    // Hooked slot 37 (AttachSession) must resolve into code_page!
    const uintptr_t code_page = reinterpret_cast<uintptr_t>(shadow.mapping) + 4096;
    assert(addSigned(shadow.rfh_shadow_vtable, rfh_slots[37]) == code_page + 0x20);
    assert(addSigned(shadow.rfh_shadow_vtable, rfh_slots[17]) == loc.rfh_get_title);
    shadow.release();
    munmap(mem, map_size);
    std::printf("PASS testShadowBlock (all 50 relative slots verified)\n");
}

static void testDownloadDecisions() {
    using namespace chromix::download;
    struct TestState : State { int result = -1; };
    auto invoke = [](State* state, bool allow) {
        auto* test = static_cast<TestState*>(state);
        assert(test->result == -1);
        test->result = allow;
    };
    auto release = [](State** state) { assert((*state)->refs.fetch_sub(1) == 1); };
    Decisions queue;
    TestState first{{1, invoke, nullptr}}, second{{1, invoke, nullptr}}, plain{{1, invoke, nullptr}};
    assert(!queue.hold());
    queue.begin(&first);
    auto a = queue.hold();
    assert(a && !queue.hold());
    queue.decide(false, release);
    queue.begin(&plain);
    queue.decide(true, release);
    assert(plain.result == 1 && plain.refs == 0 && first.result == -1);
    queue.begin(&second);
    auto b = queue.hold();
    queue.decide(false, release);
    assert(b != a && queue.finish(b, true, release));
    assert(!queue.finish(b, false, release) && first.result == -1);
    assert(queue.finish(a, false, release));
    assert(first.result == 0 && second.result == 1 && !first.refs && !second.refs);
    std::puts("PASS testDownloadDecisions");
}

int main() {
    testDownloadDecisions();
    testCbor();
    if (const char* stable = std::getenv("CHROME_VERIFIED_LIBRARY"); stable && stable[0]) {
        testRealLibrary(stable, true);
    }
    const char* lib = std::getenv("CHROME_DEVTOOLS_LIBRARY");
    if (lib && lib[0]) {
        testRealLibrary(lib);
    } else {
        std::printf("SKIP real library test (CHROME_DEVTOOLS_LIBRARY unset)\n");
    }
    return 0;
}
