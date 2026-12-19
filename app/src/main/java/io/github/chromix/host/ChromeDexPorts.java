// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.function.Predicate;
import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.iface.Method;
import static io.github.chromix.host.ChromeDexIndex.*;

/** Match the shipped R8 contracts, including the concrete callback type chosen by R8. */
final class ChromeDexPorts {
    private static final String WEB = "Lorg/chromium/content/browser/webcontents/WebContentsImpl;";
    private static final String IMPL = "Lorg/chromium/content/browser/AppWebMessagePort;";
    private static final String PORT = "Lorg/chromium/content_public/browser/MessagePort;";
    private static final String PORTS = "[" + PORT;
    private static final String PAYLOAD = "Lorg/chromium/content_public/browser/MessagePayload;";
    private static final String CODEC = "Lorg/chromium/content/browser/MessagePayloadJni;";
    private final ChromeDexIndex index;

    ChromeDexPorts(ChromeDexIndex index) { this.index = index; }

    void discover() {
        index.resolve("port_pair", () -> declared(CONTENTS, WEB, m -> signature(m, PORTS)));
        index.resolve("port_post", () -> declared(CONTENTS, WEB,
                m -> signature(m, "V", PAYLOAD, STRING, STRING, PORTS)));
        index.resolve("port_begin", () -> declared(PORT, IMPL, this::callbackSetter));
        index.resolve("port_send", () -> declared(PORT, IMPL, m -> signature(m, "V", PAYLOAD)));
        index.resolve("port_close", () -> declared(PORT, IMPL, m -> m.getName().equals("close") && signature(m, "V")));
        // Some builds append a nullable senderOrigin. Payload and transferred ports keep their slots.
        index.resolve("port_receive", () -> unique(index.methods(IMPL), m -> instance(m)
                && m.getImplementation() != null && m.getName().equals("onMessage")
                && (signature(m, "V", PAYLOAD, PORTS) || signature(m, "V", PAYLOAD, PORTS, STRING))));
        index.resolve("port_pack", () -> codec(PAYLOAD, "[B"));
        index.resolve("port_text", () -> codec(PAYLOAD, STRING));
        index.resolve("port_unpack", () -> codec("[B", PAYLOAD));

        // Only direct iframe delivery needs these two methods.
        index.resolve("port_frames", () -> declared(RFH, FRAME, m -> signature(m, "Ljava/util/List;")));
        index.resolve("port_root", () -> declared(RFH, FRAME,
                m -> m.getName().equals("getMainFrame") && signature(m, RFH)));
    }

    private Method declared(String contract, String owner, Predicate<Method> matches) {
        if (!index.implementsType(owner, contract)) throw new IllegalStateException("Missing port contract");
        Method declaration = unique(index.methods(contract), m -> instance(m) && matches.test(m));
        return unique(index.methods(owner), m -> instance(m) && m.getImplementation() != null
                && m.getName().equals(declaration.getName()) && m.getReturnType().equals(declaration.getReturnType())
                && m.getParameterTypes().equals(declaration.getParameterTypes()));
    }

    private boolean callbackSetter(Method method) {
        if (!method.getReturnType().equals("V") || method.getParameterTypes().size() != 1) return false;
        String type = method.getParameterTypes().get(0).toString();
        if (type.equals(PAYLOAD)) return false;
        var marker = index.classes.get(type);
        // The marker is allocated without running a constructor. Never substitute an arbitrary class.
        return marker != null && AccessFlags.SYNTHETIC.isSet(marker.getAccessFlags())
                && AccessFlags.FINAL.isSet(marker.getAccessFlags())
                && !AccessFlags.ABSTRACT.isSet(marker.getAccessFlags())
                && "Ljava/lang/Object;".equals(marker.getSuperclass()) && marker.getInterfaces().isEmpty();
    }

    private Method codec(String result, String argument) {
        return unique(index.methods(CODEC), m -> !instance(m) && signature(m, result, argument));
    }
}
