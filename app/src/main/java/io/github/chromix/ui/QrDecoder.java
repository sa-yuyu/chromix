// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.LuminanceSource;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.multi.qrcode.QRCodeMultiReader;
import java.nio.ByteBuffer;
import java.util.Map;

/** One reader per background worker. A null result means no decodable QR code. */
final class QrDecoder {
    private final QRCodeMultiReader reader = new QRCodeMultiReader();
    private byte[] luminance = new byte[0];

    record Match(String text, boolean multiple) {}

    Match frame(ByteBuffer data, int stride, int left, int top, int side) {
        if (side < 32 || stride < left + side) return null;
        int start = data.position() + stride * top + left;
        if (start + stride * (side - 1) + side > data.limit()) return null;
        if (luminance.length < side * side) luminance = new byte[side * side];
        for (int y = 0; y < side; y++) {
            data.position(start + y * stride);
            data.get(luminance, y * side, side);
        }
        return decode(new PlanarYUVLuminanceSource(luminance, side, side, 0, 0, side, side, false));
    }

    Match decode(LuminanceSource image) {
        try {
            Result[] codes = reader.decodeMultiple(new BinaryBitmap(new HybridBinarizer(image)),
                    Map.of(DecodeHintType.TRY_HARDER, Boolean.TRUE));
            if (codes.length == 0) return null;
            if (codes.length > 1) return new Match(null, true);
            String text = codes[0].getText();
            return text == null || text.isEmpty() ? null : new Match(text, false);
        } catch (NotFoundException none) {
            return null;
        } finally {
            reader.reset();
        }
    }
}
