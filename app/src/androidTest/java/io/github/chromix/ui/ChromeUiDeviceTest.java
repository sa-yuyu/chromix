package io.github.chromix.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.test.InstrumentationTestCase;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.widget.TextView;
import io.github.chromix.R;
import java.util.Locale;

public final class ChromeUiDeviceTest extends InstrumentationTestCase {
    private Bitmap draw(Context context, Icon key) {
        ChromeUiIcon icon = new ChromeUiIcon(context, key);
        Bitmap bitmap = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, 72, 72);
        icon.draw(new Canvas(bitmap));
        return bitmap;
    }

    public void testGlyphsAreVisibleAndOnlyAddDrawsAPlus() {
        Context context = getInstrumentation().getTargetContext();
        Bitmap empty = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
        Bitmap add = draw(context, Icon.ADD);
        for (Icon key : Icon.values()) {
            Bitmap image = draw(context, key);
            assertFalse(key.name(), image.sameAs(empty));
            if (key != Icon.ADD) assertFalse(key.name(), image.sameAs(add));
        }
    }

    public void testLongDialogTextFitsNarrowScreens() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                for (boolean dark : new boolean[]{false, true}) {
                    Configuration config = new Configuration();
                    config.setLocale(locale);
                    config.fontScale = 1.5f;
                    config.uiMode = dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
                    Context base = getInstrumentation().getTargetContext().createConfigurationContext(config);
                    Context theme = new ContextThemeWrapper(base, dark ? android.R.style.Theme_Material
                            : android.R.style.Theme_Material_Light);
                    assertEquals(dark, NativeUi.dark(theme));
                    assertEquals(locale.equals(Locale.ENGLISH) ? "Match patterns (128)" : "匹配范围（128）",
                            theme.getString(R.string.match_patterns, 128));
                    String message = theme.getString(R.string.unsupported_declarations_script_will_not_run)
                            + "@require, @resource, @run-at, @grant, @connect";
                    TextView view = NativeUi.dialogBody(theme, message, false);
                    int width = NativeUi.dp(theme, 256);
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    view.layout(0, 0, width, view.getMeasuredHeight());
                    int last = view.getLineCount() - 1;
                    assertTrue(last > 0);
                    assertEquals(message.length(), view.getLayout().getLineEnd(last));
                    assertEquals(0, view.getLayout().getEllipsisCount(last));
                }
            }
        });
    }
}
