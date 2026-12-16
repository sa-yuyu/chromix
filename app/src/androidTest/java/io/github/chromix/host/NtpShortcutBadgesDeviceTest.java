package io.github.chromix.host;

import android.test.InstrumentationTestCase;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

public final class NtpShortcutBadgesDeviceTest extends InstrumentationTestCase {
    public void testReusedPinRestoresOriginalTitleGravity() throws Throwable {
        runTestOnUiThread(() -> {
            var context = getInstrumentation().getTargetContext();
            var tiles = new FrameLayout(context);
            var tile = new FrameLayout(context);
            var pin = new ImageView(context);
            var title = new TextView(context);
            pin.setId(View.generateViewId());
            title.setId(View.generateViewId());
            title.setGravity(Gravity.TOP | Gravity.START);
            tile.addView(pin);
            tile.addView(title);
            tiles.addView(tile);

            var badges = new NtpShortcutBadges();
            badges.hide(tiles, pin.getId(), title.getId());
            assertEquals(View.GONE, pin.getVisibility());
            assertEquals(Gravity.TOP | Gravity.CENTER_HORIZONTAL, title.getGravity());
            pin.setVisibility(View.VISIBLE);
            badges.hide(tiles, pin.getId(), title.getId());
            assertEquals(View.GONE, pin.getVisibility());
            badges.restore(title.getId());
            assertEquals(View.VISIBLE, pin.getVisibility());
            assertEquals(Gravity.TOP | Gravity.START, title.getGravity());
        });
    }
}
