// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.io.IOException;
import java.io.OutputStream;

/** The file writer pulls the next renderer range only after the previous write succeeds. */
final class ScriptDownloadStream {
    private ScriptDownloadStream() {}

    static void transferTo(ScriptUpload.Reader source, int size, OutputStream output,
                           ScriptNetwork.Cancellation cancel, ScriptNetwork.Progress progress) throws IOException {
        ScriptDownload.checkSize(size);
        int written = 0;
        while (written < size) {
            int count = Math.min(ScriptUpload.CHUNK_BYTES, size - written);
            byte[] bytes = ScriptUpload.read(source, written, count, cancel, cancel.deadline);
            cancel.check();
            ScriptNetwork.remaining(cancel.deadline);
            output.write(bytes);
            written += count;
            if (written < size) progress.update(written, size);
        }
        cancel.check();
        output.flush();
        ScriptNetwork.remaining(cancel.deadline);
        cancel.check();
        progress.update(size, size);
    }
}
