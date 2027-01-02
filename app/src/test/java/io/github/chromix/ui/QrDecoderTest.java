package io.github.chromix.ui;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.qrcode.QRCodeWriter;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public final class QrDecoderTest {
    private static void draw(byte[] pixels, int x, String text) throws Exception {
        var matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 150, 150);
        for (int y = 0; y < 150; y++) for (int i = 0; i < 150; i++)
            if (matrix.get(i, y)) pixels[7 + (100 + y) * 400 + x + i] = 0;
    }

    @Test public void recognizesCroppedStridedFrameAndRejectsMultiple() throws Exception {
        byte[] pixels = new byte[7 + 400 * 360];
        Arrays.fill(pixels, (byte) 255);
        var decoder = new QrDecoder();
        var bytes = ByteBuffer.wrap(pixels);
        bytes.position(7);
        assertNull(decoder.frame(bytes.duplicate(), 400, 10, 10, 340));
        draw(pixels, 17, "https://example.com/guide");
        assertEquals("https://example.com/guide", decoder.frame(bytes.duplicate(), 400, 10, 10, 340).text());
        draw(pixels, 194, "hello");
        assertTrue(decoder.frame(bytes.duplicate(), 400, 10, 10, 340).multiple());
        assertNull(decoder.frame(bytes.duplicate(), 400, 10, 10, 355));
    }

    @Test public void flattensTransparentQrBackgroundToWhiteBeforeDecoding() throws Exception {
        var matrix = new QRCodeWriter().encode("https://example.com/png", BarcodeFormat.QR_CODE, 150, 150);
        int size = 190;
        int[] pixels = new int[size * size]; // all 0x00000000 (transparent)
        int blackIndex = -1;
        for (int y = 0; y < 150; y++) for (int x = 0; x < 150; x++) {
            if (matrix.get(x, y)) {
                int idx = (y + 20) * size + (x + 20);
                pixels[idx] = 0xff000000;
                if (blackIndex < 0) blackIndex = idx;
            }
        }
        assertTrue(blackIndex >= 0);
        var decoder = new QrDecoder();
        // Raw transparent ARGB becomes solid black without alpha flattening.
        assertNull(decoder.decode(new com.google.zxing.RGBLuminanceSource(size, size, pixels)));
        int[] flattened = QrScanActivity.flattenOnWhite(pixels.clone());
        assertEquals(0xffffffff, flattened[0]);
        assertEquals(0xff000000, flattened[blackIndex]);
        assertEquals("https://example.com/png",
                decoder.decode(new com.google.zxing.RGBLuminanceSource(size, size, flattened)).text());
    }

    @Test public void linksRequireExplicitWebSchemeAndHost() {
        for (String input : new String[]{"", "hello", "WIFI:T:WPA", "intent://example.com", "javascript:alert(1)",
                "file:///abc", "https://user@example.com", "https://x:65536", "http://foo\\@bar", "https://x/\u202e",
                "https://x/\n", "https://x/" + "a".repeat(5000)}) assertNull(QrContent.link(input));
        assertEquals("example.com", QrContent.link("https://example.com/a?q=1#part").getHost());
        assertNotNull(QrContent.link("http://127.0.0.1:8080/"));
    }
}
