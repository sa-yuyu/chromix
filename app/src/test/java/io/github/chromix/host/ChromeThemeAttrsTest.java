package io.github.chromix.host;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public final class ChromeThemeAttrsTest {
    private static final int[] DARK_ANDROID_COLORS = {
            0x01060098, // colorOnSurface
            0x010600a1, // colorOnSurfaceVariant
            0x0106008b, // colorPrimary
            0x0106008c, // colorOnPrimary
            0x01060089, // colorPrimaryContainer
            0x01060097, // colorSurface
            0x0106009e, // colorSurfaceBright
            0x0106009c, // colorSurfaceContainerHigh
            0x0106009d, // colorSurfaceContainerHighest
            0x010600a2, // colorOutline
            0x010600c1, // colorOutlineVariant
            0x0106008d, // colorSecondaryContainer
            0x0106008e, // colorOnSecondaryContainer
            0x0106006c, // colorInverseSurface
            0x0106006d, // colorInverseOnSurface
            0x01060060, // colorInversePrimary
            0x010600a3, // colorError
            0x010600a4, // colorOnError
            0x010600a5, // colorErrorContainer
            0x010600a6  // colorOnErrorContainer
    };

    private static final int[] LIGHT_ANDROID_COLORS = {
            0x0106006d, // colorOnSurface
            0x01060076, // colorOnSurfaceVariant
            0x01060060, // colorPrimary
            0x01060061, // colorOnPrimary
            0x0106005e, // colorPrimaryContainer
            0x0106006c, // colorSurface
            0x01060073, // colorSurfaceBright
            0x01060071, // colorSurfaceContainerHigh
            0x01060072, // colorSurfaceContainerHighest
            0x01060077, // colorOutline
            0x010600c0, // colorOutlineVariant
            0x01060062, // colorSecondaryContainer
            0x01060063, // colorOnSecondaryContainer
            0x01060097, // colorInverseSurface
            0x01060098, // colorInverseOnSurface
            0x0106008b, // colorInversePrimary
            0x01060078, // colorError
            0x01060079, // colorOnError
            0x0106007a, // colorErrorContainer
            0x0106007b  // colorOnErrorContainer
    };

    @Test public void resolvesAllRolesFromStandardAndIndirectReferences() {
        Map<Integer, Integer> colorRefs = new LinkedHashMap<>();
        List<int[]> darkBag = new ArrayList<>();
        List<int[]> lightBag = new ArrayList<>();
        for (int i = 0; i < ChromeThemeAttrs.ROLES.length; i++) {
            int attrId = 0x7f050100 + i;
            int darkLeaf = 0x7f070200 + i;
            int darkAlias = 0x7f070300 + i;
            colorRefs.put(darkLeaf, DARK_ANDROID_COLORS[i]);
            colorRefs.put(darkAlias, darkLeaf);
            darkBag.add(new int[]{attrId, darkAlias});

            int lightLeaf = 0x7f070400 + i;
            colorRefs.put(lightLeaf, LIGHT_ANDROID_COLORS[i]);
            lightBag.add(new int[]{attrId, lightLeaf});
        }

        byte[] arsc = buildArsc(
                buildStandardColorType(colorRefs),
                buildStandardStyleType(List.of(darkBag, lightBag))
        );
        Map<String, Integer> resolved = ChromeThemeAttrs.scanTable(arsc);
        assertEquals(ChromeThemeAttrs.ROLES.length, resolved.size());
        for (int i = 0; i < ChromeThemeAttrs.ROLES.length; i++) {
            assertEquals(ChromeThemeAttrs.ROLES[i], Integer.valueOf(0x7f050100 + i), resolved.get(ChromeThemeAttrs.ROLES[i]));
        }
    }

    @Test public void resolvesAllRolesFromCompactOffset16AndSparseEntries() {
        Map<Integer, Integer> colorRefs = new LinkedHashMap<>();
        List<int[]> darkBag = new ArrayList<>();
        for (int i = 0; i < ChromeThemeAttrs.ROLES.length; i++) {
            int attrId = 0x7f050200 + i * 3;
            int colorIdx = i * 2 + 1; // sparse indices
            int colorId = 0x7f070000 | colorIdx;
            colorRefs.put(colorIdx, DARK_ANDROID_COLORS[i]);
            darkBag.add(new int[]{attrId, colorId});
        }

        byte[] arsc = buildArsc(
                buildSparseCompactColorType(colorRefs),
                buildOffset16StyleType(List.of(darkBag))
        );
        Map<String, Integer> resolved = ChromeThemeAttrs.scanTable(arsc);
        assertEquals(ChromeThemeAttrs.ROLES.length, resolved.size());
        for (int i = 0; i < ChromeThemeAttrs.ROLES.length; i++) {
            assertEquals(ChromeThemeAttrs.ROLES[i], Integer.valueOf(0x7f050200 + i * 3), resolved.get(ChromeThemeAttrs.ROLES[i]));
        }
    }

    @Test public void dropsAmbiguousRoleWhileKeepingUnambiguousRoles() {
        Map<Integer, Integer> colorRefs = new LinkedHashMap<>();
        List<int[]> darkBag = new ArrayList<>();
        for (int i = 0; i < ChromeThemeAttrs.ROLES.length; i++) {
            int attrId = 0x7f050100 + i;
            int colorId = 0x7f070100 + i;
            colorRefs.put(colorId, DARK_ANDROID_COLORS[i]);
            darkBag.add(new int[]{attrId, colorId});
        }
        // Map a second distinct attr ID to system_primary_dark (index 2 = colorPrimary)
        int duplicateColorId = 0x7f0701ff;
        colorRefs.put(duplicateColorId, DARK_ANDROID_COLORS[2]);
        darkBag.add(new int[]{0x7f050999, duplicateColorId});

        byte[] arsc = buildArsc(
                buildStandardColorType(colorRefs),
                buildStandardStyleType(List.of(darkBag))
        );
        Map<String, Integer> resolved = ChromeThemeAttrs.scanTable(arsc);
        assertNull(resolved.get("colorPrimary"));
        assertEquals(ChromeThemeAttrs.ROLES.length - 1, resolved.size());
        assertEquals(Integer.valueOf(0x7f050107), resolved.get("colorSurfaceContainerHigh"));
    }

    @Test public void handlesTruncatedAndCorruptTablesSafely() {
        assertTrue(ChromeThemeAttrs.scanTable(null).isEmpty());
        assertTrue(ChromeThemeAttrs.scanTable(new byte[0]).isEmpty());
        assertTrue(ChromeThemeAttrs.scanTable(new byte[]{1, 2, 3, 4}).isEmpty());
        byte[] garbage = new byte[128];
        for (int i = 0; i < garbage.length; i++) garbage[i] = (byte) (i * 31);
        assertTrue(ChromeThemeAttrs.scanTable(garbage).isEmpty());
    }

    @Test public void scansArchivedChrome158Theme() {
        File apk = new File(System.getProperty("chromix.themeApk", ""));
        assumeTrue("Missing archived Chrome 158.0.8127.107 arm64 base.apk", apk.isFile());
        Map<String, Integer> resolved = ChromeThemeAttrs.scan(List.of(apk));
        assertEquals(ChromeThemeAttrs.ROLES.length, resolved.size());
        assertEquals(Integer.valueOf(0x7f0501f7), resolved.get("colorSurfaceContainerHigh"));
        assertEquals(Integer.valueOf(0x7f0501f5), resolved.get("colorSurfaceBright"));
        assertEquals(Integer.valueOf(0x7f0501f4), resolved.get("colorSurface"));
        assertEquals(Integer.valueOf(0x7f0501d8), resolved.get("colorPrimary"));
        assertEquals(Integer.valueOf(0x7f0501ed), resolved.get("colorSecondaryContainer"));
        assertEquals(Integer.valueOf(0x7f0501c2), resolved.get("colorOnSecondaryContainer"));
        assertEquals(Integer.valueOf(0x7f0501d7), resolved.get("colorOutlineVariant"));
    }

    private static byte[] buildArsc(byte[]... typeChunks) {
        ByteArrayOutputStream pkgBody = new ByteArrayOutputStream();
        for (byte[] chunk : typeChunks) pkgBody.writeBytes(chunk);
        byte[] pkgBytes = pkgBody.toByteArray();

        int pkgHeaderSize = 288;
        int pkgSize = pkgHeaderSize + pkgBytes.length;
        ByteBuffer pkg = ByteBuffer.allocate(pkgSize).order(ByteOrder.LITTLE_ENDIAN);
        pkg.putShort((short) 0x0200);
        pkg.putShort((short) pkgHeaderSize);
        pkg.putInt(pkgSize);
        pkg.putInt(0x7f);
        pkg.position(pkgHeaderSize);
        pkg.put(pkgBytes);

        int tableHeaderSize = 12;
        int tableSize = tableHeaderSize + pkgSize;
        ByteBuffer table = ByteBuffer.allocate(tableSize).order(ByteOrder.LITTLE_ENDIAN);
        table.putShort((short) 0x0002);
        table.putShort((short) tableHeaderSize);
        table.putInt(tableSize);
        table.putInt(1);
        table.put(pkg.array());
        return table.array();
    }

    private static byte[] buildStandardColorType(Map<Integer, Integer> refsByResId) {
        int maxIdx = 0;
        for (int rid : refsByResId.keySet()) maxIdx = Math.max(maxIdx, rid & 0xFFFF);
        int entryCount = maxIdx + 1;
        int headerSize = 84;
        int entriesStart = headerSize + entryCount * 4;
        ByteArrayOutputStream entries = new ByteArrayOutputStream();
        ByteBuffer offsets = ByteBuffer.allocate(entryCount * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (int idx = 0; idx < entryCount; idx++) {
            Integer target = refsByResId.get(0x7f070000 | idx);
            if (target == null) {
                offsets.putInt(-1);
                continue;
            }
            offsets.putInt(entries.size());
            ByteBuffer entry = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
            entry.putShort((short) 8);  // size
            entry.putShort((short) 0);  // flags
            entry.putInt(0);            // key
            entry.putShort((short) 8);  // Res_value size
            entry.put((byte) 0);        // res0
            entry.put((byte) 1);        // TYPE_REFERENCE
            entry.putInt(target);
            entries.writeBytes(entry.array());
        }
        return finishTypeChunk(7, 0, entryCount, headerSize, entriesStart, offsets.array(), entries.toByteArray());
    }

    private static byte[] buildSparseCompactColorType(Map<Integer, Integer> refsByIdx) {
        int entryCount = refsByIdx.size();
        int headerSize = 84;
        int entriesStart = headerSize + entryCount * 4;
        ByteArrayOutputStream entries = new ByteArrayOutputStream();
        ByteBuffer offsets = ByteBuffer.allocate(entryCount * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (Map.Entry<Integer, Integer> item : refsByIdx.entrySet()) {
            offsets.putShort((short) (int) item.getKey());
            offsets.putShort((short) (entries.size() / 4));
            ByteBuffer entry = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
            entry.putShort((short) 0); // compact key
            entry.putShort((short) (0x0008 | (1 << 8))); // FLAG_COMPACT | TYPE_REFERENCE
            entry.putInt(item.getValue());
            entries.writeBytes(entry.array());
        }
        return finishTypeChunk(7, 0x01, entryCount, headerSize, entriesStart, offsets.array(), entries.toByteArray());
    }

    private static byte[] buildStandardStyleType(List<List<int[]>> bags) {
        int entryCount = bags.size();
        int headerSize = 84;
        int entriesStart = headerSize + entryCount * 4;
        ByteArrayOutputStream entries = new ByteArrayOutputStream();
        ByteBuffer offsets = ByteBuffer.allocate(entryCount * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (List<int[]> bag : bags) {
            offsets.putInt(entries.size());
            entries.writeBytes(encodeBag(bag));
        }
        return finishTypeChunk(0x15, 0, entryCount, headerSize, entriesStart, offsets.array(), entries.toByteArray());
    }

    private static byte[] buildOffset16StyleType(List<List<int[]>> bags) {
        int entryCount = bags.size() + 1;
        int headerSize = 84;
        int rawOffsetsBytes = entryCount * 2;
        int paddedOffsetsBytes = (rawOffsetsBytes + 3) & ~3;
        int entriesStart = headerSize + paddedOffsetsBytes;
        ByteArrayOutputStream entries = new ByteArrayOutputStream();
        ByteBuffer offsets = ByteBuffer.allocate(paddedOffsetsBytes).order(ByteOrder.LITTLE_ENDIAN);
        offsets.putShort((short) 0xFFFF); // NO_ENTRY at index 0
        for (List<int[]> bag : bags) {
            offsets.putShort((short) (entries.size() / 4));
            entries.writeBytes(encodeBag(bag));
        }
        return finishTypeChunk(0x15, 0x02, entryCount, headerSize, entriesStart, offsets.array(), entries.toByteArray());
    }

    private static byte[] encodeBag(List<int[]> bag) {
        ByteBuffer buf = ByteBuffer.allocate(16 + bag.size() * 12).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 16); // complex entry header size
        buf.putShort((short) 1);  // FLAG_COMPLEX
        buf.putInt(0);            // key
        buf.putInt(0);            // parent
        buf.putInt(bag.size());   // count
        for (int[] item : bag) {
            buf.putInt(item[0]);      // attrId
            buf.putShort((short) 8);  // Res_value size
            buf.put((byte) 0);        // res0
            buf.put((byte) 1);        // TYPE_REFERENCE
            buf.putInt(item[1]);      // targetResId
        }
        return buf.array();
    }

    private static byte[] finishTypeChunk(int typeId, int flags, int entryCount, int headerSize,
                                          int entriesStart, byte[] offsets, byte[] entries) {
        int totalSize = entriesStart + entries.length;
        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.putShort((short) 0x0201);
        buf.putShort((short) headerSize);
        buf.putInt(totalSize);
        buf.put((byte) typeId);
        buf.put((byte) flags);
        buf.putShort((short) 0);
        buf.putInt(entryCount);
        buf.putInt(entriesStart);
        buf.putInt(64); // ResTable_config size
        buf.position(headerSize);
        buf.put(offsets);
        buf.position(entriesStart);
        buf.put(entries);
        return buf.array();
    }
}
