// SPDX-License-Identifier: GPL-3.0-or-later
#include "../../main/cpp/devtools_cbor.h"
#include "../../main/cpp/devtools_locator.h"
#include "../../main/cpp/devtools_shadow.h"
#include "../../main/cpp/download_decision.h"
#include "../../main/cpp/inheritance_jni.h"
#include "../../main/cpp/compat/chrome_resolver.h"
#include "../../main/cpp/compat/service_callback.h"
#include "../../main/cpp/page_restore.h"

#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <string>
#include <sys/mman.h>
#include <thread>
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

enum class LibraryMode { UnverifiedWithLocate, Verified, DynamicRestoreOnly };

static void assertDynamicRestoreRejections(const Image& image, uintptr_t restoreAddr) {
    auto* prologue = reinterpret_cast<uint32_t*>(restoreAddr);
    const uint32_t savedPrologue = *prologue;
    *prologue = 0x14000001u;
    const auto badPrologue = chromix::verified::resolve(image, image.bias, "unknown", true, true);
    *prologue = savedPrologue;
    assert(!badPrologue.restore
           && badPrologue.restore_error && std::string_view(badPrologue.restore_error) == "restore_not_found");


    const uintptr_t metricStr = image.findUniqueString("Navigation.LoadIfNecessaryType");
    assert(metricStr);
    auto* metricByte = reinterpret_cast<uint8_t*>(metricStr);
    *metricByte ^= 1;
    const auto missingStr = chromix::verified::resolve(image, image.bias, "unknown", true, true);
    *metricByte ^= 1;
    assert(!missingStr.restore
           && missingStr.restore_error && std::string_view(missingStr.restore_error) == "restore_not_found");
}

static void testPageField() {
    using namespace chromix::page_restore;
    using namespace chromix::inheritance;
    auto command = [](std::string_view name) {
        using namespace chromix::cbor;
        std::vector<uint8_t> buf;
        Envelope env(buf, 0xbf);
        encodeString8("id", buf);
        encodeInt32(1234, buf);
        encodeString8("method", buf);
        encodeString8(name, buf);
        assert(env.finish());
        return std::string(reinterpret_cast<const char*>(buf.data()), buf.size());
    };
    auto enable = command("Page.enable");
    assert(sampleForCommand(enable) == Sample::Before);
    assert(sampleForCommand(command("Page.getFrameTree")) == Sample::After);
    assert(sampleForCommand(command("Page.enableX")) == Sample::None);
    assert(sampleForCommand(command("Page.disable")) == Sample::None);
    for (size_t n = 0; n < enable.size(); ++n)
        assert(sampleForCommand(std::string_view(enable).substr(0, n)) == Sample::None);
    PageField field;
    field.observe(Sample::After, {4, true}, {});
    assert(field.error);
    auto pair = [&](Snapshot before, Snapshot after, std::string_view expected = {}) {
        field.observe(Sample::Before, before, expected);
        assert(field.error && field.key.empty());
        field.observe(Sample::After, after, expected);
    };
    pair({16,true}, {20,true});
    assert(!field.error && field.key == "Page.2/");
    pair({16,true}, {16 | (1ULL<<32),true});
    assert(!field.error && field.key == "Page.32/");
    pair({0,true}, {12,true});
    assert(field.error && field.key.empty());
    pair({4,true}, {4,true});
    assert(field.error);
    pair({16,true}, {4,true});
    assert(field.error);
    pair({}, {4,true});
    assert(field.error);
    pair({0,true}, {});
    assert(field.error);
    pair({0,true}, {16,true}, "Page.2/");
    assert(field.error);
    uint8_t value=0xf5;
    Entry item{};
    item.present=1;
    item.value={&value,1,1};
    VectorView map{reinterpret_cast<uint8_t*>(&item),1,1};
    void* cookie[]={nullptr,&map};
    for (auto k : {"Page.01/", "Page./", "Page.64/", "Page.A/", "Page.3/x"}) {
        std::memcpy(item.key,k,std::strlen(k)+1);
        item.key[23]=std::strlen(k);
        assert(!snapshot(cookie,8).valid);
    }
    std::memcpy(item.key,"Page.63/",9);
    item.key[23]=8;
    assert(snapshot(cookie,8).fields == (1ULL<<63));
    value=0xf4;
    assert(!snapshot(cookie,8).valid);
    map={};
    assert(snapshot(cookie,8).valid);
    cookie[1]=nullptr;
    assert(!snapshot(cookie,8).valid);

    InheritanceCache cache;
    cache.updateRoot({"a",3,{}});
    cache.updateRoot({"b",3,{}});
    cache.updateRoot({"script",0,{}});
    assert(!cache.observePage("script",Sample::Before,{0,true},{}));
    assert(!cache.wantsPageSample("a", Sample::After));
    assert(cache.observePage("a",Sample::Before,{16,true},{}));
    assert(cache.wantsPageSample("a", Sample::After));
    assert(cache.observePage("b",Sample::Before,{0,true},{}));
    cache.updateRoot({"a",7,{}});
    assert(cache.observePage("a",Sample::After,{20,true},{}));
    assert(!cache.wantsPageSample("a", Sample::After));
    cache.removeRoot("b");
    assert(!cache.observePage("b",Sample::After,{4,true},{}));
    RootSpec result;
    assert(cache.findRoot("a",result) && !result.page.error && result.page.key=="Page.2/");
    cache.removeRoot("a");
    cache.updateRoot({"a",3,{}});
    assert(cache.findRoot("a",result) && result.page.error);
    std::puts("PASS Page command samples, dynamic fields, ambiguity and root isolation");
}

static void testPageRestore() {
    using namespace chromix::page_restore;
    using chromix::verified::PageAllocator;
    using chromix::verified::validPageLayout;
    auto layout = chromix::verified::chrome159[0].page;
    Located other{};
    other.session_state_cookie_offset = 0x130;
    other.cookie_renderer_state_offset = 8;
    assert(!validPageLayout(layout, other));
    layout.state_cookie = 0x130;
    layout.allocator = PageAllocator::SizeOnly;
    assert(!validPageLayout(layout, other));
    layout.allocation_tag = 0;
    assert(validPageLayout(layout, other));
    layout.allocator = PageAllocator::Tagged;
    assert(!validPageLayout(layout, other));
    layout.allocator = PageAllocator::None;
    assert(!validPageLayout(layout, other));
    assert(!isScriptlet("__anchor__") && !isScriptlet("adblock:frame:") && !isScriptlet("userscript"));
    assert(isScriptlet("adblock:MAIN") && isScriptlet("adblock:ISOLATED") && isScriptlet("adblock:frame:a"));
    uint8_t value = 0xf5;
    Entry entries[2]{};
    auto& page = entries[1];
    std::memcpy(page.key, "Page.2/", 7);
    page.key[23] = 7;
    page.value = {&value, 1, 1};
    page.present = 1;
    VectorView map{reinterpret_cast<uint8_t*>(entries), 2, 2};
    void* cookie[] = {nullptr, &map};
    void* child[] = {nullptr, nullptr};
    void* root[] = {cookie};
    Located loc{};
    loc.session_state_cookie_offset = 0;
    loc.cookie_renderer_state_offset = 8;
    chromix::verified::PageCapability cap{};
    PageField field;
    auto run = [&] { return seed(cap, loc, root, child, field); };
    assert(run());
    cap = {nullptr, reinterpret_cast<uintptr_t>(+[](size_t size, uint64_t tag) -> void* {
        assert(size == sizeof(VectorView));
        return tag ? new VectorView{} : nullptr;
    }), reinterpret_cast<uintptr_t>(+[](void* state, const VectorView* single) {
        assert(single->size == 1 && single->capacity == 1);
        auto* copied = new Entry(*reinterpret_cast<const Entry*>(single->data));
        copied->value.data = new uint8_t(*copied->value.data);
        *static_cast<VectorView*>(state) = {reinterpret_cast<uint8_t*>(copied), 1, 1};
    }), 0, "Page.2/", PageAllocator::None};
    assert(std::string_view(run()) == "page_before_missing" && !child[1]);
    field.observe(Sample::Before, {0, true}, {});
    field.observe(Sample::After, snapshot(cookie, 8), {});
    assert(!field.error && field.key == "Page.2/");
    assert(std::string_view(run()) == "unsupported_allocator" && !child[1]);
    cap.allocator = PageAllocator::Tagged;
    assert(std::string_view(run()) == "allocation_failed" && !child[1]);
    cap.allocation_tag = 1;
    assert(seed(cap, loc, root, cookie, field));
    cookie[1] = nullptr;
    assert(run());
    cookie[1] = &map;
    map.capacity = 1025;
    assert(run());
    map.capacity = 1;
    assert(run());
    map.capacity = 2;
    map.size = 1;
    assert(run());
    map.size = 2;
    entries[0] = page;
    assert(run());
    entries[0] = {};
    value = 0xf4;
    assert(run());
    value = 0xf5;
    page.present = 0;
    assert(run());
    page.present = 1;
    page.value.size = 2;
    assert(run() && !child[1]);
    page.value.size = 1;
    assert(!run());
    auto* copied = static_cast<VectorView*>(child[1]);
    assert(copied && run() && copied == child[1] && cookie[1] == &map);
    value = 0;
    page = {};
    auto* item = reinterpret_cast<const Entry*>(copied->data);
    assert(*item->value.data == 0xf5 && !std::memcmp(item->key, "Page.2/", 7));
    delete item->value.data;
    delete item;
    delete copied;
    child[1] = nullptr;
    value = 0xf5;
    page = {{'P','a','g','e','.','2','/'}, {&value, 1, 1}, 1};
    page.key[23] = 7;
    cap.allocator = PageAllocator::SizeOnly;
    cap.allocation_tag = 0;
    cap.allocate = reinterpret_cast<uintptr_t>(+[](size_t size) -> void* {
        assert(size == sizeof(VectorView));
        return new VectorView{};
    });
    assert(!run());
    copied = static_cast<VectorView*>(child[1]);
    item = reinterpret_cast<const Entry*>(copied->data);
    assert(item->value.data != &value && *item->value.data == value);
    delete item->value.data;
    delete item;
    delete copied;
    child[1] = nullptr;
    cap.enabled_key = {};
    field.observe(Sample::Before, {16, true}, {});
    field.observe(Sample::After, {16 | (1ULL << 12), true}, {});
    assert(run() && !child[1]);  // Historical Page.2/ cannot substitute for Page.12/.
    std::memcpy(page.key, "Page.12/", 9);
    page.key[23] = 8;
    assert(!run());
    copied = static_cast<VectorView*>(child[1]);
    item = reinterpret_cast<const Entry*>(copied->data);
    assert(item->value.data != &value && !std::memcmp(item->key, "Page.12/", 8));
    delete item->value.data;
    delete item;
    delete copied;
    std::puts("PASS Page restore: selection, bounds, ownership and fallback");
}

static void testServiceCallback(const Image& image, uintptr_t base, std::string_view id, bool knownShape) {
    using namespace chromix::verified;
    const auto initial = serviceCallback(image, base, id, 159, nullptr);
    // Independent observations from the single-check WeakPtr fixtures.
    if (id == "903d202eed48e29c900a170faceab6cf56e4524e") assert(initial.entry == base + 0x70bc420);
    if (id == "60e2ef5b29e482a2fcce5992acd336ee8c924ac3") assert(initial.entry == base + 0x715a400);
    if (id == "470236095ecd1985cce69518f99046026d482998") assert(initial.entry == base + 0x71616d8);
    if (!initial.entry) {
        assert(!knownShape && std::string_view(initial.status) == "signature_mismatch");
        std::puts("PASS service callback: incompatible structure rejected");
        return;
    }
    const auto entry = initial.entry;
    Function callback{};
    assert(image.function(entry, callback, true));
    const auto span = callback.size;
    const bool single = span == kSingleCheckSpan;
    assert(std::string_view(initial.status) == "located");
    if (id == "0e8506b0ec015d70284040f1052f2ab5248d4541") assert(entry == base + 0x7302d90);
    assert(!serviceCallback(image, base, "", 159, nullptr).entry);
    assert(!serviceCallback(image, base, "unknown", 159, nullptr).entry);
    LocatorCache cache{};
    cache.resetFor(id, 159);
    cache.service_off = entry - base;
    cache.flags = 1u << 5; // Previous rule did not search both shapes for duplicates.
    auto expect = [&](std::string_view build, int major, std::string_view status) {
        const auto result = serviceCallback(image, base, build, major, &cache);
        assert(result.entry == entry && std::string_view(result.status) == status);
    };
    cache.seal();
    expect(id, 159, "located"); // Legacy offset without the new verification flag.
    cache.flags |= LocatorCache::kHasService;
    cache.seal();
    expect(id, 159, "cached");
    expect(id, 170, "located");
    expect("ab0123456789abcdef0123456789abcdef012345", 159, "located");
    cache.service_off += 4;
    cache.seal();
    expect(id, 159, "located");
    cache.service_off -= 4;
    cache.seal();
    // Only mutate the private ELF mapping. A valid cache must not hide ABI or call changes.
    auto rejectChange = [&](uintptr_t pc, uint32_t mask) {
        auto* word = reinterpret_cast<uint32_t*>(pc);
        const uint32_t saved = *word;
        *word ^= mask;
        assert(!serviceCallback(image, base, id, 159, &cache).entry);
        *word = saved;
    };
    const unsigned body = single ? 22 : 27;
    for (unsigned index : {7u, single ? 20u : 21u, body + 8, body + 26, body + 44})
        rejectChange(entry + 4 * index, 1);
    rejectChange(entry + 4 * (body + 46), 0x80000000u);
    if (single) {
        const auto weak = chromix::verified::detail::directCall(image, entry + 18 * 4);
        assert(weak);
        rejectChange(weak + 4 * 4, 1);
    } else {
        rejectChange(entry + 17 * 4, 1);
    }
    // Duplicate the candidate in another equal-sized function in the private mapping.
    uintptr_t duplicate = 0;
    image.visitFunctionSpans(span, [&](uintptr_t p) {
        Function fn{};
        if (p == entry || !image.function(p, fn, true) || fn.size != span) return true;
        if (p > entry ? p - entry > 0x100000 : entry - p > 0x100000) return true;
        duplicate = p;
        return false;
    });
    assert(duplicate);
    std::vector<uint8_t> backup(span);
    auto* copy = reinterpret_cast<uint32_t*>(duplicate);
    std::memcpy(backup.data(), copy, span);
    std::memcpy(copy, reinterpret_cast<const void*>(entry), span);
    for (unsigned i = 0; i < span / 4; ++i) {
        if ((copy[i] >> 26) == 0x25)
            copy[i] = 0x94000000u | ((copy[i] + static_cast<uint32_t>((entry - duplicate) / 4)) & 0x03ffffffu);
    }
    const auto ambiguous = serviceCallback(image, base, id, 159, nullptr);
    std::memcpy(copy, backup.data(), span);
    assert(!ambiguous.entry && std::string_view(ambiguous.status) == "ambiguous");
    std::puts("PASS service callback: dynamic location, cache isolation, corruption and ambiguity");
}

// Run only on private ELF mappings. No Chrome function is invoked.
static void testPageClone(const Image& image, const Located& loc, uintptr_t allocate, uintptr_t copy,
                          chromix::verified::PageAllocator abi, uint64_t tag) {
    using chromix::verified::detail::locatePage;
    const auto page = locatePage(image, loc);
    assert(page.allocate == allocate && page.copy == copy && page.allocator == abi && page.allocation_tag == tag);
    assert(page.state_cookie == loc.session_state_cookie_offset && page.cookie_renderer_state == 8);
    auto wrong = loc;
    wrong.attach_to_agent += 4;
    assert(!locatePage(image, wrong).copy);
    wrong = loc;
    wrong.session_state_cookie_offset += 8;
    assert(!locatePage(image, wrong).allocate);
    const bool counted = page.copy_entry - page.copy == 0xa8;
    for (const auto address : {page.cookie, page.allocation_site, page.copy_site, page.copy_site + 16,
                               allocate + 44, copy + 36, page.copy_entry - 0x44,
                               page.copy_entry, page.copy_entry + 16, page.copy_entry + (counted ? 20 : 24),
                               page.copy_entry + (counted ? 28 : 32), page.copy_entry + (counted ? 92 : 96)}) {
        const uint32_t original = image.word(address);
        uint32_t zero = 0;
        std::memcpy(reinterpret_cast<void*>(address), &zero, 4);
        const auto rejected = locatePage(image, loc);
        std::memcpy(reinterpret_cast<void*>(address), &original, 4);
        assert(!rejected.allocate && !rejected.copy);
    }
}

static void testStackedSessionArgument(const Image& image, uintptr_t base, std::string_view id,
                                       const Located& loc) {
    using namespace chromix::verified;
    LocatorCache cache{};
    cache.resetFor(id, 161);
    storeInheritanceCache(base, loc, image, cache);
    cache.seal();
    assert(cache.matches(id, 161));
    auto previous = cache;
    previous.version = 3;
    previous.checksum = previous.computeChecksum();
    assert(!previous.matches(id, 161));
    Located verified{};
    assert(verifyCachedInheritance(image, base, cache, verified));
    Function fn{};
    assert(image.function(loc.attach_to_agent, fn, true));
    uintptr_t arg = 0, entry = 0;
    for (uint32_t off = 0; off + 32 <= fn.size; off += 4) {
        const auto pc = fn.start + off;
        if (image.word(pc) == 0x9100c268u) arg = pc;
        if (image.word(pc) == 0xb9405308u) entry = pc;
    }
    assert(arg >= fn.start + 12 && entry >= fn.start + 12 && entry + 0xb8 <= fn.start + fn.size);
    const auto call = arg + 28;
    const auto callee = Image::decodeBranchTarget(call, image.word(call));
    assert(callee && image.hasSessionArgument(fn, loc.session_id_offset));
    auto reject = [&](uintptr_t pc, uint32_t flip, bool parameter) {
        auto* word = reinterpret_cast<uint32_t*>(pc);
        *word ^= flip;
        if (parameter) assert(!image.hasSessionArgument(fn, loc.session_id_offset));
        Located rejected{};
        assert(!verifyCachedInheritance(image, base, cache, rejected));
        assert(!validInheritanceLayout(image, loc));
        *word ^= flip;
    };
    for (auto pc : {arg, arg + 4, arg + 20, arg + 24, call, callee + 0x34, callee + 0x38})
        reject(pc, 1u, true);
    for (auto pc : {entry - 12, entry, entry + 0x20, entry + 0xb4})
        reject(pc, 1u << 5, false);
    reject(loc.rfh_attach_session + 0x24, 7u, false);  // host aliases the result
    reject(loc.rfh_attach_session + 0x34, 1u, false);
    // Duplicate a complete call site while keeping its original BL destination.
    auto* copy = reinterpret_cast<uint32_t*>(arg + 32);
    assert(arg + 76 <= fn.start + fn.size);
    uint32_t saved[11];
    std::memcpy(saved, copy, sizeof(saved));
    for (unsigned i = 0; i < 11; ++i) copy[i] = image.word(arg - 12 + i * 4);
    copy[10] -= 11;
    assert(!image.hasSessionArgument(fn, loc.session_id_offset));
    std::memcpy(copy, saved, sizeof(saved));
    assert(verifyCachedInheritance(image, base, cache, verified));
    // A bad stack slot must also fail the full scan and leave no partial result.
    auto* store = reinterpret_cast<uint32_t*>(arg + 24);
    *store ^= 1u << 10;
    Located rejected{};
    const char* error = resolveInheritance(image, base, id, true, rejected, 161, &cache);
    *store ^= 1u << 10;
    assert(error && std::string_view(error) == "locate_failed:inheritance_dynamic:session_id");
    assert(!rejected.handle_command && !rejected.rfh_vtable);
    assert(resolvePage(image, base, id, true, rejected, true).error);
}

static void testVerifiedHooks(const Image& image, uintptr_t base, std::string_view id) {
    using chromix::verified::resolve;
    auto check = [&] { return resolve(image, base, id, true, true); };
    const auto ok = check();
    assert(!ok.restore_error && ok.restore);
    assert(!ok.download_error && ok.download && ok.release);
    auto rejectedAll = [](const auto& result, const char* expectedError) {
        assert(result.restore_error && std::string_view(result.restore_error) == expectedError);
        assert(result.download_error && std::string_view(result.download_error) == expectedError);
        assert(!result.restore && !result.download && !result.release);
        assert(!result.frame_port.dispatch && !result.frame_port.caller);
    };
    rejectedAll(resolve(image, base, id, false, true), "unsupported_host");
    rejectedAll(resolve(image, base, id, true, false), "hook_unavailable");

    for (const auto invalid : {"", "unknown"}) {
        const auto badId = resolve(image, base, invalid, true, true, 159);
        assert(badId.restore == ok.restore && std::string_view(badId.download_error) == "invalid_build_id");
        assert(!badId.download && !badId.release && !badId.frame_port.dispatch && !badId.frame_port.caller);
    }
    const auto dynamicOnly = resolve(image, base, "0123456789abcdef0123456789abcdef01234567", true, true);
    assert(!dynamicOnly.restore_error && dynamicOnly.restore == ok.restore);
    assert(dynamicOnly.download == ok.download && dynamicOnly.release == ok.release);
    assert(dynamicOnly.frame_port.dispatch == ok.frame_port.dispatch && dynamicOnly.frame_port.caller == ok.frame_port.caller);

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
    rejectedAll(corrupt(base + offsetof(Elf64_Ehdr, e_machine)), "unsupported_abi");
    // A matching download pair must never bypass the dynamic restore checks.
    const auto metric = image.findUniqueString("Navigation.LoadIfNecessaryType");
    assert(metric);
    const auto noRestore = corrupt(metric);
    assert(!noRestore.restore && noRestore.restore_error
           && std::string_view(noRestore.restore_error) == "restore_not_found");
    assert(!noRestore.download_error && noRestore.download == ok.download && noRestore.release == ok.release);
    assertDynamicRestoreRejections(image, ok.restore);
    const auto* build = chromix::verified::findBuild(id);
    assert(build);
    int major = 0;
    for (const auto& record : chromix::verified::chrome159) if (id == record.id) major = 159;
    for (const auto& record : chromix::verified::chrome158) if (id == record.id) major = 158;
    assert(major);
    const auto port = ok.frame_port;
    // Fixture expectations only. Production discovers routes from the executable.
    assert(bool(port.dispatch) == (major == 159) && bool(port.caller) == bool(port.dispatch));
    std::printf("download=%#lx release=%#lx frame=%#lx caller=%#lx\n", ok.download - base, ok.release - base,
                port.dispatch ? port.dispatch - base : 0, port.caller ? port.caller - base : 0);
    for (const auto address : {ok.download + 0xe8, ok.download + 0x118, ok.release + 0x10}) {
        const auto noDownload = corrupt(address);
        assert(noDownload.restore == ok.restore && !noDownload.restore_error
               && noDownload.download_error && std::string_view(noDownload.download_error) == "download_signature_mismatch"
               && !noDownload.download && !noDownload.release);
        assert(noDownload.frame_port.dispatch == port.dispatch && noDownload.frame_port.caller == port.caller);
    }
    // A second matching body must disable the pair even if its release calls differ.
    uintptr_t duplicate = 0;
    image.visitFunctionSpans(0x174, [&](uintptr_t address) {
        Function fn{};
        if (address == ok.download || address == ok.restore || !image.function(address, fn, true)
                || fn.size != 0x174) return true;
        duplicate = address;
        return false;
    });
    assert(duplicate);
    std::array<uint8_t, 0x174> saved{};
    auto* copy = reinterpret_cast<void*>(duplicate);
    std::memcpy(saved.data(), copy, saved.size());
    std::memcpy(copy, reinterpret_cast<const void*>(ok.download), saved.size());
    const auto ambiguous = chromix::verified::detail::locateDownload(image);
    std::memcpy(copy, saved.data(), saved.size());
    assert(!ambiguous.entry && !ambiguous.release);
    if (port.dispatch) {
        bool linked = false;
        assert(Image::decodeBranchTarget(port.caller - 4, image.word(port.caller - 4), &linked) == port.dispatch && linked);
        // The message may only be redirected from a verified main-document selection.
        Function post{};
        assert(image.function(port.caller - 4, post));
        uintptr_t load = 0, guard = 0;
        for (auto pc = post.start; pc < port.caller - 4; pc += 4) {
            if (image.word(pc) == 0xf940ba73) load = pc;
            if (load && (image.word(pc) & 0xff00001f) == 0xb4000013) guard = pc;
        }
        assert(load && guard);
        // Mimic an additional valid dispatch site with a different return address.
        auto* site = reinterpret_cast<uint32_t*>(port.caller);
        uint32_t old[4]{};
        std::memcpy(old, site, sizeof(old));
        std::memcpy(site, site - 4, sizeof(old));
        site[3] -= 4; // move the BL by four instructions, keeping its callee
        const auto duplicateRoute = chromix::verified::detail::locateFramePort(image);
        bool hit = true;
        const auto duplicateCached = chromix::verified::detail::locateFramePort(image, port, &hit);
        std::memcpy(site, old, sizeof(old));
        assert(!duplicateRoute.dispatch && !duplicateRoute.caller);
        assert(!hit && !duplicateCached.dispatch && !duplicateCached.caller);
        for (const auto address : {port.dispatch, port.caller - 4, load, guard, image.findDynamicSymbol("Java_J_N_OJ") + 0x80}) {
            const auto bad = corrupt(address);
            assert(!bad.frame_port.dispatch && !bad.frame_port.caller);
            assert(bad.download == ok.download && bad.release == ok.release && bad.restore == ok.restore);
        }
    }
    Located scan{};
    chromix::verified::LocatorCache known{};
    known.resetFor(id, major);
    assert(!resolveInheritance(image, base, id, true, loc, major, nullptr, &known));
    known.seal();
    const auto& expected = build->inheritance;
    assert(loc.handle_command == base + expected.command.offset && loc.add_observer == base + expected.observer.offset);
    assert(loc.rfh_attach_session == base + expected.attach.offset && loc.rfh_vtable == base + expected.vtable);
    assert(loc.rfh_vtable_slots == expected.slots && loc.attach_session_offset == expected.attach_offset);
    assert(loc.session_state_cookie_offset == expected.state_cookie && loc.script_entry_stride == expected.script_stride);
    assert(loc.root_session_offset == expected.root_session && loc.session_id_offset == expected.session_id);
    using chromix::verified::resolvePage;
    const auto& page = build->page;
    assert(resolvePage(image, base, id, false, loc, true).error);
    assert(resolvePage(image, base, "unknown", true, loc, true).error);
    assert(resolvePage(image, base, id, true, loc, false).error);
    const auto capability = resolvePage(image, base, id, true, loc, true);
    if (page.allocate.offset) {
        assert(!capability.error && capability.allocate && capability.copy);
        testPageClone(image, loc, base + page.allocate.offset, base + page.copy.offset,
                      page.allocator, page.allocation_tag);
        auto bad = loc;
        bad.cookie_renderer_state_offset = 16;
        assert(resolvePage(image, base, id, true, bad, true).error);
        for (const auto& sig : {page.allocate, page.copy, page.allocation_site, page.copy_site,
                                page.cookie, page.copy_entry}) {
            for (const auto& word : sig.words) {
                if (!word.expected) continue;
                auto* byte = reinterpret_cast<uint8_t*>(base + sig.offset + word.at);
                *byte ^= 1;
                const auto failed = resolvePage(image, base, id, true, loc, true);
                assert(failed.error && !failed.allocate && !failed.copy);
                Located unaffected{};
                assert(!resolveInheritance(image, base, id, true, unaffected, major, &known));
                *byte ^= 1;
            }
        }
    } else {
        assert(!capability.error && capability.allocate && capability.copy && capability.enabled_key.empty());
    }
    assert(image.locate(scan) == LocateStatus::Found);
    assert(loc.handle_command == scan.handle_command && loc.add_observer == scan.add_observer);
    assert(loc.rfh_vtable == scan.rfh_vtable && loc.rfh_vtable_slots == scan.rfh_vtable_slots);
    assert(loc.rfh_attach_session == scan.rfh_attach_session && loc.attach_session_offset == scan.attach_session_offset);
    assert(loc.root_session_offset == scan.root_session_offset && loc.session_id_offset == scan.session_id_offset);
    assert(loc.session_state_cookie_offset == scan.session_state_cookie_offset && loc.script_entry_stride == scan.script_entry_stride);
    assert(loc.script_entry_id_offset == 0x00u && loc.script_entry_source_offset == 0x18u
           && loc.script_entry_is_set_offset == 0x50u && loc.cookie_renderer_state_offset == 0x08u);
    assert(loc.observer_force_slot_offset == scan.observer_force_slot_offset
           && loc.observer_attached_slot_offset == scan.observer_attached_slot_offset);
    assert(loc.observer_force_slot_offset == 0x08u && loc.observer_attached_slot_offset == 0x18u);

    ShadowCallbacks cbs{0x1000, 0x3000, 0x4000, 0x5000};
    ShadowBlock shadow{};
    assert(buildShadowBlock(image, loc, cbs, 4096, 0, shadow));
    const auto* obs_slots = reinterpret_cast<const int32_t*>(shadow.observer_vtable);
    const uintptr_t code_page = reinterpret_cast<uintptr_t>(shadow.mapping) + 4096;
    assert(addSigned(shadow.observer_vtable, obs_slots[loc.observer_force_slot_offset / 4u]) == code_page + 0x10);
    assert(addSigned(shadow.observer_vtable, obs_slots[loc.observer_attached_slot_offset / 4u]) == code_page + 0x60);
    assert(addSigned(shadow.observer_vtable, obs_slots[3]) == code_page + 0x40);
    assert(addSigned(shadow.observer_vtable, obs_slots[9]) == code_page + 0x80);
    shadow.release();
    for (const auto address : {loc.handle_command, loc.add_observer, loc.rfh_attach_session,
                               loc.rfh_vtable + loc.attach_session_offset, loc.rfh_vtable + 8}) {
        auto* byte = reinterpret_cast<uint8_t*>(address);
        *byte ^= 1;
        Located rejectedLoc{};
        assert(resolveInheritance(image, base, id, true, rejectedLoc, major, &known));
        assert(!rejectedLoc.rfh_vtable && !rejectedLoc.add_observer);
        const auto unaffected = check();
        assert(unaffected.restore && unaffected.download && unaffected.release);
        *byte ^= 1;
    }

    // The clone loop must agree with the script fields read by the bridge.
    Function clone{};
    assert(image.function(loc.attach_to_agent, clone, true));
    bool checked = false;
    for (uint32_t off = 0; off + 4 <= clone.size; off += 4) {
        if (image.word(clone.start + off) != 0xb94052e8u) continue;
        auto* byte = reinterpret_cast<uint8_t*>(clone.start + off + 1);
        *byte ^= 4;
        Located rejected{};
        assert(!chromix::verified::verifyCachedInheritance(image, base, known, rejected));
        assert(!chromix::verified::validInheritanceLayout(image, loc));
        *byte ^= 4;
        checked = true;
    }
    assert(checked);

    // Simulate an unlisted minor update.
    const std::string fakeId = "0123456789abcdef0123456789abcdef01234567";
    chromix::verified::LocatorCache cacheOut{};
    cacheOut.resetFor(fakeId, major);
    bool dlHit = true, inhHit = true;

    const auto dynTargets = resolve(image, base, fakeId, true, true, major, nullptr, &cacheOut, &dlHit);
    assert(!dlHit);
    assert(!dynTargets.restore_error && dynTargets.restore == ok.restore);
    assert(!dynTargets.download_error && dynTargets.download == ok.download && dynTargets.release == ok.release);
    assert(dynTargets.frame_port.dispatch == port.dispatch && dynTargets.frame_port.caller == port.caller);

    Located dynLoc{};
    assert(!resolveInheritance(image, base, fakeId, true, dynLoc, major, nullptr, &cacheOut, &inhHit));
    assert(!inhHit);
    assert(dynLoc.handle_command == loc.handle_command && dynLoc.add_observer == loc.add_observer);
    assert(dynLoc.rfh_attach_session == loc.rfh_attach_session && dynLoc.rfh_vtable == loc.rfh_vtable);
    assert(dynLoc.rfh_vtable_slots == loc.rfh_vtable_slots
           && dynLoc.attach_session_offset == loc.attach_session_offset);
    assert(dynLoc.root_session_offset == loc.root_session_offset
           && dynLoc.session_id_offset == loc.session_id_offset
           && dynLoc.session_state_cookie_offset == loc.session_state_cookie_offset
           && dynLoc.script_entry_stride == loc.script_entry_stride);

    const auto dynPage = resolvePage(image, base, fakeId, true, dynLoc, true, major, nullptr, &cacheOut);
    assert(!dynTargets.restore_cached && !dynTargets.frame_port_cached && !dynPage.cached);
    assert(!dynPage.error && dynPage.allocate == capability.allocate && dynPage.copy == capability.copy);
    assert(dynPage.allocator == capability.allocator && dynPage.allocation_tag == capability.allocation_tag);
    assert(dynPage.enabled_key.empty());

    // Round-trip via disk cache and confirm fast verified cache hits.
    const std::string cacheFile = "/tmp/chromix_locator_cache_test_" + std::to_string(static_cast<long>(getpid())) + ".bin";
    assert(chromix::verified::saveLocatorCache(cacheFile, cacheOut));
    chromix::verified::LocatorCache cacheIn{};
    assert(chromix::verified::loadLocatorCache(cacheFile, fakeId, major, cacheIn));
    std::remove(cacheFile.c_str());

    chromix::verified::LocatorCache refreshed{};
    refreshed.resetFor(fakeId, major);
    const auto cachedTargets = resolve(image, base, fakeId, true, true, major, &cacheIn, &refreshed, &dlHit);
    assert(cachedTargets.restore_cached && cachedTargets.restore == ok.restore);
    assert(cachedTargets.frame_port_cached == bool(port.dispatch)
           && cachedTargets.frame_port.dispatch == port.dispatch && cachedTargets.frame_port.caller == port.caller);
    assert(dlHit && cachedTargets.download == ok.download && cachedTargets.release == ok.release);
    Located cachedLoc{};
    assert(!resolveInheritance(image, base, fakeId, true, cachedLoc, major, &cacheIn, &refreshed, &inhHit));
    assert(inhHit && cachedLoc.handle_command == loc.handle_command && cachedLoc.rfh_vtable == loc.rfh_vtable);
    const auto cachedPage = resolvePage(image, base, fakeId, true, cachedLoc, true, major, &cacheIn, &refreshed);
    assert(cachedPage.cached && !cachedPage.error && cachedPage.allocate == capability.allocate
           && cachedPage.copy == capability.copy && cachedPage.enabled_key.empty());
    assert(refreshed.computeChecksum() == cacheIn.checksum);
    assert(resolvePage(image, base, fakeId, true, cachedLoc, false, major, &cacheIn).error);
    assert(!resolvePage(image, base, fakeId, true, cachedLoc, true, major + 1, &cacheIn).cached);
    assert(!resolvePage(image, base, id, true, cachedLoc, true, major, &cacheIn).cached);
    auto incompatible = cachedLoc;
    incompatible.session_state_cookie_offset += 8;
    assert(resolvePage(image, base, fakeId, true, incompatible, true, major, &cacheIn).error);

    // A stale route must not invalidate the independent download or restore entry.
    auto stale = cacheIn;
    stale.frame_port_caller_off = UINT32_MAX;
    stale.page_anchor_off = UINT32_MAX;
    stale.seal();
    const auto rerouted = resolve(image, base, fakeId, true, true, major, &stale, nullptr, &dlHit);
    assert(dlHit && rerouted.restore_cached && !rerouted.frame_port_cached
           && rerouted.frame_port.caller == port.caller && rerouted.frame_port.dispatch == port.dispatch);
    const auto rescanned = resolvePage(image, base, fakeId, true, cachedLoc, true, major, &stale);
    assert(!rescanned.cached && !rescanned.error && rescanned.copy == capability.copy);

    // Corrupt cached offsets must be rejected cleanly and fall back to live dynamic scan.
    auto badCache = cacheIn;
    badCache.download_off += 4;
    badCache.restore_off += 4;
    badCache.frame_port_dispatch_off += 4;
    badCache.rfh_vtable_off += 4;
    badCache.seal();
    const auto recoveredTargets = resolve(image, base, fakeId, true, true, major, &badCache, nullptr, &dlHit);
    assert(!dlHit && recoveredTargets.download == ok.download && recoveredTargets.release == ok.release);
    assert(!recoveredTargets.restore_cached && recoveredTargets.restore == ok.restore);
    assert(!recoveredTargets.frame_port_cached && recoveredTargets.frame_port.dispatch == port.dispatch);
    Located recoveredLoc{};
    assert(!resolveInheritance(image, base, fakeId, true, recoveredLoc, major, &badCache, nullptr, &inhHit));
    assert(!inhHit && recoveredLoc.rfh_vtable == loc.rfh_vtable);
    const auto recoveredPage = resolvePage(image, base, fakeId, true, recoveredLoc, true);
    assert(!recoveredPage.error && recoveredPage.allocate == capability.allocate);

    // Identical code on a new major or Build ID must resolve without reusing stale offsets.
    const auto futureTargets = resolve(image, base, fakeId, true, true, 160, &cacheIn, nullptr, &dlHit);
    assert(!dlHit);
    const auto changedId = resolve(image, base, id, true, true, major, &cacheIn, nullptr, &dlHit);
    assert(!futureTargets.restore_cached && !futureTargets.frame_port_cached
           && !changedId.restore_cached && !changedId.frame_port_cached);
    assert(!dlHit && changedId.download == ok.download && changedId.release == ok.release);
    assert(!futureTargets.restore_error && futureTargets.restore == ok.restore);
    assert(!futureTargets.download_error && futureTargets.download == ok.download && futureTargets.release == ok.release);
    assert(futureTargets.frame_port.dispatch == port.dispatch && futureTargets.frame_port.caller == port.caller);
    Located futureLoc{};
    assert(!resolveInheritance(image, base, fakeId, true, futureLoc, 160, &cacheIn, nullptr, &inhHit));
    assert(!inhHit && futureLoc.rfh_vtable == loc.rfh_vtable);
    assert(!resolveInheritance(image, base, id, true, futureLoc, major, &cacheIn, nullptr, &inhHit));
    assert(!inhHit && futureLoc.rfh_vtable == loc.rfh_vtable);
    auto wrong = cacheIn;
    wrong.script_entry_stride += 8;
    wrong.seal();
    assert(!chromix::verified::verifyCachedInheritance(image, base, wrong, futureLoc));
    wrong = cacheIn;
    wrong.session_state_cookie_offset += 8;
    wrong.seal();
    assert(!chromix::verified::verifyCachedInheritance(image, base, wrong, futureLoc));
    assert(resolveInheritance(image, base, "abcdX0", true, futureLoc, major, &cacheIn));
    assert(!resolvePage(image, base, fakeId, true, futureLoc, true).error);

    std::puts("PASS verified Chrome hooks: build, channel, ABI, framework, major-dynamic cache and fallback");
}

static void testRealLibrary(const char* path, LibraryMode mode = LibraryMode::UnverifiedWithLocate) {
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
    testServiceCallback(img, base, id, mode == LibraryMode::Verified);
    if (mode == LibraryMode::Verified) {
        testVerifiedHooks(img, base, id);
        munmap(mem, map_size);
        return;
    }
    const auto unknown = chromix::verified::resolve(img, base, id, true, true);
    assert(!unknown.restore_error && unknown.restore);
    assert(bool(unknown.download) == bool(unknown.release));
    assert(bool(unknown.frame_port.dispatch) == bool(unknown.frame_port.caller));
    if (id == "903d202eed48e29c900a170faceab6cf56e4524e") {
        assert(unknown.frame_port.dispatch == base + 0x37875d0);
        assert(unknown.frame_port.caller == base + 0x3682544);
        // Exercise the two JNI cases, the origin spill/reload, Page selection,
        // null guard, argument setup and final callee independently.
        for (auto off : {0x720413c, 0x72054c8, 0x27500a8, 0x27500bc, 0x36821e4,
                         0x368236c, 0x3682504, 0x3682514, 0x368252c, 0x368253c,
                         0x3682540, 0x3787614}) {
            auto* word = reinterpret_cast<uint32_t*>(base + off);
            *word ^= 1;
            const auto rejected = chromix::verified::detail::locateFramePort(img);
            *word ^= 1;
            assert(!rejected.dispatch && !rejected.caller);
        }
        auto* extra = reinterpret_cast<uint32_t*>(unknown.frame_port.caller);
        const auto saved = *extra;
        *extra = extra[-1] - 1;
        const auto duplicate = chromix::verified::detail::locateFramePort(img);
        *extra = saved;
        assert(!duplicate.dispatch && !duplicate.caller);
    }
    // Fixture addresses are independent expectations only, never locator inputs.
    struct Fixture {
        std::string_view build;
        uintptr_t entry, drop, dispatch, caller, jni, frame, post;
    };
    constexpr Fixture samples[] = {
        {"60e2ef5b29e482a2fcce5992acd336ee8c924ac3", 0xa5d6a9c, 0x66016d0,
         0x37c0020, 0x36baa10, 0x2775068, 0x754, 0x36ba670},
        {"470236095ecd1985cce69518f99046026d482998", 0xa104640, 0x6e0aaac,
         0x359c754, 0x3499364, 0x257d304, 0x81c, 0x3498fc4},
        {"6b6e708b4eed669936e0c43c6f27ed3f2240ae21", 0xa181b5c, 0x6ed267c,
         0x35adac0, 0x34aa110, 0x2591d6c, 0x81c, 0x34a9d70},
    };
    for (const auto& s : samples) {
        if (id != s.build) continue;
        using namespace chromix::verified;
        assert(unknown.download == base + s.entry && unknown.release == base + s.drop);
        assert(unknown.frame_port.dispatch == base + s.dispatch && unknown.frame_port.caller == base + s.caller);
        LocatorCache cache{};
        cache.resetFor(id, 161);
        cache.download_off = s.entry;
        cache.release_off = s.drop;
        cache.flags = 1u << 1;
        cache.seal();
        DownloadPair pair{};
        assert(!verifyCachedDownload(img, base, cache, pair));
        cache.flags = LocatorCache::kHasDownload;
        cache.seal();
        assert(verifyCachedDownload(img, base, cache, pair));
        const bool compact = s.frame == 0x81c;
        for (auto offset : {s.entry + 0x1c, s.entry + (compact ? 0xac : 0xd0),
                            s.entry + (compact ? 0xb4 : 0xd8), s.entry + (compact ? 0x100 : 0x124),
                            s.entry + (compact ? 0x140 : 0x160), s.drop + 0x34, s.drop + 0x44}) {
            auto* word = reinterpret_cast<uint32_t*>(base + offset);
            *word ^= 1;
            assert(!verifyCachedDownload(img, base, cache, pair));
            assert(!chromix::verified::detail::locateDownload(img).entry);
            *word ^= 1;
        }
        for (auto pc : {img.findDynamicSymbol("Java_J_N_OJ") + s.frame, base + s.jni - 20,
                        base + s.post + 0x1bc, base + s.post + 0x360, base + s.post + 0x370,
                        base + s.caller - 24, base + s.dispatch + 0x44}) {
            auto* word = reinterpret_cast<uint32_t*>(pc);
            *word ^= 1;
            assert(!chromix::verified::detail::locateFramePort(img).dispatch);
            *word ^= 1;
        }
        auto* second = reinterpret_cast<uint32_t*>(base + s.caller);
        const auto saved = *second;
        *second = second[-1] - 1;
        assert(!chromix::verified::detail::locateFramePort(img).dispatch);
        *second = saved;
    }
    if (unknown.download) assert(!unknown.download_error);
    else assert(unknown.download_error && std::string_view(unknown.download_error) == "download_signature_mismatch");
    std::printf("dynamic download=%d frame=%d\n", !!unknown.download, !!unknown.frame_port.dispatch);
    if (mode == LibraryMode::DynamicRestoreOnly) {
        const auto unsupportedHost = chromix::verified::resolve(img, base, id, false, true);
        assert(!unsupportedHost.restore && unsupportedHost.restore_error
               && std::string_view(unsupportedHost.restore_error) == "unsupported_host");
        const auto noHook = chromix::verified::resolve(img, base, id, true, false);
        assert(!noHook.restore && noHook.restore_error
               && std::string_view(noHook.restore_error) == "hook_unavailable");
        assertDynamicRestoreRejections(img, unknown.restore);
        Located dynamic{};
        const auto failure = chromix::verified::resolveInheritance(img, base, id, true, dynamic);
        // These fixtures have different vtable lengths, including a changed session ABI.
        if (id == "903d202eed48e29c900a170faceab6cf56e4524e")
            assert(!failure && dynamic.rfh_vtable_slots == 53 && dynamic.attach_session_offset == 0x9c);
        if (id == "60e2ef5b29e482a2fcce5992acd336ee8c924ac3")
            assert(!failure && dynamic.rfh_vtable_slots == 54 && dynamic.attach_session_offset == 0xa0);
        const bool stacked = id == "470236095ecd1985cce69518f99046026d482998"
                || id == "6b6e708b4eed669936e0c43c6f27ed3f2240ae21";
        if (stacked) {
            assert(!failure && dynamic.rfh_vtable_slots == 54 && dynamic.attach_session_offset == 0xa0);
            assert(dynamic.root_session_offset == 0x28 && dynamic.session_id_offset == 0x30);
            testStackedSessionArgument(img, base, id, dynamic);
        }
        // Static clone detection cannot authorize a new Blink key or a failed inheritance layout.
        constexpr auto tagged = chromix::verified::PageAllocator::Tagged;
        constexpr uint64_t tag = 0xca21d55342cef3d6ULL;
        if (id == "903d202eed48e29c900a170faceab6cf56e4524e")
            testPageClone(img, dynamic, base + 0x6564320, base + 0x736bb30, tagged, tag);
        if (id == "60e2ef5b29e482a2fcce5992acd336ee8c924ac3")
            testPageClone(img, dynamic, base + 0x65cea04, base + 0x7419ecc, tagged, tag);
        if (id == "470236095ecd1985cce69518f99046026d482998")
            testPageClone(img, dynamic, base + 0x5bd0068, base + 0x7446b54, tagged, tag);
        if (id == "6b6e708b4eed669936e0c43c6f27ed3f2240ae21")
            testPageClone(img, dynamic, base + 0x5c150a4, base + 0x74a9ea0, tagged, tag);
        const auto page = chromix::verified::resolvePage(img, base, id, true, dynamic, true);
        assert(page.enabled_key.empty());
        if (failure) assert(page.error);
        else assert(!page.error && page.allocate && page.copy);
        std::printf("PASS dynamic restore on %s (restore=%#lx)\n",
                    path, static_cast<unsigned long>(unknown.restore - base));
        munmap(mem, map_size);
        return;
    }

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

    // Uninvoked early return without hold releases callback without running invoke.
    TestState dropped{{1, invoke, nullptr}};
    const auto tokDrop = queue.begin(&dropped);
    assert(queue.cancelFor(tokDrop, release));
    assert(dropped.result == -1 && dropped.refs == 0);

    // Late callback from canceled request A must not consume active request B.
    TestState reqA{{1, invoke, nullptr}}, reqB{{1, invoke, nullptr}};
    const auto tokA = queue.begin(&reqA);
    assert(queue.cancelFor(tokA, release));
    assert(reqA.result == -1 && reqA.refs == 0);
    const auto tokB = queue.begin(&reqB);
    assert(!queue.decideFor(tokA, false, release));
    assert(reqB.result == -1 && reqB.refs == 1);
    assert(queue.decideFor(tokB, true, release));
    assert(reqB.result == 1 && reqB.refs == 0);

    // Uninvoked early return while held preserves callback for Java finish.
    TestState heldUninvoked{{1, invoke, nullptr}};
    const auto tokHeld = queue.begin(&heldUninvoked);
    auto c = queue.hold();
    assert(queue.cancelFor(tokHeld, release));
    assert(c != 0 && heldUninvoked.result == -1 && heldUninvoked.refs == 1);
    assert(queue.finish(c, false, release));
    assert(heldUninvoked.result == 0 && heldUninvoked.refs == 0);
    std::puts("PASS testDownloadDecisions");
}

static void writeLibcxxString(uint8_t* dst, const std::string& value) {
    std::memset(dst, 0, 24);
    if (value.size() <= 22) {
        std::memcpy(dst, value.data(), value.size());
        dst[23] = static_cast<uint8_t>(value.size());
        return;
    }
    const char* ptr = value.data();
    const size_t len = value.size();
    std::memcpy(dst, &ptr, sizeof(ptr));
    std::memcpy(dst + 8, &len, sizeof(len));
    dst[23] = 0x80u;
}

static void testCookieScriptIdExtraction() {
    using namespace chromix::inheritance;
    constexpr uint32_t kStride = 0x58;
    std::vector<uint8_t> table(kStride * 3, 0);
    struct BrowserState { const uint8_t* data; size_t count; };
    BrowserState state{table.data(), 0};
    void* cookie[2] = {&state, nullptr};

    const std::string src1 = "/*cp:secret*/console.log('anchor')";
    const std::string src2 = "console.log('duplicate')";
    const std::string src3 = "console.log('duplicate')";
    // Non-sequential and out-of-order identifiers (flat_map order differs from registration order).
    writeLibcxxString(table.data() + 0 * kStride + 0x00, "10");
    writeLibcxxString(table.data() + 0 * kStride + 0x18, src1);
    uint32_t one = 1;
    std::memcpy(table.data() + 0 * kStride + 0x50, &one, 4);
    state.count = 1;

    std::vector<std::string> seen;
    auto id1 = findNewCookieScriptId(cookie, kStride, 0x00, 0x18, 0x50, src1, seen);
    assert(id1 == "10");
    seen.push_back(id1);

    // Failed command leaves table unchanged -> must return empty instead of guessing.
    assert(findNewCookieScriptId(cookie, kStride, 0x00, 0x18, 0x50, "missing", seen).empty());

    writeLibcxxString(table.data() + 1 * kStride + 0x00, "2");
    writeLibcxxString(table.data() + 1 * kStride + 0x18, src2);
    std::memcpy(table.data() + 1 * kStride + 0x50, &one, 4);
    state.count = 2;
    auto id2 = findNewCookieScriptId(cookie, kStride, 0x00, 0x18, 0x50, src2, seen);
    assert(id2 == "2");
    seen.push_back(id2);

    // Even identical source gets the newly assigned ID because seen_ids excludes "2".
    writeLibcxxString(table.data() + 2 * kStride + 0x00, "id-alpha");
    writeLibcxxString(table.data() + 2 * kStride + 0x18, src3);
    std::memcpy(table.data() + 2 * kStride + 0x50, &one, 4);
    state.count = 3;
    auto id3 = findNewCookieScriptId(cookie, kStride, 0x00, 0x18, 0x50, src3, seen);
    assert(id3 == "id-alpha");
    std::puts("PASS testCookieScriptIdExtraction");
}

static void testInheritanceCache() {
    using namespace chromix::inheritance;
    InheritanceCache cache;
    const auto t0 = InheritanceCache::Clock::now();
    cache.updateRoot({"root-a", 1, {{"k1", "s1", ""}}});
    cache.updateRoot({"root-b", 1, {{"k2", "s2", ""}}});

    for (size_t i = 0; i < InheritanceCache::kMaxInherited + 5; ++i) {
        InheritedRecord rec;
        rec.root_secret = (i % 2 == 0) ? "root-a" : "root-b";
        rec.registrations.emplace_back("k", std::to_string(i));
        cache.putInherited("sid-" + std::to_string(i), std::move(rec), t0 + std::chrono::milliseconds(i));
    }
    assert(cache.inheritedCount() == InheritanceCache::kMaxInherited);
    InheritedRecord out;
    // Oldest entries (0..4) were evicted; newer entries survive.
    assert(!cache.takeInherited("sid-0", out, t0 + std::chrono::seconds(1)));
    assert(cache.takeInherited("sid-" + std::to_string(InheritanceCache::kMaxInherited + 4),
                               out, t0 + std::chrono::seconds(1)));

    // Expired records cannot be claimed.
    cache.putInherited("sid-exp", InheritedRecord{"root-a", {{"k", "1"}}, false, false, {}}, t0);
    assert(!cache.takeInherited("sid-exp", out, t0 + InheritanceCache::kRecordTtl + std::chrono::seconds(1)));

    // removeRoot purges only that root's unclaimed records.
    const size_t removed = cache.removeRoot("root-a");
    assert(removed > 0 && cache.inheritedCount() > 0);
    RootSpec spec;
    assert(!cache.findRoot("root-a", spec) && cache.findRoot("root-b", spec));
    std::puts("PASS testInheritanceCache");
}

static void testSharedBlobInheritanceCache() {
    using namespace chromix::inheritance;
    InheritanceCache cache;

    RawRootSpec tab1;
    tab1.secret = "tab-1";
    tab1.flags = 0;
    tab1.scripts.push_back({"s1", "world-1", {
        {"", std::string("head1:")},
        {"rt:v1", std::string("RUNTIME_SHARED_BODY")},
        {"", std::string(":mid1:")},
        {"pfx:a", std::string("PREFIX_A_PAYLOAD")},
        {"", std::string(":tail1")},
    }});
    // Intra-batch deduplication: second script reuses rt:v1 without re-uploading bytes.
    tab1.scripts.push_back({"s2", "", {
        {"", std::string("head1b:")},
        {"rt:v1", std::nullopt},
        {"", std::string(":tail1b")},
    }});
    assert(cache.updateRootChunks(std::move(tab1)));
    assert(cache.blobCount() == 2);

    // Tab 2 references both existing blobs with nullopt (zero byte transfer).
    RawRootSpec tab2;
    tab2.secret = "tab-2";
    tab2.flags = 0;
    tab2.scripts.push_back({"s1", "world-1", {
        {"", std::string("head2:")},
        {"rt:v1", std::nullopt},
        {"", std::string(":mid2:")},
        {"pfx:a", std::nullopt},
        {"", std::string(":tail2")},
    }});
    assert(cache.updateRootChunks(std::move(tab2)));
    assert(cache.blobCount() == 2);

    RootSpec r1, r2;
    assert(cache.findRoot("tab-1", r1) && cache.findRoot("tab-2", r2));
    assert(r1.scripts.size() == 2 && r2.scripts.size() == 1);
    assert(r1.scripts[0].chunks[1].shared.get() == r1.scripts[1].chunks[1].shared.get());
    assert(r1.scripts[0].chunks[1].shared.get() == r2.scripts[0].chunks[1].shared.get());
    assert(r1.scripts[0].chunks[3].shared.get() == r2.scripts[0].chunks[3].shared.get());

    std::string scratch;
    assert(r1.scripts[0].sourceView(scratch) == "head1:RUNTIME_SHARED_BODY:mid1:PREFIX_A_PAYLOAD:tail1");
    assert(r1.scripts[1].sourceView(scratch) == "head1b:RUNTIME_SHARED_BODY:tail1b");
    assert(r2.scripts[0].sourceView(scratch) == "head2:RUNTIME_SHARED_BODY:mid2:PREFIX_A_PAYLOAD:tail2");

    // Missing blob fails atomically without modifying existing roots or blobs.
    RawRootSpec missing;
    missing.secret = "tab-2";
    missing.scripts.push_back({"s1", "", {{"pfx:unknown", std::nullopt}}});
    assert(!cache.updateRootChunks(std::move(missing)));
    RootSpec r2_after;
    assert(cache.findRoot("tab-2", r2_after));
    assert(r2_after.scripts[0].sourceView(scratch) == "head2:RUNTIME_SHARED_BODY:mid2:PREFIX_A_PAYLOAD:tail2");
    assert(cache.blobCount() == 2);

    // Removing tab-1 keeps blobs alive for tab-2; removing tab-2 frees all weak_ptrs.
    r1 = {};
    r2 = {};
    r2_after = {};
    cache.removeRoot("tab-1");
    assert(cache.blobCount() == 2);
    cache.removeRoot("tab-2");
    assert(cache.blobCount() == 0);

    // After all roots drop, referencing rt:v1 without data must return false so caller re-uploads.
    RawRootSpec tab3;
    tab3.secret = "tab-3";
    tab3.scripts.push_back({"s1", "", {{"rt:v1", std::nullopt}}});
    assert(!cache.updateRootChunks(std::move(tab3)));
    std::puts("PASS testSharedBlobInheritanceCache");
}

// Synthetic mapped image, never executed. All addresses are offsets in the same page.
static void testDynamicRestoreLookup() {
    alignas(4096) uint8_t page[4096]{};
    const uintptr_t base = reinterpret_cast<uintptr_t>(page);
    auto put = [&](size_t offset, const auto& value) {
        assert(offset + sizeof(value) <= sizeof(page));
        std::memcpy(page + offset, &value, sizeof(value));
    };
    constexpr char symbol[] = "Java_J_N_VJ";
    constexpr char marker[] = "Navigation.LoadIfNecessaryType";
    Elf64_Ehdr header{};
    header.e_machine = EM_AARCH64;
    header.e_ident[EI_CLASS] = ELFCLASS64;
    header.e_ident[EI_DATA] = ELFDATA2LSB;
    put(0, header);
    put(0x40, marker);
    put(0x81, symbol);
    Elf64_Sym sym{};
    sym.st_name = 1;
    sym.st_info = ELF64_ST_INFO(STB_GLOBAL, STT_FUNC);
    sym.st_shndx = 1;
    sym.st_value = 0x400;
    put(0x100 + 2 * sizeof(sym), sym);
    // One bucket; skip an undefined symbol before the exported function.
    const uint32_t hash[] = {1, 3, 1, 0, 2, 0};
    put(0x180, hash);
    Elf64_Dyn dynamic[6]{};
    auto tag = [&](size_t i, int64_t type, uint64_t value) {
        dynamic[i].d_tag = type;
        dynamic[i].d_un.d_val = value;
        put(0x200, dynamic);
    };
    tag(0, DT_STRTAB, 0x80);
    tag(1, DT_STRSZ, sizeof(symbol) + 1);
    tag(2, DT_SYMTAB, 0x100);
    tag(3, DT_SYMENT, sizeof(sym));
    tag(4, DT_HASH, 0x180);
    const uint32_t eh[] = {0x3b031b01u, 0, 3, 0x100, 0x40, 0x200, 0x50, 0x300, 0x60};
    put(0x300, eh);
    for (uint32_t i = 0; i < 3; ++i) {
        const uint32_t at = 0x340 + 16 * i;
        const uint32_t start = 0x400 + 0x100 * i;
        const uint32_t fde[] = {12, 0, start - (at + 8), i == 0 ? 0x20u : 0x80u};
        put(at, fde);
    }
    Elf64_Phdr phdrs[3]{};
    phdrs[0].p_type = PT_LOAD;
    phdrs[0].p_flags = PF_R | PF_X;
    phdrs[0].p_memsz = phdrs[0].p_filesz = sizeof(page);
    phdrs[1].p_type = PT_GNU_EH_FRAME;
    phdrs[1].p_vaddr = 0x300;
    phdrs[1].p_memsz = phdrs[1].p_filesz = sizeof(eh);
    phdrs[2].p_type = PT_DYNAMIC;
    phdrs[2].p_vaddr = 0x200;
    phdrs[2].p_memsz = phdrs[2].p_filesz = sizeof(dynamic);
    Image image;
    assert(image.init(base, phdrs, 3));
    assert(image.findDynamicSymbol(symbol) == base + 0x400);
    assert(!image.findDynamicSymbol("Java_J_N_V"));
    tag(4, DT_HASH, base + 0x180);
    assert(image.findDynamicSymbol(symbol) == base + 0x400);
    put(0x190, 1u); // cycle in the collision chain
    assert(!image.findDynamicSymbol(symbol));
    put(0x190, 3u); // first out-of-range index
    assert(!image.findDynamicSymbol(symbol));
    put(0x190, 2u);
    tag(1, DT_STRSZ, sizeof(symbol)); // terminator outside the string table
    assert(!image.findDynamicSymbol(symbol));
    tag(1, DT_STRSZ, sizeof(symbol) + 1);
    tag(3, DT_SYMENT, sizeof(sym) - 1);
    assert(!image.findDynamicSymbol(symbol));
    tag(3, DT_SYMENT, sizeof(sym));

    auto tail = [&](uint32_t at, uint32_t target) {
        const uint32_t words[] = {0xaa1303e0u, 0x910043ffu, 0xd50323bfu,
                                  0x14000000u | ((target - at - 12) / 4)};
        put(at, words);
    };
    // PACIASP, four NOPs, then ADRP/ADD referencing the marker at page + 0x40.
    const uint32_t body[] = {0xd503233fu, 0xd503201fu, 0xd503201fu, 0xd503201fu,
                             0xd503201fu, 0x90000008u, 0x91010108u};
    put(0x500, body);
    tail(0x400, 0x500);
    tail(0x410, 0x500);
    uintptr_t out = 0;
    using chromix::verified::locateRestoreDynamic;
    assert(!locateRestoreDynamic(image, out) && out == base + 0x500);
    // Even a known Build ID must use the entry in this image.
    auto known = [&] {
        return chromix::verified::resolve(image, base, chromix::verified::chrome159[0].id, true, true);
    };
    const auto resolved = known();
    assert(!resolved.restore_error && resolved.restore == out);
    chromix::verified::LocatorCache hints{};
    const auto id = chromix::verified::chrome159[0].id;
    hints.resetFor(id, 159);
    assert(chromix::verified::resolve(image, base, id, true, true, 159, nullptr, &hints).restore == out);
    hints.seal();
    auto cached = [&] { return chromix::verified::resolve(image, base, id, true, true, 159, &hints); };
    assert(cached().restore_cached);
    auto reject = [&](std::string_view expected) {
        out = base + 0x500;
        const char* reason = locateRestoreDynamic(image, out);
        assert(reason && expected == reason && !out);
    };
    put(0x34c, 0u); // zero-length dispatch function
    reject("restore_not_found");
    put(0x34c, 0x20u);
    put(0x500, 0u);
    reject("restore_not_found");
    assert(!cached().restore);
    tail(0x410, 0x600);
    put(0x600, body);
    reject("restore_ambiguous"); // A changed prologue must not hide the first match.
    put(0x500, body);
    reject("restore_ambiguous");
    const auto ambiguous = known();
    assert(!cached().restore && !cached().restore_cached);
    assert(!ambiguous.restore && ambiguous.restore_error
           && std::string_view(ambiguous.restore_error) == "restore_ambiguous");
    put(0x600, 0u);
    reject("restore_ambiguous");
    put(0x40 + sizeof(marker) - 1, 'x');
    reject("restore_not_found");
    std::puts("PASS testDynamicRestoreLookup");
}

static void testRestoreSinglePtrTailCall() {
    alignas(4096) uint8_t page[4096]{};
    const uintptr_t base = reinterpret_cast<uintptr_t>(page);
    const uint32_t eh[5] = {0x3b031b01u, 0u, 1u, 0x100u, 0u};
    std::memcpy(page, eh, sizeof(eh));

    Elf64_Phdr phdrs[2]{};
    phdrs[0].p_type = PT_LOAD;
    phdrs[0].p_flags = PF_R | PF_X;
    phdrs[0].p_vaddr = 0;
    phdrs[0].p_filesz = sizeof(page);
    phdrs[0].p_memsz = sizeof(page);
    phdrs[1].p_type = PT_GNU_EH_FRAME;
    phdrs[1].p_flags = PF_R;
    phdrs[1].p_vaddr = 0;
    phdrs[1].p_filesz = sizeof(eh);
    phdrs[1].p_memsz = sizeof(eh);

    Image img;
    assert(img.init(base, phdrs, 2) && img.valid());

    auto checkSeq = [&](std::initializer_list<uint32_t> insns) -> bool {
        uint32_t off = 0;
        for (uint32_t w : insns) {
            std::memcpy(page + 0x100 + off, &w, sizeof(w));
            off += 4;
        }
        const Function vj{base + 0x100, off};
        return chromix::verified::detail::isSinglePtrTailCall(img, vj, off - 4);
    };

    // Valid single-pointer tail calls loading x0 before restoring frame and branching.
    assert(checkSeq({0xaa1303e0u, 0x910043ffu, 0xd50323bfu, 0x14000010u}));  // mov x0, x19; add sp, sp, #0x10; autiasp; b
    assert(checkSeq({0xf9400a60u, 0xa8c17bfdu, 0xd50323bfu, 0x14000010u}));  // ldr x0, [x19, #0x10]; ldp x29, x30, [sp], #0x10; autiasp; b
    assert(checkSeq({0xaa1303e0u, 0xf90003e1u, 0x910043ffu, 0x14000010u}));  // mov x0, x19; str x1, [sp]; add sp, sp, #0x10; b
    assert(checkSeq({0xaa1303e0u, 0xf81f0fe8u, 0x910043ffu, 0x14000010u}));  // mov x0, x19; str x8, [sp, #-16]!; add sp, sp, #0x10; b
    assert(checkSeq({0xaa1303e0u, 0xa9bf7bfdu, 0x910043ffu, 0x14000010u}));  // mov x0, x19; stp x29, x30, [sp, #-16]!; add sp, sp, #0x10; b

    // Reject non-x0 register moves/loads, shifted orr, argument register writes/writebacks, and missing epilogue.
    assert(!checkSeq({0xaa1303e8u, 0x910043ffu, 0xd50323bfu, 0x14000010u}));  // mov x8, x19
    assert(!checkSeq({0xaa1403f3u, 0x910043ffu, 0xd50323bfu, 0x14000010u}));  // mov x19, x20
    assert(!checkSeq({0xaa1e03fdu, 0x910043ffu, 0xd50323bfu, 0x14000010u}));  // mov x29, x30
    assert(!checkSeq({0xf9400a68u, 0x910043ffu, 0xd50323bfu, 0x14000010u}));  // ldr x8, [x19, #0x10]
    assert(!checkSeq({0xaa1307e0u, 0x910043ffu, 0xd50323bfu, 0x14000010u}));  // orr x0, xzr, x19, lsl #1
    assert(!checkSeq({0xaa1303e0u, 0xaa1403e1u, 0x910043ffu, 0x14000010u}));  // mov x1, x20
    assert(!checkSeq({0xaa1303e0u, 0xb9800261u, 0x910043ffu, 0x14000010u}));  // ldrsw x1, [x19]
    assert(!checkSeq({0xaa1303e0u, 0xf8008c28u, 0x910043ffu, 0x14000010u}));  // str x8, [x1, #8]!
    assert(!checkSeq({0xaa1303e0u, 0xa981785du, 0x910043ffu, 0x14000010u}));  // stp x29, x30, [x2, #16]!
    assert(!checkSeq({0xaa1303e0u, 0xa8c1787du, 0x910043ffu, 0x14000010u}));  // ldp x29, x30, [x3], #16
    assert(!checkSeq({0xaa1303e0u, 0x14000010u}));                            // missing epilogue
    std::puts("PASS testRestoreSinglePtrTailCall");
}

static void testRootSpecReads() {
    using namespace chromix::inheritance;
    using Array = std::vector<const std::string*>;
    struct Reader {
        int failAt = 0, reads = 0, refs = 0, strings = 0;
        bool pending = false;
        bool fail() {
            assert(!pending);
            pending = ++reads == failAt;
            return pending;
        }
        bool ExceptionCheck() const { return pending; }
        void ExceptionClear() { pending = false; }
        const char* GetStringUTFChars(const std::string* value, void*) {
            if (fail()) return nullptr;
            ++strings;
            return value->c_str();
        }
        void ReleaseStringUTFChars(const std::string*, const char*) { --strings; }
        int GetArrayLength(const Array* a) { return fail() ? 0 : a->size(); }
        int GetArrayLength(const std::string* s) { return fail() ? 0 : s->size(); }
        const std::string* GetObjectArrayElement(const Array* a, int i) {
            if (fail() || !a->at(i)) return nullptr;
            ++refs;
            return a->at(i);
        }
        void DeleteLocalRef(const std::string*) { --refs; }
        void GetByteArrayRegion(const std::string* s, int offset, int size, int8_t* out) {
            if (!fail()) std::memcpy(out, s->data() + offset, size);
        }
    };
    const std::string root = "root", one = "1", two = "2", empty, bytes("a\0b", 3);
    Array keys{&one, &two}, sources{&bytes, &bytes}, worlds{&empty, &two};
    auto read = [&](Reader& env) {
        auto spec = readRootSpec<const std::string*>(&env, &root, &keys, &sources, &worlds, 3);
        assert(!env.pending && env.refs == 0 && env.strings == 0);
        return spec;
    };
    Reader ok;
    auto full = read(ok);
    assert(full && full->flags == 3 && full->secret == root && full->scripts.size() == 2);
    assert(full->scripts[0].source == bytes && full->scripts[0].world_name.empty());
    assert(full->scripts[1].key == two && full->scripts[1].world_name == two);
    // Fail every individual read, including the last region after a complete first script.
    for (int i = 1; i <= ok.reads; ++i) {
        Reader failed{i};
        assert(!read(failed) && failed.reads == i);
    }
    worlds[1] = nullptr;
    assert(!read(ok));
    worlds.clear();
    assert(!read(ok));
    keys.clear();
    sources.clear();
    auto cleared = read(ok);
    assert(cleared && cleared->scripts.empty() && cleared->flags == 3);
}

static void testChunkedRootSpecReads() {
    using namespace chromix::inheritance;
    using Array = std::vector<const std::string*>;
    using IntArray = std::vector<int32_t>;
    struct Reader {
        int failAt = 0, reads = 0, refs = 0, strings = 0;
        bool pending = false;
        bool fail() {
            assert(!pending);
            pending = ++reads == failAt;
            return pending;
        }
        bool ExceptionCheck() const { return pending; }
        void ExceptionClear() { pending = false; }
        const char* GetStringUTFChars(const std::string* value, void*) {
            if (fail()) return nullptr;
            ++strings;
            return value->c_str();
        }
        void ReleaseStringUTFChars(const std::string*, const char*) { --strings; }
        int GetArrayLength(const Array* a) { return fail() ? 0 : static_cast<int>(a->size()); }
        int GetArrayLength(const IntArray* a) { return fail() ? 0 : static_cast<int>(a->size()); }
        int GetArrayLength(const std::string* s) { return fail() ? 0 : static_cast<int>(s->size()); }
        const std::string* GetObjectArrayElement(const Array* a, int i) {
            if (fail() || !a->at(static_cast<size_t>(i))) return nullptr;
            ++refs;
            return a->at(static_cast<size_t>(i));
        }
        void DeleteLocalRef(const std::string*) { --refs; }
        void GetByteArrayRegion(const std::string* s, int offset, int size, int8_t* out) {
            if (!fail()) std::memcpy(out, s->data() + offset, static_cast<size_t>(size));
        }
        void GetIntArrayRegion(const IntArray* a, int offset, int size, int32_t* out) {
            if (!fail()) std::memcpy(out, a->data() + offset, static_cast<size_t>(size) * sizeof(int32_t));
        }
    };

    const std::string root = "root", k1 = "k1", k2 = "k2", empty, w2 = "w2",
            head = "h", blob_key = "rt:1", tail = "t", inline_only("a\0b", 3);
    Array keys{&k1, &k2}, worlds{&empty, &w2};
    IntArray counts{3, 1};
    Array blob_keys{nullptr, &blob_key, nullptr, nullptr};
    Array chunk_bytes{&head, nullptr, &tail, &inline_only};

    auto read = [&](Reader& env) {
        auto spec = readChunkedRootSpec<const std::string*>(
                &env, &root, &keys, &worlds, &counts, &blob_keys, &chunk_bytes, 5);
        assert(!env.pending && env.refs == 0 && env.strings == 0);
        return spec;
    };
    Reader ok;
    auto full = read(ok);
    assert(full && full->flags == 5 && full->secret == root && full->scripts.size() == 2);
    assert(full->scripts[0].chunks.size() == 3);
    assert(full->scripts[0].chunks[0].blob_key.empty() && full->scripts[0].chunks[0].data == head);
    assert(full->scripts[0].chunks[1].blob_key == blob_key && !full->scripts[0].chunks[1].data.has_value());
    assert(full->scripts[0].chunks[2].blob_key.empty() && full->scripts[0].chunks[2].data == tail);
    assert(full->scripts[1].chunks.size() == 1 && full->scripts[1].chunks[0].data == inline_only);

    // Fault-inject every single JNI call to confirm zero leaked local refs/strings/exceptions.
    for (int i = 1; i <= ok.reads; ++i) {
        Reader failed{i};
        assert(!read(failed) && failed.reads == i);
    }

    // Inline chunk with null bytes must be rejected.
    chunk_bytes[0] = nullptr;
    assert(!read(ok));
    chunk_bytes[0] = &head;

    // Mismatched chunk count sum or negative count must be rejected.
    counts[0] = 2;
    assert(!read(ok));
    counts[0] = -1;
    assert(!read(ok));
    std::puts("PASS testChunkedRootSpecReads");
}

static void testNoteBounds() {
    uint32_t data[] = {4, 4, NT_GNU_BUILD_ID, 0x00554e47, 0x12345678};
    Elf64_Phdr headers[2]{};
    headers[0].p_type = PT_LOAD;
    headers[0].p_flags = PF_R;
    headers[1].p_type = PT_NOTE;
    headers[0].p_memsz = headers[1].p_memsz = sizeof(data);
    const auto base = reinterpret_cast<uintptr_t>(data);
    assert(extractBuildId(base, headers, 2) == "78563412");
    data[0] = UINT32_MAX;
    assert(extractBuildId(base, headers, 2).empty());
    data[0] = 4;
    headers[0].p_memsz--;
    assert(extractBuildId(base, headers, 2).empty());
    headers[1].p_vaddr = UINTPTR_MAX;
    assert(extractBuildId(base, headers, 2).empty());
}

static void testLocatorCache() {
    using namespace chromix::verified;

    const std::string path = "/tmp/chromix_unit_cache_" + std::to_string(static_cast<long>(getpid())) + ".bin";
    const std::string id = "0e8506b0ec015d70284040f1052f2ab5248d4541";
    LocatorCache rec{};
    rec.resetFor(id, 159);
    rec.flags = LocatorCache::kHasDownload | LocatorCache::kHasInheritance;
    rec.download_off = 0x1234;
    rec.release_off = 0x5678;
    assert(saveLocatorCache(path, rec));

    LocatorCache loaded{};
    assert(loadLocatorCache(path, id, 159, loaded));
    assert(loaded.download_off == 0x1234 && loaded.release_off == 0x5678);
    assert(!loadLocatorCache(path, id, 158, loaded));
    assert(!loadLocatorCache(path, "0000000000000000000000000000000000000000", 159, loaded));

    LocatorCacheSession invalid(path, "invalid", 159, true);
    LocatorCacheSession otherHost(path, id, 159, false);
    assert(!invalid.current() && !invalid.update() && invalid.commit());
    assert(!otherHost.current() && !otherHost.update() && otherHost.commit());
    LocatorCacheSession initial(path, id, 159, true);
    assert(initial.current() && initial.update());
    initial.service(0x1000, 0x1200, true);
    assert(initial.commit());
    LocatorCacheSession disabled(path, id, 159, true);
    assert(disabled.current()->flags == LocatorCache::kHasService);
    disabled.service(0, 0, false);
    assert(disabled.commit());
    assert(loadLocatorCache(path, id, 159, loaded) && loaded.service_off == 0x200);
    disabled.update()->flags |= LocatorCache::kHasInheritance;
    disabled.update()->attach_to_agent_off = 0x321;
    assert(disabled.commit());
    LocatorCacheSession inline_only(path, id, 159, true);
    inline_only.preserveUnscanned(false, false);
    assert(inline_only.update()->flags == LocatorCache::kHasInheritance);
    assert(inline_only.update()->attach_to_agent_off == 0x321);
    inline_only.service(0, 0, false);
    assert(inline_only.commit());
    LocatorCacheSession late(path, id, 159, true);
    late.preserveUnscanned(true, true);
    assert(late.update()->flags == LocatorCache::kHasService);
    assert(late.update()->service_off == 0x200);
    assert(late.commit());
    LocatorCacheSession rejected(path, id, 159, true);
    rejected.service(0x1000, 0, true);
    assert(rejected.commit() && !loadLocatorCache(path, id, 159, loaded));
    assert(saveLocatorCache(path, rec));

    // Corrupt a single byte and verify checksum rejection.
    {
        std::fstream f(path, std::ios::binary | std::ios::in | std::ios::out);
        assert(f.is_open());
        char b = 0;
        f.seekg(32);
        f.read(&b, 1);
        b ^= 0x5a;
        f.seekp(32);
        f.write(&b, 1);
    }
    assert(!loadLocatorCache(path, id, 159, loaded));
    std::remove(path.c_str());
    std::puts("PASS testLocatorCache");
}

int main() {
    testNoteBounds();
    testLocatorCache();
    using chromix::verified::detail::writesArgReg1to7;
    assert(writesArgReg1to7(0xf8200001u));  // ldadd x0, x1, [x0]
    assert(writesArgReg1to7(0xf8208002u));  // swp x0, x2, [x0]
    assert(writesArgReg1to7(0xf8200421u));  // authenticated load
    assert(writesArgReg1to7(0xf8408420u));  // ldr x0, [x1], #8
    assert(writesArgReg1to7(0xfc408420u));  // ldr d0, [x1], #8
    assert(writesArgReg1to7(0xacc00440u));  // ldp q0, q1, [x2], #0
    assert(!writesArgReg1to7(0xf90003e1u)); // str x1, [sp]
    assert(!writesArgReg1to7(0xf9400020u)); // ldr x0, [x1]
    testDynamicRestoreLookup();
    testRestoreSinglePtrTailCall();
    testDownloadDecisions();
    testInheritanceCache();
    testSharedBlobInheritanceCache();
    testRootSpecReads();
    testChunkedRootSpecReads();
    testPageField();
    testPageRestore();
    testCookieScriptIdExtraction();
    testCbor();
    if (const char* stable = std::getenv("CHROME_VERIFIED_LIBRARY"); stable && stable[0]) {
        testRealLibrary(stable, LibraryMode::Verified);
    }
    if (const char* dyn = std::getenv("CHROME_DYNAMIC_RESTORE_LIBRARY"); dyn && dyn[0]) {
        testRealLibrary(dyn, LibraryMode::DynamicRestoreOnly);
    }
    const char* lib = std::getenv("CHROME_DEVTOOLS_LIBRARY");
    if (lib && lib[0]) {
        testRealLibrary(lib);
    } else {
        std::printf("SKIP real library test (CHROME_DEVTOOLS_LIBRARY unset)\n");
    }
    return 0;
}
