// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.os.LocaleList;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia;
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.CameraState;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCaseGroup;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import com.google.zxing.RGBLuminanceSource;
import io.github.chromix.R;
import io.github.chromix.core.ReloadWorkers;
import java.net.URI;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static io.github.chromix.ui.NativeUi.dp;

/** All image processing stays in the module process. Only explicit navigation returns data. */
public final class QrScanActivity extends ComponentActivity {
    private final NativeUi ui = new NativeUi();
    private final ExecutorService worker = Executors.newSingleThreadExecutor(ReloadWorkers.named("QrDecoder"));
    private final ExecutorService photoWorker = Executors.newSingleThreadExecutor(ReloadWorkers.named("QrPhotoDecoder"));
    private final QrDecoder decoder = new QrDecoder();
    private FrameLayout root;
    private Bitmap backdrop;
    private PreviewView preview;
    private TextView hint;
    private ScanTool torch;
    private Camera camera;
    private ProcessCameraProvider provider;
    private Preview feed;
    private ImageAnalysis analysis;
    private boolean active, waiting, asked, sheet, lit;
    private volatile boolean multipleHintShown;
    private int generation;
    private Uri photo;
    private Future<?> photoTask;
    private android.content.Context strings;
    private String request;
    private final Runnable timeout = () -> message(R.string.qr_camera_error, false);
    private final Runnable photoTimeout = () -> message(R.string.qr_not_found, false);
    private final androidx.activity.result.ActivityResultLauncher<String> permission =
            registerForActivityResult(new RequestPermission(), granted -> {
                waiting = false;
                if (active) start();
            });
    private final androidx.activity.result.ActivityResultLauncher<PickVisualMediaRequest> picker =
            registerForActivityResult(new PickVisualMedia(), uri -> {
                waiting = false;
                photo = uri;
                if (active) start();
            });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!"com.android.chrome".equals(getCallingPackage())
                || (request = getIntent().getStringExtra(ChromeQrScan.REQUEST)) == null) {
            finish();
            return;
        }
        strings = this;
        String language = getIntent().getStringExtra(ChromeQrScan.LANGUAGE);
        if (language != null) {
            android.content.res.Configuration config = new android.content.res.Configuration();
            config.setLocales(LocaleList.forLanguageTags(language));
            strings = createConfigurationContext(config);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        applyDarkSystemBars();
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(18, 24, 32));
        NativeUi.applySystemBarInsets(root);
        setContentView(root);
        asked = state != null && state.getBoolean("asked");
        waiting = state != null && state.getBoolean("waiting");
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (sheet || photo != null) restart();
                else finish();
            }
        });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putBoolean("asked", asked);
        state.putBoolean("waiting", waiting);
        super.onSaveInstanceState(state);
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        if (root != null && !waiting && !sheet && !isFinishing()) start();
    }

    @Override protected void onPause() {
        active = false;
        stopWork();
        super.onPause();
    }

    private void applyDarkSystemBars() {
        var window = getWindow();
        if (window == null) return;
        int dark = Color.rgb(18, 24, 32);
        if (android.os.Build.VERSION.SDK_INT < 35) {
            window.setStatusBarColor(dark);
            window.setNavigationBarColor(dark);
        }
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            window.getDecorView();
            var ctrl = window.getInsetsController();
            if (ctrl != null) {
                int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ctrl.setSystemBarsAppearance(0, mask);
            }
        } else {
            @SuppressWarnings("deprecation")
            int flags = window.getDecorView().getSystemUiVisibility()
                    & ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            window.getDecorView().setSystemUiVisibility(flags);
        }
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        photoWorker.shutdownNow();
        backdrop = null;
        super.onDestroy();
    }

    private void stopWork() {
        generation++;
        if (root == null) return;
        root.removeCallbacks(timeout);
        root.removeCallbacks(photoTimeout);
        if (photoTask != null) photoTask.cancel(true);
        photoTask = null;
        if (camera != null) {
            camera.getCameraInfo().getCameraState().removeObservers(this);
            if (lit) camera.getCameraControl().enableTorch(false);
        }
        if (analysis != null) analysis.clearAnalyzer();
        if (provider != null && feed != null && analysis != null) provider.unbind(feed, analysis);
        camera = null;
        lit = false;
        analysis = null;
        feed = null;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void restart() {
        photo = null;
        sheet = false;
        start();
    }

    private void start() {
        if (!active || waiting || isFinishing()) return;
        stopWork();
        backdrop = null;
        int epoch = generation;
        if (photo != null) {
            readPhoto(photo, epoch);
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!asked) ask();
            else message(R.string.qr_permission, true);
            return;
        }
        root.removeAllViews();
        preview = new PreviewView(this);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        root.addView(preview);
        root.addView(new Finder());
        header();
        LinearLayout controls = new LinearLayout(this);
        boolean wide = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        controls.setGravity(Gravity.CENTER);
        if (wide) controls.setOrientation(LinearLayout.VERTICAL);
        controls.setPadding(0, 0, 0, wide ? 0 : dp(this, 20));
        torch = new ScanTool(this, Icon.FLASHLIGHT, strings.getString(R.string.qr_torch), this::toggleLight);
        torch.setVisibility(View.GONE);
        controls.addView(torch);
        controls.addView(new ScanTool(this, Icon.PHOTO, strings.getString(R.string.qr_photos), this::pick));
        hint = white(strings.getString(R.string.qr_aim), 14);
        hint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (wide) {
            root.addView(controls, new FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
                    Gravity.END | Gravity.CENTER_VERTICAL));
            root.addView(hint, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM));
        } else {
            LinearLayout footer = new LinearLayout(this);
            footer.setOrientation(LinearLayout.VERTICAL);
            hint.setPadding(0, 0, 0, dp(this, 12));
            footer.addView(hint, MATCH_PARENT, WRAP_CONTENT);
            footer.addView(controls, MATCH_PARENT, WRAP_CONTENT);
            root.addView(footer, new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM));
        }
        multipleHintShown = false;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        root.postDelayed(timeout, 12000);
        boolean[] connected = {false};
        preview.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob) -> {
            if (epoch != generation || r <= l || b <= t) return;
            if (!connected[0]) {
                connected[0] = true;
                try { connect(epoch); }
                catch (RuntimeException unavailable) { message(R.string.qr_camera_error, false); }
            } else if (or > ol && ob > ot && (r-l != or-ol || b-t != ob-ot)) {
                root.post(() -> { if (generation == epoch) start(); });
            }
        });
    }

    private void connect(int epoch) {
        var future = ProcessCameraProvider.getInstance(this);
        future.addListener(() -> {
            if (epoch != generation || !active) return;
            try {
                provider = future.get();
                feed = new Preview.Builder().build();
                feed.setSurfaceProvider(preview.getSurfaceProvider());
                analysis = new ImageAnalysis.Builder()
                        .setTargetResolution(new android.util.Size(1280, 960))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build();
                AtomicBoolean delivered = new AtomicBoolean();
                analysis.setAnalyzer(worker, frame -> analyze(epoch, delivered, frame));
                CameraSelector selector = provider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)
                        ? CameraSelector.DEFAULT_BACK_CAMERA : CameraSelector.DEFAULT_FRONT_CAMERA;
                camera = provider.bindToLifecycle(this, selector, new UseCaseGroup.Builder()
                        .setViewPort(java.util.Objects.requireNonNull(preview.getViewPort()))
                        .addUseCase(feed).addUseCase(analysis).build());
                torch.setVisibility(camera.getCameraInfo().hasFlashUnit() ? View.VISIBLE : View.GONE);
                camera.getCameraInfo().getCameraState().observe(this, state -> {
                    if (epoch != generation) return;
                    if (state.getType() == CameraState.Type.OPEN) root.removeCallbacks(timeout);
                    if (state.getError() != null
                            && state.getError().getType() == CameraState.ErrorType.CRITICAL) {
                        message(R.string.qr_camera_error, false);
                    }
                });
            } catch (Exception error) {
                message(R.string.qr_camera_error, false);
            }
        }, getMainExecutor());
    }

    private static int side(int w, int h) { return Math.min(w, h) * 74 / 100; }

    private void analyze(int epoch, AtomicBoolean delivered, ImageProxy frame) {
        try {
            if (delivered.get()) return;
            Rect crop = frame.getCropRect();
            int size = side(crop.width(), crop.height());
            ImageProxy.PlaneProxy y = frame.getPlanes()[0];
            QrDecoder.Match match = decoder.frame(y.getBuffer().duplicate(), y.getRowStride(),
                    crop.centerX() - size / 2, crop.centerY() - size / 2, size);
            if (match == null) {
                if (multipleHintShown) {
                    multipleHintShown = false;
                    runOnUiThread(() -> {
                        if (generation == epoch && hint != null) hint.setText(strings.getString(R.string.qr_aim));
                    });
                }
                return;
            }
            if (!delivered.compareAndSet(false, true)) return;
            runOnUiThread(() -> {
                if (generation != epoch) return;
                if (match.multiple()) {
                    multipleHintShown = true;
                    hint.setText(strings.getString(R.string.qr_multiple));
                    root.postDelayed(() -> delivered.set(false), 500);
                } else {
                    multipleHintShown = false;
                    result(match.text());
                }
            });
        } catch (RuntimeException failure) {
            runOnUiThread(() -> { if (generation == epoch) message(R.string.qr_camera_error, false); });
        } finally {
            frame.close();
        }
    }

    private void toggleLight() {
        if (camera == null) return;
        int epoch = generation;
        boolean next = !lit;
        torch.setEnabled(false);
        var task = camera.getCameraControl().enableTorch(next);
        task.addListener(() -> {
            if (epoch != generation) return;
            torch.setEnabled(true);
            try {
                task.get();
                lit = next;
                torch.setLit(lit, strings.getString(lit ? R.string.qr_torch_off : R.string.qr_torch));
            } catch (Exception failed) { hint.setText(strings.getString(R.string.qr_camera_error)); }
        }, getMainExecutor());
    }

    private void ask() {
        waiting = asked = true;
        permission.launch(Manifest.permission.CAMERA);
    }

    private void pick() {
        stopWork();
        waiting = true;
        try {
            picker.launch(new PickVisualMediaRequest.Builder().setMediaType(PickVisualMedia.ImageOnly.INSTANCE).build());
        } catch (RuntimeException unavailable) {
            waiting = false;
            message(R.string.qr_not_found, false);
        }
    }

    private void readPhoto(Uri uri, int epoch) {
        root.removeAllViews();
        header();
        root.addView(white(strings.getString(R.string.qr_loading), 16),
                new FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER));
        root.postDelayed(photoTimeout, 15000);
        photoTask = photoWorker.submit(() -> {
            QrDecoder.Match match = null;
            try {
                if ("content".equals(uri.getScheme())) match = decodePhoto(uri);
            } catch (Exception | OutOfMemoryError ignored) { }
            QrDecoder.Match found = match;
            runOnUiThread(() -> {
                if (epoch != generation) return;
                if (found == null || found.multiple())
                    message(found == null ? R.string.qr_not_found : R.string.qr_multiple, false);
                else result(found.text());
            });
        });
    }

    static int[] flattenOnWhite(int[] pixels) {
        for (int i = 0; i < pixels.length; i++) {
            int p = pixels[i];
            int a = (p >>> 24) & 0xff;
            if (a == 255) continue;
            if (a == 0) {
                pixels[i] = Color.WHITE;
                continue;
            }
            int inv = 255 - a;
            int r = (((p >>> 16) & 0xff) * a + 255 * inv + 127) / 255;
            int g = (((p >>> 8) & 0xff) * a + 255 * inv + 127) / 255;
            int b = ((p & 0xff) * a + 255 * inv + 127) / 255;
            pixels[i] = 0xff000000 | (r << 16) | (g << 8) | b;
        }
        return pixels;
    }

    private QrDecoder.Match decodePhoto(Uri uri) throws java.io.IOException {
        Bitmap image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), uri),
                (d, info, source) -> {
                    int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                    d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    d.setMemorySizePolicy(ImageDecoder.MEMORY_POLICY_LOW_RAM);
                    d.setTargetSampleSize(Math.max(1, (int) Math.ceil(Math.max(w, h) / 2048.0)));
                });
        try {
            int w = image.getWidth(), h = image.getHeight();
            int[] pixels = new int[w * h];
            image.getPixels(pixels, 0, w, 0, 0, w, h);
            // The camera worker may still be finishing a frame.
            return new QrDecoder().decode(new RGBLuminanceSource(w, h, flattenOnWhite(pixels)));
        } finally { image.recycle(); }
    }

    private void message(int title, boolean denied) {
        photo = null;
        LinearLayout box = panel(strings.getString(title));
        if (denied) {
            box.addView(NativeUi.dialogBody(this, strings.getString(R.string.qr_permission_help), false));
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA))
                action(box, R.string.qr_allow, true, this::ask);
            else action(box, R.string.qr_settings, true, () -> startActivity(new Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null))));
        } else action(box, R.string.qr_again, true, this::restart);
        action(box, R.string.qr_choose, false, this::pick);
    }

    private void result(String value) {
        photo = null;
        sheet = true;
        if (camera != null && preview != null && preview.isAttachedToWindow()) {
            // Keep a low-resolution backdrop only for this result. Never save the original frame.
            Bitmap frame = preview.getBitmap();
            if (frame != null) {
                backdrop = Bitmap.createScaledBitmap(frame, 24, 32, true);
                if (backdrop != frame) frame.recycle();
            }
        }
        root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        URI url = QrContent.link(value);
        LinearLayout box = panel(url == null ? strings.getString(R.string.qr_text) : url.getHost());
        if (url != null && "http".equalsIgnoreCase(url.getScheme()))
            box.addView(NativeUi.dialogBody(this, strings.getString(R.string.qr_http), false));
        if (url != null && "https".equalsIgnoreCase(url.getScheme()))
            box.addView(NativeUi.dialogBody(this, strings.getString(R.string.qr_link), false));
        TextView body = NativeUi.dialogBody(this, value, false);
        body.setPadding(0, dp(this, 8), 0, dp(this, 14));
        body.setSaveEnabled(false);
        box.addView(body);
        if (url != null) action(box, R.string.qr_open, true, () -> {
            setResult(RESULT_OK, new Intent().putExtra(ChromeQrScan.REQUEST, request)
                    .putExtra(ChromeQrScan.URL, value));
            finish();
        });
        action(box, R.string.qr_copy, url == null, () ->
                NativeUi.copyText(this, root, strings.getString(R.string.qr_scan), value, strings.getString(R.string.copied)));
        action(box, R.string.qr_again, false, this::restart);
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // Swipe also has an explicit, accessible rescan button.
    private LinearLayout panel(String title) {
        stopWork();
        root.removeAllViews();
        if (sheet && backdrop != null) {
            android.widget.ImageView background = new android.widget.ImageView(this);
            background.setImageBitmap(backdrop);
            background.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            background.setAlpha(.42f);
            root.addView(background);
        }
        header();
        ScrollView sheetView = new ScrollView(this);
        sheetView.setBackground(NativeUi.shape(this, NativeUi.dialogSurface(this), 28));
        LinearLayout box = NativeUi.dialogContainer(this);
        sheetView.addView(box);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                NativeUi.readableWidth(this, 480), WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        lp.topMargin = dp(this, 64);
        root.addView(sheetView, lp);
        if (sheet) {
            View handle = new View(this);
            handle.setBackground(NativeUi.shape(this, NativeUi.outlineVariant(this), 2));
            var grip = new LinearLayout.LayoutParams(dp(this, 36), dp(this, 4));
            grip.gravity = Gravity.CENTER_HORIZONTAL;
            grip.bottomMargin = dp(this, 14);
            box.addView(handle, grip);
            sheetView.setOnTouchListener(new View.OnTouchListener() {
                private float down = Float.NaN;
                @Override public boolean onTouch(View v, MotionEvent event) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        down = v.canScrollVertically(-1) ? Float.NaN : event.getRawY();
                    } else if (action == MotionEvent.ACTION_UP) {
                        boolean trigger = !Float.isNaN(down) && event.getRawY() - down > dp(v.getContext(), 72);
                        down = Float.NaN;
                        if (trigger) {
                            restart();
                            return true;
                        }
                    } else if (action == MotionEvent.ACTION_CANCEL) {
                        down = Float.NaN;
                    }
                    return false;
                }
            });
        }
        TextView heading = NativeUi.dialogTitle(this, title, false);
        heading.setAccessibilityHeading(true);
        box.addView(heading);
        sheetView.setAccessibilityPaneTitle(title);
        return box;
    }

    private void action(LinearLayout box, int name, boolean primary, Runnable run) {
        Button button = ui.button(this, primary);
        button.setText(strings.getString(name));
        button.setOnClickListener(v -> run.run());
        box.addView(button, MATCH_PARENT, WRAP_CONTENT);
    }

    private TextView white(String label, int sp) {
        TextView v = new TextView(this);
        v.setText(label);
        v.setTextColor(Color.WHITE);
        v.setTextSize(sp);
        v.setGravity(Gravity.CENTER);
        v.setShadowLayer(5, 0, 1, Color.BLACK);
        return v;
    }

    private void header() {
        root.addView(white(strings.getString(R.string.qr_scan), 20),
                new FrameLayout.LayoutParams(MATCH_PARENT, dp(this, 60), Gravity.TOP));
        ImageButton close = new ImageButton(this);
        close.setBackground(NativeUi.shape(this, 0x88000000, 24));
        close.setImageDrawable(new ChromeUiIcon(this, Icon.CLOSE, 24));
        close.setImageTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        close.setContentDescription(strings.getString(R.string.close));
        close.setOnClickListener(v -> finish());
        var lp = new FrameLayout.LayoutParams(dp(this, 48), dp(this, 48), Gravity.TOP | Gravity.START);
        lp.setMarginStart(dp(this, 12));
        lp.topMargin = dp(this, 6);
        root.addView(close, lp);
    }

    /** The caption can wrap independently of the circular icon and its touch target. */
    static final class ScanTool extends Button {
        private final Icon icon;

        ScanTool(android.content.Context context, Icon icon, String label, Runnable action) {
            super(context, null, android.R.attr.borderlessButtonStyle);
            this.icon = icon;
            setAllCaps(false);
            setText(label);
            setTextSize(14);
            setTextColor(Color.WHITE);
            setShadowLayer(5, 0, 1, Color.BLACK);
            setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            setBackground(null);
            setPadding(0, dp(context, 6), 0, dp(context, 6));
            setCompoundDrawablePadding(dp(context, 8));
            setOnClickListener(v -> action.run());
            setLayoutParams(new LinearLayout.LayoutParams(dp(context, 112), WRAP_CONTENT));
            setLit(false, label);
        }

        void setLit(boolean on, String actionLabel) {
            var context = getContext();
            int size = dp(context, 56);
            var circle = NativeUi.shape(context, on ? NativeUi.accent(context) : 0x99000000, 28);
            var glyph = new ChromeUiIcon(context, icon, 26);
            glyph.setTint(on ? NativeUi.onAccent(context) : Color.WHITE);
            var badge = new android.graphics.drawable.LayerDrawable(
                    new android.graphics.drawable.Drawable[]{circle, glyph});
            badge.setLayerGravity(1, Gravity.CENTER);
            badge.setLayerSize(1, glyph.getIntrinsicWidth(), glyph.getIntrinsicHeight());
            badge.setBounds(0, 0, size, size);
            setCompoundDrawables(null, badge, null, null);
            setContentDescription(actionLabel);
            setSelected(on);
        }

        @Override public void setPressed(boolean pressed) {
            super.setPressed(pressed);
            setAlpha(pressed ? .65f : 1f);
        }
    }

    private final class Finder extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path outside = new Path();
        private final RectF rect = new RectF();
        Finder() { super(QrScanActivity.this); }
        @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
            float r = side(w, h) / 2f;
            rect.set(w / 2f - r, h / 2f - r, w / 2f + r, h / 2f + r);
            outside.reset();
            outside.setFillType(Path.FillType.EVEN_ODD);
            outside.addRect(0, 0, w, h, Path.Direction.CW);
            outside.addRoundRect(rect, dp(getContext(), 18), dp(getContext(), 18), Path.Direction.CW);
        }
        @Override protected void onDraw(Canvas canvas) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x72000000);
            canvas.drawPath(outside, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(getContext(), 4));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(Color.WHITE);
            float corner = dp(getContext(), 18), arm = rect.width() / 6;
            canvas.save();
            canvas.translate(rect.centerX(), rect.centerY());
            for (int i = 0; i < 4; i++) {
                float edge = -rect.width() / 2;
                canvas.drawLine(edge, edge + arm, edge, edge + corner, paint);
                canvas.drawArc(edge, edge, edge + corner * 2, edge + corner * 2, 180, 90, false, paint);
                canvas.drawLine(edge + corner, edge, edge + arm, edge, paint);
                canvas.rotate(90);
            }
            canvas.restore();
        }
    }
}
