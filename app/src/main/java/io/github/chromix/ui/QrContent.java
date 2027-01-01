// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.core.RemoteUrls;
import java.net.URI;

final class QrContent {
    private QrContent() {}

    static URI link(String text) {
        if (text == null || text.length() > 4096 || text.indexOf('\\') >= 0) return null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) return null;
        }
        return RemoteUrls.webUri(text);
    }
}
