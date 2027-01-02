// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.TextView;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.SearchEnginePolicy;
import io.github.chromix.host.SearchEnginePolicy.Engine;
import java.lang.ref.WeakReference;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** The NTP icon lives in the native status slot but outside Chrome's input-session crossfade. */
final class NewTabEngineIcon implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    final Activity owner;
    final ViewGroup slot;
    private final NativeScriptUi ui;
    private final TextView field;
    private final View container;
    private final View locationBar;
    private final ImageView image;
    final boolean tablet;
    private final BooleanSupplier applies;
    private final Consumer<Engine> select;
    private final Rect bounds = new Rect();
    private final int size;
    private boolean attached;
    private Drawable glyph;
    private OmniboxEngineDropdown dropdown;
    private String keyword = "";
    private WeakReference<Object> tab = new WeakReference<>(null);

    NewTabEngineIcon(NativeScriptUi ui, Activity owner, TextView field, ViewGroup slot,
            View container, ImageView image, boolean tablet, BooleanSupplier applies, Consumer<Engine> select) {
        this.ui = ui;
        this.owner = owner;
        this.field = field;
        this.slot = slot;
        this.container = container;
        this.locationBar = slot.getParent() instanceof View parent ? parent : null;
        this.image = image;
        this.tablet = tablet;
        this.applies = applies;
        this.select = select;
        size = NativeUi.dp(slot.getContext(), 20);
    }

    boolean attached() { return attached; }

    void attach() {
        attached = true;
        field.addOnAttachStateChangeListener(this);
        field.getViewTreeObserver().addOnPreDrawListener(this);
    }

    void detach() {
        if (!attached) return;
        attached = false;
        dismiss();
        field.removeOnAttachStateChangeListener(this);
        ViewTreeObserver observer = field.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(this);
        clearGlyph();
    }

    private void clearGlyph() {
        if (glyph != null) {
            slot.getOverlay().remove(glyph);
            if (image.getAlpha() == 0f) image.setAlpha(1f);
            glyph = null;
        }
    }

    @Override public void onViewAttachedToWindow(View v) {}
    @Override public void onViewDetachedFromWindow(View v) { detach(); }

    boolean idle() {
        return attached && field.isAttachedToWindow() && !field.hasFocus() && field.length() == 0
                && ui.alive(owner) && applies.getAsBoolean();
    }

    static void restoreVisibility(View slot, ImageView image) {
        if (slot.getVisibility() != View.VISIBLE) slot.setVisibility(View.VISIBLE);
        if (slot.getAlpha() != 1f) slot.setAlpha(1f);
        if (image.getVisibility() != View.VISIBLE) image.setVisibility(View.VISIBLE);
        if (image.getAlpha() != 1f) image.setAlpha(1f);
    }

    @Override public boolean onPreDraw() {
        if (field.hasFocus() || field.length() != 0) {
            if (tablet && !field.hasFocus() && !keyword.isEmpty()) select.accept(null);
            detach();
            return true;
        }
        if (!attached || (slot.isAttachedToWindow() && !image.isAttachedToWindow())) return true;
        if (!tablet) {
            // LocationBarPhone shifts the bar by the DSE width on blur. The tablet
            // owns its layout and default logo, even when the picker is open.
            if (locationBar != null && locationBar.getTranslationX() != 0f) locationBar.setTranslationX(0f);
            if (container.getVisibility() != View.VISIBLE) container.setVisibility(View.VISIBLE);
            if (glyph == null) {
                restoreVisibility(slot, image);
            } else {
                if (slot.getVisibility() != View.VISIBLE) slot.setVisibility(View.VISIBLE);
                if (slot.getAlpha() != 1f) slot.setAlpha(1f);
            }
        }
        if (glyph != null) {
            if (image.getAlpha() != 0f) image.setAlpha(0f);
            image.getDrawingRect(bounds);
            if (image.getParent() != null) slot.offsetDescendantRectToMyCoords(image, bounds);
            else bounds.setEmpty();
            int x = (bounds.isEmpty() ? slot.getWidth() / 2 : bounds.centerX()) - size / 2;
            int y = (bounds.isEmpty() ? slot.getHeight() / 2 : bounds.centerY()) - size / 2;
            glyph.setBounds(x, y, x + size, y + size);
        }
        if (!slot.isClickable() && ChromeSearchEngineHooks.hasEngineClick(slot)) slot.setClickable(true);
        return true;
    }

    void draw(Drawable next) {
        if (glyph != null) slot.getOverlay().remove(glyph);
        glyph = next;
        slot.getOverlay().add(next);
        slot.invalidate();
    }

    void load() {
        if (!keyword.isEmpty()) return;
        if (tablet) {
            clearGlyph();
            return;
        }
        if (glyph == null && image.getDrawable() == null) {
            ChromeUiIcon search = new ChromeUiIcon(slot.getContext(), Icon.SEARCH);
            search.setTint(NativeUi.color(slot.getContext(), android.R.attr.textColorSecondary));
            draw(search);
        }
        Object profile = SearchEnginePolicy.regularProfile();
        Object service = SearchEnginePolicy.templateUrlService(profile);
        if (service == null) return;
        WeakReference<NewTabEngineIcon> ref = new WeakReference<>(this);
        SearchEnginePolicy.runWhenLoaded(service, () -> {
            NewTabEngineIcon live = ref.get();
            if (live == null || !live.idle() || !live.keyword.isEmpty()) return;
            Object template = SearchEnginePolicy.defaultTemplateUrl(service);
            if (template != null) live.render(profile, template, SearchEnginePolicy.shortName(template));
        });
    }

    private void render(Object profile, Object template, String name) {
        Bitmap bitmap = SearchEnginePolicy.builtInIcon(template);
        if (bitmap == null && dropdown != null) bitmap = dropdown.cachedIcon(SearchEnginePolicy.keyword(template));
        if (bitmap != null && !bitmap.isRecycled()) {
            draw(new BitmapDrawable(slot.getResources(), bitmap));
            return;
        }
        Drawable fallback = OmniboxEngineDropdown.MonogramDrawable.tonal(slot.getContext(), false, name, size);
        draw(fallback);
        WeakReference<NewTabEngineIcon> ref = new WeakReference<>(this);
        SearchEnginePolicy.fetchIcon(profile, template, MAIN, result -> {
            NewTabEngineIcon live = ref.get();
            if (live != null && live.glyph == fallback && live.idle()) {
                live.draw(new BitmapDrawable(live.slot.getResources(), result));
            }
        });
    }

    private boolean current() {
        if (!idle() || !ChromeSearchEngineHooks.switcherEnabled(ui)) return false;
        try {
            Object expected = tab.get();
            return expected != null && expected == ChromeHost.activeTab(owner);
        } catch (Exception | LinkageError failure) {
            return false;
        }
    }

    void checkSelection(boolean reloadDefault) {
        if (!keyword.isEmpty() || (dropdown != null && dropdown.isShowing())) {
            if (current()) return;
            dismiss();
            keyword = "";
            select.accept(null);
            reloadDefault = true;
        }
        if (reloadDefault && idle()) load();
    }

    void open() {
        try {
            if (!idle() || !slot.isShown() || !owner.hasWindowFocus() || !ChromeSearchEngineHooks.switcherEnabled(ui)) return;
            Object active = ChromeHost.activeTab(owner);
            if (active == null) return;
            Object profile = SearchEnginePolicy.regularProfile();
            Object service = SearchEnginePolicy.templateUrlService(profile);
            if (!SearchEnginePolicy.isLoaded(service)) {
                if (service == null) return;
                WeakReference<NewTabEngineIcon> ref = new WeakReference<>(this);
                WeakReference<Object> expected = new WeakReference<>(active);
                SearchEnginePolicy.runWhenLoaded(service, () -> {
                    NewTabEngineIcon live = ref.get();
                    if (live == null || !live.idle() || !SearchEnginePolicy.isLoaded(service)) return;
                    try {
                        if (expected.get() != null && expected.get() == ChromeHost.activeTab(live.owner)
                                && live.owner == ChromeUiHooks.lastResumedActivity()) live.open();
                    } catch (Exception | LinkageError failure) {
                        HookStatus.error(NewTabAddressBar.ID, failure);
                    }
                });
                return;
            }
            if (tab.get() != active) {
                dismiss();
                keyword = "";
                tab = new WeakReference<>(active);
            }
            if (dropdown == null) {
                dropdown = new OmniboxEngineDropdown(owner, new OmniboxEngineDropdown.IconLoader() {
                    @Override public Bitmap builtIn(Engine engine) {
                        return SearchEnginePolicy.builtInIcon(engine.templateUrl());
                    }
                    @Override public void fetch(Engine engine, Consumer<Bitmap> callback) {
                        SearchEnginePolicy.fetchIcon(profile, engine.templateUrl(), MAIN, callback);
                    }
                }, (engine, wasActive) -> {
                    if (!current()) return;
                    if (wasActive || engine.isDefault()) {
                        reset();
                    } else {
                        keyword = engine.keyword();
                        select.accept(engine);
                        render(profile, engine.templateUrl(), engine.displayName());
                    }
                }, engine -> {
                    if (current()) ChromeSearchEngineHooks.confirmDefault(ui, owner, service, engine, this::reset);
                }, () -> {
                    if (current()) SearchEnginePolicy.openSettings(owner);
                });
            }
            List<Engine> engines = SearchEnginePolicy.loadEngines(service);
            if (engines.size() <= 1) return;
            dropdown.toggle(slot, engines, keyword, false);
        } catch (Exception | LinkageError failure) {
            HookStatus.error(NewTabAddressBar.ID, failure);
        }
    }

    private void reset() {
        if (!current()) return;
        keyword = "";
        select.accept(null);
        load();
    }

    void dismiss() {
        if (dropdown != null) dropdown.dismiss();
    }
}
