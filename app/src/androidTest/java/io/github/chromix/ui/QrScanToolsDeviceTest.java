// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.res.Configuration;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.widget.LinearLayout;
import io.github.chromix.R;
import java.util.Locale;

public final class QrScanToolsDeviceTest extends InstrumentationTestCase {
    public void testEqualCirclesAndStableTorchLabel() throws Throwable {
        runTestOnUiThread(() -> {
            var base = getInstrumentation().getTargetContext();
            for (Locale language : new Locale[]{Locale.US, Locale.SIMPLIFIED_CHINESE}) {
                for (int mode : new int[]{Configuration.UI_MODE_NIGHT_YES, Configuration.UI_MODE_NIGHT_NO}) {
                    Configuration config = new Configuration(base.getResources().getConfiguration());
                    config.setLocale(language);
                    config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | mode;
                    config.fontScale = 1.5f;
                    var context = base.createConfigurationContext(config);
                    var row = new LinearLayout(context);
                    String label = context.getString(R.string.qr_torch);
                    var torch = new QrScanActivity.ScanTool(context, Icon.FLASHLIGHT, label, () -> {});
                    var photos = new QrScanActivity.ScanTool(context, Icon.PHOTO,
                            context.getString(R.string.qr_photos), () -> {});
                    row.addView(torch);
                    row.addView(photos);
                    int first = -1;
                    for (boolean on : new boolean[]{false, true, false}) {
                        String action = on ? context.getString(R.string.qr_torch_off) : label;
                        torch.setLit(on, action);
                        row.measure(View.MeasureSpec.makeMeasureSpec(NativeUi.dp(context, 320),
                                View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED);
                        row.layout(0, 0, row.getMeasuredWidth(), row.getMeasuredHeight());
                        assertEquals(label, torch.getText().toString());
                        assertEquals(action, torch.getContentDescription());
                        assertEquals(on, torch.isSelected());
                        assertEquals(torch.getWidth(), photos.getWidth());
                        if (first == -1) first = photos.getLeft();
                        assertEquals(first, photos.getLeft());
                        for (var tool : new QrScanActivity.ScanTool[]{torch, photos}) {
                            var badge = tool.getCompoundDrawables()[1].getBounds();
                            assertEquals(NativeUi.dp(context, 56), badge.width());
                            assertEquals(badge.width(), badge.height());
                        }
                    }
                }
            }
        });
    }
}
