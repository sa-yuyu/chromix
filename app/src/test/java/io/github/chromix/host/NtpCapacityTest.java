// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class NtpCapacityTest {
    @Rule public final TemporaryFolder files = new TemporaryFolder();
    private static final String BUILD = "000102030405060708090a0b0c0d0e0f10111213";

    private static void segment(ByteBuffer b, int i, int type, int flags, int off, int addr, int size) {
        int p = 64 + 56 * i;
        b.putInt(p, type).putInt(p + 4, flags).putLong(p + 8, off).putLong(p + 16, addr)
                .putLong(p + 32, size).putLong(p + 40, size);
    }

    private static ByteBuffer image() {
        var b = ByteBuffer.allocate(16384).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(0, 0x464c457f).put(4, (byte) 2).put(5, (byte) 1);
        b.putShort(16, (short) 3).putShort(18, (short) 183).putLong(32, 64)
                .putShort(54, (short) 56).putShort(56, (short) 5);
        segment(b, 0, 1, 5, 0, 0, 8192);
        segment(b, 1, 1, 6, 9216, 16384, 1024);
        segment(b, 2, 1, 6, 12288, 32768, 1024);
        segment(b, 3, 0x6474e552, 4, 9216, 16384, 1024);
        segment(b, 4, 4, 4, 512, 512, 36);
        b.position(512);
        b.putInt(4).putInt(20).putInt(3).putInt(0x00554e47);
        for (byte i = 0; i < 20; i++) b.put(i);
        b.position(4096);
        b.put("kNtpShortcutsRedesign".getBytes(StandardCharsets.US_ASCII));
        b.position(4608);
        b.put("max_shortcuts_in_expanded_state".getBytes(StandardCharsets.US_ASCII));
        b.putLong(12288, 4097);
        b.putLong(9216, 32768).putLong(9224, 4608).putLong(9232, 20);
        return b;
    }

    private File apk(ByteBuffer b) throws Exception {
        File file = files.newFile();
        try (var zip = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
            var entry = new ZipEntry("lib/arm64-v8a/libchrome.so");
            var crc = new CRC32();
            crc.update(b.array());
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(b.capacity());
            entry.setCrc(crc.getValue());
            zip.putNextEntry(entry);
            zip.write(b.array());
        }
        return file;
    }

    @Test public void resolvesVirtualAddressesAndRechecksCurrentBuild() throws Exception {
        File original = apk(image());
        String build = NtpCapacity.scan(original);
        assertEquals(BUILD, build);
        assertTrue(NtpCapacity.current(original, build));
        assertFalse(NtpCapacity.current(original, null));
        assertFalse(NtpCapacity.current(original, ""));
        File updated = apk(image().put(528, (byte) 42));
        assertFalse(NtpCapacity.current(updated, build));
        assertTrue(NtpCapacity.current(updated, NtpCapacity.scan(updated)));
    }

    @Test public void ignoresUnrelatedNamesAndAmbiguousParameters() throws Exception {
        assertEquals("", NtpCapacity.scan(apk(image().putLong(12288, 4096))));
        assertEquals("", NtpCapacity.scan(apk(image().putLong(9216, 32784))));
        assertEquals("", NtpCapacity.scan(apk(image().putLong(9232, 0))));
        assertEquals("", NtpCapacity.scan(apk(image().putLong(9248, 32768)
                .putLong(9256, 4608).putLong(9264, 20))));
    }

    @Test public void rejectsForeignAbiMissingBuildIdAndBadOffsets() throws Exception {
        assertEquals("", NtpCapacity.scan(apk(image().putShort(18, (short) 62))));
        assertEquals("", NtpCapacity.scan(apk(image().putInt(520, 1))));
        assertEquals("", NtpCapacity.scan(apk(image().putLong(128, Long.MAX_VALUE))));
        assertEquals("", NtpCapacity.scan(apk(image().putLong(9216, Long.MIN_VALUE))));
        assertEquals("", NtpCapacity.scan(apk(ByteBuffer.allocate(256))));
    }
}
