package io.github.chromix.ui;

import io.github.chromix.host.NativeDevToolsBridge;

import static io.github.chromix.ui.ModuleStrings.string;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import io.github.chromix.R;
import io.github.chromix.core.DownloadRequest;
import io.github.chromix.core.ExternalDownloader;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.BooleanSupplier;

/** One pending download. The chooser only changes the target held by this dialog. */
final class DownloadConfirmation {
    private final NativeScriptUi ui;
    private final Activity activity;
    private final Dialog dialog;
    private final LinearLayout root, content;
    private final android.widget.ScrollView scroll;
    private final LinearLayout header;
    private final LinearLayout actions;
    private final NativeUi material = new NativeUi();
    private final String address;
    private final Predicate<String> deliver;
    private final BooleanSupplier sourceCurrent;
    private final String defaultTarget;
    private NativePreferences.DropDown.Option currentOption;
    private String selected;
    private boolean deliveryFailed;
    private boolean choosing;
    private boolean submitting;
    private int revision;
    private long pendingDownload;
    private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable timeout = () -> closePending(false);

    DownloadConfirmation(NativeScriptUi ui, Activity activity, String address, String target,
            BooleanSupplier sourceCurrent, Predicate<String> deliver) {
        this.ui = ui;
        this.activity = activity;
        this.address = address;
        this.selected = target;
        this.defaultTarget = target;
        this.deliver = deliver;
        this.sourceCurrent = sourceCurrent;
        dialog = ui.dialog(activity, label(R.string.confirm_download_title), true);
        root = NativeUi.dialogContainer(dialog.getContext());
        root.setPaddingRelative(dp(22), dp(22), dp(22), dp(18));
        root.setClipToPadding(false);
        currentOption = targetOption(target);
        scroll = NativeUi.boundedScroll(root.getContext(), .62f);
        content = new LinearLayout(root.getContext());
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content);
        header = new LinearLayout(dialog.getContext());
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPaddingRelative(0, 0, 0, dp(16));
        root.addView(header);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, -2, 1));
        actions = new DialogActions(root.getContext());
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setPaddingRelative(0, dp(20), 0, 0);
        root.addView(actions);
    }

    private void closePending(boolean allow) {
        main.removeCallbacks(timeout);
        long id = pendingDownload;
        pendingDownload = 0;
        if (id == 0) return;
        NativeDevToolsBridge.finishDownload(id, allow);
        if (dialog.isShowing()) dialog.dismiss();
    }

    boolean show() {
        confirmation();
        dialog.setOnKeyListener((ignored, key, event) -> {
            if (!choosing || key != KeyEvent.KEYCODE_BACK) return false;
            if (event.getAction() == KeyEvent.ACTION_UP) confirmation();
            return true;
        });
        try {
            NativeUi.presentDialog(activity, dialog, root, 344);
            if (Build.VERSION.SDK_INT >= 33) {
                dialog.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, () -> {
                            if (choosing) confirmation(); else dialog.cancel();
                        });
            }
            if (!dialog.isShowing()) return false;
            dialog.setOnDismissListener(ignored -> closePending(false));
            pendingDownload = NativeDevToolsBridge.holdDownload();
            if (pendingDownload != 0) main.postDelayed(timeout, 60_000L);
            return true;
        } catch (RuntimeException failure) {
            dialog.dismiss();
            throw failure;
        }
    }

    private String label(int id) { return string(activity, id); }
    private int dp(int size) { return NativeUi.dp(activity, size); }

    private void page(boolean chooser) {
        choosing = chooser;
        revision++;
        header.removeAllViews();
        LinearLayout.LayoutParams headerSize = (LinearLayout.LayoutParams) header.getLayoutParams();
        headerSize.setMarginStart(chooser ? -dp(12) : 0);
        header.setLayoutParams(headerSize);
        content.removeAllViews();
        actions.removeAllViews();
        actions.setOrientation(LinearLayout.HORIZONTAL);
        scroll.scrollTo(0, 0);
        String title = label(chooser ? R.string.select_downloader : R.string.confirm_download_title);
        dialog.setTitle(title);
        root.setAccessibilityPaneTitle(title);
        TextView heading = NativeUi.dialogTitle(header.getContext(), title, false);
        heading.setTextSize(19);
        if (chooser) {
            ImageView back = new ImageView(header.getContext());
            ChromeUiIcon arrow = new ChromeUiIcon(header.getContext(), "返回");
            arrow.setAutoMirrored(true);
            arrow.setTint(NativeUi.color(header.getContext(), android.R.attr.textColorPrimary));
            back.setImageDrawable(arrow);
            back.setPadding(dp(12), dp(12), dp(12), dp(12));
            back.setContentDescription(label(R.string.back));
            NativeUi.selectable(back, 24);
            back.setOnClickListener(v -> confirmation());
            header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        }
        header.addView(heading);
        if (chooser) action(R.string.back, this::confirmation);
    }

    private void action(int title, Runnable click) {
        Button button = title == R.string.download ? material.button(root.getContext(), true) : material.tonalButton(root.getContext());
        button.setText(label(title));
        if (title == R.string.cancel) {
            button.setMinWidth(dp(84));
            button.setMinimumWidth(dp(84));
            button.setPaddingRelative(dp(20), 0, dp(20), 0);
        }
        button.setOnClickListener(v -> ui.attempt(activity, click));
        actions.addView(button, new LinearLayout.LayoutParams(-2, -2));
    }

    private NativePreferences.DropDown.Option targetOption(String pkg) {
        PackageManager pm = activity.getPackageManager();
        String name = pkg;
        Drawable icon = null;
        if (!pkg.isEmpty()) {
            try {
                var app = pm.getApplicationInfo(pkg, 0);
                name = pm.getApplicationLabel(app).toString();
                icon = pm.getApplicationIcon(app);
            } catch (PackageManager.NameNotFoundException ignored) { }
        }
        return ExternalDownloaderController.option(activity, new ExternalDownloader.App(pkg, name), icon);
    }

    private LinearLayout card(String glyph, Drawable appIcon, int size, boolean muted, boolean file) {
        Context ctx = content.getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setGravity(file ? Gravity.TOP : Gravity.CENTER_VERTICAL);
        row.setPaddingRelative(dp(16), dp(file ? 15 : 12), dp(14), dp(file ? 15 : 12));
        row.setBackground(NativeUi.shape(ctx, NativeUi.groupSurface(ctx), 20));
        ImageView icon = new ImageView(ctx);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        if (appIcon == null) {
            int color = muted ? NativeUi.surfaceHighest(ctx) : NativeUi.secondaryContainer(ctx);
            icon.setBackground(NativeUi.shape(ctx, color, 12));
            ChromeUiIcon vector = new ChromeUiIcon(ctx, glyph);
            vector.setTint(muted ? NativeUi.color(ctx, android.R.attr.textColorSecondary) : NativeUi.onSecondaryContainer(ctx));
            icon.setImageDrawable(vector);
            int pad = dp(8);
            icon.setPadding(pad, pad, pad, pad);
        } else {
            icon.setImageDrawable(appIcon);
        }
        LinearLayout.LayoutParams iconSize = new LinearLayout.LayoutParams(dp(size), dp(size));
        iconSize.setMarginEnd(dp(13));
        row.addView(icon, iconSize);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        if (!file) params.topMargin = dp(10);
        content.addView(row, params);
        return row;
    }

    private LinearLayout copy(LinearLayout row) {
        LinearLayout column = new LinearLayout(row.getContext());
        column.setOrientation(LinearLayout.VERTICAL);
        row.addView(column, new LinearLayout.LayoutParams(0, -2, 1));
        return column;
    }

    private TextView text(LinearLayout parent, String value, int size, boolean secondary) {
        Context ctx = parent.getContext();
        TextView view = new TextView(ctx);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(NativeUi.color(ctx, secondary ? android.R.attr.textColorSecondary : android.R.attr.textColorPrimary));
        parent.addView(view);
        return view;
    }

    private void confirmation() {
        page(false);
        URI uri = URI.create(address);
        String filename = DownloadRequest.previewFilename(uri);
        String host = uri.getHost();
        if (host == null) host = uri.getAuthority();
        boolean unknown = filename.isEmpty() || filename.equalsIgnoreCase(host);
        LinearLayout file = copy(card("文件", null, 40, unknown, true));
        TextView name = text(file, unknown ? label(R.string.download_filename_unknown) : filename, 15, unknown);
        name.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        name.setMaxLines(3);
        name.setEllipsize(TextUtils.TruncateAt.END);
        TextView source = text(file, host, 13, true);
        source.setPadding(0, dp(4), 0, 0);
        source.setSingleLine(true);
        source.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        if (unknown) text(file, label(R.string.download_filename_hint), 12, true).setPadding(0, dp(4), 0, 0);

        LinearLayout row = card("下载", currentOption.icon(), 36, false, false);
        Context ctx = row.getContext();
        LinearLayout labels = copy(row);
        LinearLayout caption = new LinearLayout(ctx);
        caption.setGravity(Gravity.CENTER_VERTICAL);
        labels.addView(caption);
        text(caption, label(R.string.downloader_label), 12, true);
        boolean temporary = !selected.equals(defaultTarget);
        if (temporary) {
            TextView chip = text(caption, label(R.string.download_for_this_time), 10, false);
            chip.setBackground(NativeUi.shape(ctx, NativeUi.secondaryContainer(ctx), 12));
            chip.setTextColor(NativeUi.onSecondaryContainer(ctx));
            chip.setPaddingRelative(dp(6), 0, dp(6), 0);
            ((LinearLayout.LayoutParams) chip.getLayoutParams()).setMarginStart(dp(6));
        }
        TextView app = text(labels, currentOption.title(), 15, false);
        app.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        app.setSingleLine(true);
        app.setEllipsize(TextUtils.TruncateAt.END);
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        row.setContentDescription(label(R.string.downloader_label) + " · " + currentOption.title()
                + (temporary ? " · " + label(R.string.download_for_this_time) : ""));
        View arrow = AboutPage.chevronView(ctx, NativeUi.color(ctx, android.R.attr.textColorSecondary));
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(arrow, new LinearLayout.LayoutParams(dp(20), dp(20)));
        NativeUi.selectable(row, 20);
        row.setOnClickListener(v -> choose());
        action(R.string.cancel, dialog::cancel);
        action(R.string.download, this::submit);
        if (dialog.isShowing() && !row.isInTouchMode()) row.requestFocus();
    }

    /** Keep the affirmative action trailing on one line, or first when stacked. */
    private static final class DialogActions extends LinearLayout {
        private final int gap;
        DialogActions(Context context) {
            super(context);
            gap = NativeUi.dp(context, 10);
            android.graphics.drawable.GradientDrawable spacer = new android.graphics.drawable.GradientDrawable();
            spacer.setColor(android.graphics.Color.TRANSPARENT);
            spacer.setSize(gap, gap);
            setDividerDrawable(spacer);
            setShowDividers(SHOW_DIVIDER_MIDDLE);
        }
        @Override protected void onMeasure(int width, int height) {
            if (getChildCount() == 2) {
                View first = getChildAt(0), last = getChildAt(1);
                int natural = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                first.measure(natural, natural);
                last.measure(natural, natural);
                boolean stack = MeasureSpec.getMode(width) != MeasureSpec.UNSPECIFIED
                        && first.getMeasuredWidth() + last.getMeasuredWidth() + gap > MeasureSpec.getSize(width);
                int direction = stack ? VERTICAL : HORIZONTAL;
                if (getOrientation() != direction) {
                    setOrientation(direction);
                    bringChildToFront(first);
                }
                for (int i = 0; i < 2; i++) {
                    LayoutParams lp = (LayoutParams) getChildAt(i).getLayoutParams();
                    boolean primary = i == (stack ? 0 : 1);
                    lp.width = stack ? LayoutParams.MATCH_PARENT : (primary ? 0 : LayoutParams.WRAP_CONTENT);
                    lp.weight = primary && !stack ? 1f : 0f;
                }
            }
            super.onMeasure(width, height);
        }
    }

    private void submit() {
        if (submitting || choosing || !dialog.isShowing()) return;
        if (!sourceCurrent.getAsBoolean()) {
            dialog.cancel();
            return;
        }
        submitting = true;
        try {
            if (pendingDownload != 0 && activity.getPackageName().equals(selected)) {
                closePending(true);
                return;
            }
            if (deliver.test(selected)) {
                dialog.dismiss();
                return;
            }
        } finally {
            submitting = false;
        }
        deliveryFailed = true;
        choose();
    }

    private void choose() {
        page(true);
        int request = revision;
        Context ctx = content.getContext();
        text(content, label(R.string.download_picker_once), 13, true).setPadding(0, 0, 0, dp(14));
        if (deliveryFailed) {
            TextView error = text(content, label(R.string.choose_another_downloader), 13, false);
            error.setTextColor(NativeUi.onErrorContainer(ctx));
            error.setBackground(NativeUi.shape(ctx, NativeUi.errorContainer(ctx), 14));
            error.setPadding(dp(12), dp(10), dp(12), dp(10));
            ((LinearLayout.LayoutParams) error.getLayoutParams()).bottomMargin = dp(12);
            error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        content.addView(list);
        List<String> builtins = new ArrayList<>();
        if (pendingDownload != 0 || io.github.chromix.host.ChromeHostResolver.has("download_in_chrome")) {
            builtins.add(activity.getPackageName());
        }
        builtins.add("");
        for (String pkg : builtins) addChoice(list, pkg, targetOption(pkg), builtins.indexOf(pkg), builtins.size(), true);
        LinearLayout loading = new LinearLayout(ctx);
        loading.setGravity(Gravity.CENTER_VERTICAL);
        loading.setPadding(0, dp(12), 0, 0);
        loading.addView(new ProgressBar(ctx), new LinearLayout.LayoutParams(dp(20), dp(20)));
        text(loading, label(R.string.download_picker_loading), 13, true).setPaddingRelative(dp(8), 0, 0, 0);
        content.addView(loading);
        ui.runFile(() -> {
            List<String> targets = new ArrayList<>(builtins);
            List<NativePreferences.DropDown.Option> options = new ArrayList<>();
            for (String pkg : builtins) options.add(targetOption(pkg));
            boolean enumerated = true;
            try {
                for (ExternalDownloader.App app : ExternalDownloader.applications(activity)) {
                    String pkg = app.packageName();
                    if (pkg.isEmpty() || pkg.equals(activity.getPackageName())) continue;
                    targets.add(pkg);
                    options.add(targetOption(pkg));
                }
            } catch (RuntimeException failure) {
                enumerated = false;
            }
            boolean complete = enumerated;
            ui.post(() -> {
                if (request != revision || !dialog.isShowing() || !ui.alive(activity)) return;
                content.removeView(loading);
                list.removeAllViews();
                boolean missing = complete && !targets.contains(selected);
                if (missing) {
                    targets.add(selected);
                    options.add(new NativePreferences.DropDown.Option(currentOption.title(),
                            label(R.string.download_target_removed), currentOption.icon()));
                }
                for (int i = 0; i < targets.size(); i++) {
                    addChoice(list, targets.get(i), options.get(i), i, targets.size(), !(missing && targets.get(i).equals(selected)));
                }
                if (!complete) text(content, label(R.string.could_not_load_download_apps), 13, true);
            });
        });
    }

    private void addChoice(LinearLayout list, String target, NativePreferences.DropDown.Option option,
            int index, int count, boolean available) {
        LinearLayout item = NativePreferences.pickerRow(list.getContext(), option, "下载", available && selected.equals(target), index, count);
        if (available) {
            item.setOnClickListener(v -> {
                selected = target;
                currentOption = option;
                deliveryFailed = false;
                confirmation();
            });
        } else {
            item.setEnabled(false);
            item.setAlpha(.55f);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        if (index > 0) params.topMargin = dp(3);
        list.addView(item, params);
    }
}
