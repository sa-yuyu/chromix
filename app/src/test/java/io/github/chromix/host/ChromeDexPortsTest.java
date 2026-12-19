// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.ImmutableMethodImplementation;
import org.jf.dexlib2.immutable.ImmutableMethodParameter;
import org.junit.Test;

public final class ChromeDexPortsTest {
    private static final String PORT = "Lorg/chromium/content_public/browser/MessagePort;";
    private static final String IMPL = "Lorg/chromium/content/browser/AppWebMessagePort;";
    private static final String WEB = "Lorg/chromium/content/browser/webcontents/WebContentsImpl;";
    private static final String PAYLOAD = "Lorg/chromium/content_public/browser/MessagePayload;";
    private static final String MARKER = "LRenamedCallback;";
    private static final String ARRAY = "[" + PORT;

    private static ImmutableMethod method(String owner, String name, String result, String... args) {
        return new ImmutableMethod(owner, name, Arrays.stream(args)
                .map(type -> new ImmutableMethodParameter(type, Set.of(), null)).toList(), result, 1,
                Set.of(), Set.of(), new ImmutableMethodImplementation(6, List.of(), List.of(), List.of()));
    }

    private static ImmutableClassDef type(String owner, String contract, ImmutableMethod... methods) {
        return new ImmutableClassDef(owner, 1, "Ljava/lang/Object;", contract == null ? List.of() : List.of(contract),
                null, Set.of(), List.of(), List.of(methods));
    }

    @Test public void renamedImplementationsMustMatchTheirInterfaces() {
        String contents = ChromeDexIndex.CONTENTS;
        String text = ChromeDexIndex.STRING;
        var result = ChromeDexIndex.scanClasses(List.of(
                type(contents, null, method(contents, "make", ARRAY),
                        method(contents, "post", "V", PAYLOAD, text, text, ARRAY)),
                type(WEB, contents, method(WEB, "make", ARRAY), method(WEB, "decoy", ARRAY),
                        method(WEB, "post", "V", PAYLOAD, text, text, ARRAY)),
                type(ChromeDexIndex.RFH, null, method(ChromeDexIndex.RFH, "all", "Ljava/util/List;")),
                type(ChromeDexIndex.FRAME, ChromeDexIndex.RFH,
                        method(ChromeDexIndex.FRAME, "different", "Ljava/util/List;"))));
        assertEquals("make", result.members().get("port_pair").name());
        assertEquals("post", result.members().get("port_post").name());
        assertTrue(result.failures().containsKey("port_frames"));
    }

    @Test public void ambiguousChannelFactoriesAreRejected() {
        String wc = ChromeDexIndex.CONTENTS;
        var result = ChromeDexIndex.scanClasses(List.of(
                type(wc, null, method(wc, "one", ARRAY), method(wc, "two", ARRAY)),
                type(WEB, wc, method(WEB, "one", ARRAY), method(WEB, "two", ARRAY))));
        assertTrue(result.failures().containsKey("port_pair"));
    }

    private static ChromeDexIndex.Result callbacks(int flags, String... args) {
        var marker = new ImmutableClassDef(MARKER, flags, "Ljava/lang/Object;", List.of(),
                null, Set.of(), List.of(), List.of());
        return ChromeDexIndex.scanClasses(List.of(marker,
                type(PORT, null, method(PORT, "listen", "V", MARKER), method(PORT, "write", "V", PAYLOAD)),
                type(IMPL, PORT, method(IMPL, "listen", "V", MARKER), method(IMPL, "write", "V", PAYLOAD),
                        method(IMPL, "onMessage", "V", args))));
    }

    @Test public void onlyConcreteR8MarkersAndReviewedCallbackLayoutsAreAccepted() {
        var ok = callbacks(0x1011, PAYLOAD, ARRAY);
        var begin = ok.members().get("port_begin");
        assertEquals(List.of(MARKER), begin.parameters());
        assertEquals(begin, ChromeDexIndex.Member.decode(begin.encode()));
        assertEquals("write", ok.members().get("port_send").name());
        assertTrue(ok.members().containsKey("port_receive"));
        assertTrue(callbacks(0x11, PAYLOAD, ARRAY).failures().containsKey("port_begin"));
    }

    @Test public void receiverAllowsOnlyTheOptionalTrailingSenderOrigin() {
        String text = ChromeDexIndex.STRING;
        var receiver = callbacks(0x1011, PAYLOAD, ARRAY, text).members().get("port_receive");
        assertNotNull(receiver);
        assertEquals(List.of(PAYLOAD, ARRAY, text), receiver.parameters());
        assertEquals(receiver, ChromeDexIndex.Member.decode(receiver.encode()));
        assertTrue(callbacks(0x1011, PAYLOAD, text, ARRAY).failures().containsKey("port_receive"));
        assertTrue(callbacks(0x1011, PAYLOAD, ARRAY, "I").failures().containsKey("port_receive"));
        assertTrue(callbacks(0x1011, PAYLOAD, ARRAY, text, text).failures().containsKey("port_receive"));
    }

    @Test public void ambiguousMessageReceiversDoNotInstallAHook() {
        var result = ChromeDexIndex.scanClasses(List.of(type(IMPL, PORT,
                method(IMPL, "onMessage", "V", PAYLOAD, ARRAY),
                method(IMPL, "onMessage", "V", PAYLOAD, ARRAY, ChromeDexIndex.STRING))));
        assertFalse(result.members().containsKey("port_receive"));
    }

    @Test public void onlyChildDeliveryNeedsFrameBindingsAndNativeSupport() {
        assertTrue(ChromeMessagePort.supports(true, key -> !key.equals("port_frames") && !key.equals("port_root"),
                () -> { throw new AssertionError("main frame queried JNI"); }));
        assertFalse(ChromeMessagePort.supports(false, key -> !key.equals("port_frames"), () -> true));
        assertFalse(ChromeMessagePort.supports(false, key -> true, () -> false));
        assertFalse(ChromeMessagePort.supports(false, key -> true, () -> { throw new UnsatisfiedLinkError(); }));
        assertTrue(ChromeMessagePort.supports(false, key -> true, () -> true));
        for (boolean main : new boolean[]{true, false}) {
            assertFalse(ChromeMessagePort.supports(main, key -> !key.equals("port_receive"), () -> true));
        }
    }
}
