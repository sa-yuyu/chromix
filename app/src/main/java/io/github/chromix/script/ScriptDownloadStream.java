// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** The file writer pulls the next renderer range only after the previous write succeeds. */
final class ScriptDownloadStream {
    private ScriptDownloadStream() {}

    static void transferTo(ScriptUpload.Reader source, long size, OutputStream output,
                           ScriptNetwork.Cancellation cancel, ScriptNetwork.Progress progress) throws IOException {
        transferTo(source, size, output, cancel, progress, System::nanoTime);
    }

    static void transferTo(ScriptUpload.Reader source, long size, OutputStream output,
                           ScriptNetwork.Cancellation cancel, ScriptNetwork.Progress progress,
                           LongSupplier clock) throws IOException {
        ScriptDownload.checkSize(size);
        long written = 0, lastProgress = 0;
        while (written < size) {
            int count = (int) Math.min(ScriptPortFrames.MAX_PULL, size - written);
            byte[] bytes = ScriptUpload.read(source, written, count, cancel, cancel.deadline);
            cancel.check();
            ScriptNetwork.remaining(cancel.deadline);
            output.write(bytes);
            written += bytes.length;
            long now = clock.getAsLong();
            if (written < size && (written == bytes.length || now - lastProgress >= TimeUnit.MILLISECONDS.toNanos(250))) {
                lastProgress = now;
                progress.update(written, size);
            }
        }
        cancel.check();
        output.flush();
        ScriptNetwork.remaining(cancel.deadline);
        cancel.check();
        progress.update(size, size);
    }
}
