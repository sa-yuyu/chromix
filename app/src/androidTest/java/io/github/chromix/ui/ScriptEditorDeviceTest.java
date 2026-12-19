package io.github.chromix.ui;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.Parcel;
import android.os.SystemClock;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import io.github.chromix.MainActivity;
import io.github.chromix.R;
import io.github.chromix.ScriptEditorActivity;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.script.ScriptDraft;
import io.github.chromix.script.ScriptStore;
import io.github.rosemoe.sora.widget.CodeEditor;

@SuppressWarnings("deprecation")
public final class ScriptEditorDeviceTest extends InstrumentationTestCase {
    private static final String SOURCE = "// ==UserScript==\n// @name first\n// @match https://example.test/*\n// ==/UserScript==\n";

    private static CodeEditor editor(View view) {
        if (view instanceof CodeEditor code) return code;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            CodeEditor code = editor(group.getChildAt(i));
            if (code != null) return code;
        }
        return null;
    }

    private Activity awaitEditor(Instrumentation.ActivityMonitor monitor, Activity previous) throws Throwable {
        long until = SystemClock.uptimeMillis() + 8000;
        boolean[] loaded = {false};
        do {
            Activity activity = monitor.getLastActivity();
            if (activity == null || activity == previous) {
                Thread.sleep(30);
                continue;
            }
            runTestOnUiThread(() -> loaded[0] = !activity.isDestroyed() && !activity.isFinishing()
                    && editor(activity.getWindow().getDecorView()) != null);
            if (loaded[0]) return activity;
            Thread.sleep(30);
        } while (SystemClock.uptimeMillis() < until);
        fail("editor did not load");
        return null;
    }

    private static final class EditorHost extends Activity {
        Intent launched;
        EditorHost(android.content.Context context) { attachBaseContext(context); }
        @Override public void startActivityForResult(Intent intent, int code) {
            assertEquals(ScriptManagerPage.EDIT_SCRIPT, code);
            launched = intent;
        }
        @Override public Object getSystemService(String name) { return getBaseContext().getSystemService(name); }
    }

    public void testRecreatedHostAcceptsDraftOnceAndKeepsLatestToggle() throws Throwable {
        var context = getInstrumentation().getTargetContext();
        try (var store = new ScriptStore(context, null); var log = new ModuleLog()) {
            String id = store.save(null, SOURCE, true);
            var ui = new NativeScriptUi(context.getClassLoader(), store, null, null, log);
            runTestOnUiThread(() -> {
                try {
                    EditorHost first = new EditorHost(context);
                    ui.openEditor(first, store.find(id), SOURCE);
                    assertNotNull(first.launched);
                    String draftId = first.launched.getStringExtra(ScriptEditorActivity.EXTRA_TOKEN);
                    var draft = new ScriptDraft(context, draftId);
                    Bundle state = new Bundle();
                    ui.saveHostState(first, state);
                    ui.destroy(first);
                    assertTrue(draft.contentFile().isFile());
                    EditorHost rebuilt = new EditorHost(context);
                    ui.restoreHostState(rebuilt, state);
                    store.enable(id, false);
                    String changed = SOURCE + "// after recreation";
                    Intent data = new Intent().putExtra(ScriptEditorActivity.EXTRA_TOKEN, draftId)
                            .putExtra(ScriptEditorActivity.RESULT_SAVED_INLINE, changed);
                    assertTrue(ui.activityResult(rebuilt, ScriptManagerPage.EDIT_SCRIPT, Activity.RESULT_OK, data));
                    assertEquals(changed, store.find(id).script.source);
                    assertFalse(store.find(id).enabled);
                    assertFalse(draft.contentFile().exists());
                    assertFalse(ui.activityResult(rebuilt, ScriptManagerPage.EDIT_SCRIPT, Activity.RESULT_OK, data));
                } finally { ui.close(); }
            });
        }
    }

    private Activity openHost() throws Exception {
        Instrumentation instrumentation = getInstrumentation();
        var context = instrumentation.getTargetContext();
        var hostMonitor = instrumentation.addMonitor(MainActivity.class.getName(), null, false);
        Activity host;
        try {
            // Launch from the test runner's shell so background activity restrictions cannot stall the test.
            String component = new android.content.ComponentName(context, MainActivity.class).flattenToString();
            try (var descriptor = instrumentation.getUiAutomation().executeShellCommand("am start -n " + component);
                 var stream = new android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor)) {
                while (stream.read() != -1) { }
            }
            host = hostMonitor.waitForActivityWithTimeout(5000);
            assertNotNull("host did not open", host);
        } finally { instrumentation.removeMonitor(hostMonitor); }
        return host;
    }

    private static View control(View root, String description) {
        var matches = new java.util.ArrayList<View>();
        root.findViewsWithText(matches, description, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (View view : matches) {
            if (description.equals(view.getContentDescription()) && view.isShown()) return view;
        }
        throw new AssertionError("Missing editor control " + description);
    }

    private static android.widget.EditText input(View view, String hint) {
        if (view instanceof android.widget.EditText field && hint.equals(field.getHint())) return field;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = input(group.getChildAt(i), hint);
            if (found != null) return found;
        }
        return null;
    }

    public void testLocalizedSearchAndWrapKeepSourceIntact() throws Throwable {
        var instrumentation = getInstrumentation();
        Activity host = openHost();
        var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
        try {
            Activity previous = null;
            for (String locale : new String[]{"en-US", "zh-CN"}) {
                var config = new android.content.res.Configuration();
                config.setLocales(android.os.LocaleList.forLanguageTags(locale));
                var strings = host.createConfigurationContext(config);
                var intent = new Intent(host, ScriptEditorActivity.class)
                        .putExtra(ScriptEditorActivity.EXTRA_LOCALES, locale)
                        .putExtra(ScriptEditorActivity.EXTRA_DARK, locale.equals("zh-CN"))
                        .putExtra(ScriptEditorActivity.EXTRA_FALLBACK_SOURCE, SOURCE);
                runTestOnUiThread(() -> host.startActivityForResult(intent, 791));
                Activity current = awaitEditor(monitor, previous);
                runTestOnUiThread(() -> {
                    View root = current.getWindow().getDecorView();
                    CodeEditor code = editor(root);
                    View wrap = control(root, strings.getString(R.string.wrap));
                    assertTrue(wrap.performClick());
                    assertFalse(code.isWordwrap());
                    View toggle = control(root, strings.getString(R.string.find_replace));
                    assertTrue(toggle.performClick());
                    var query = input(root, strings.getString(R.string.find_text));
                    assertNotNull(query);
                    assertTrue(query.isShown());
                    query.setText("first");
                    assertTrue(code.getSearcher().hasQuery());
                    assertTrue(control(root, strings.getString(R.string.match_case)).performClick());
                    assertTrue(control(root, strings.getString(R.string.regex)).performClick());
                    query.setText("first[");
                    assertFalse("invalid regex retained the old query", code.getSearcher().hasQuery());
                    for (int id : new int[]{R.string.replace_match, R.string.replace_all,
                            R.string.previous_match, R.string.next_match}) {
                        assertFalse(control(root, strings.getString(id)).isEnabled());
                    }
                    query.setText("first");
                    assertTrue(code.getSearcher().hasQuery());
                    assertTrue(control(root, strings.getString(R.string.replace_all)).isEnabled());
                    assertTrue(toggle.performClick());
                    assertFalse(query.isShown());
                    assertFalse(code.getSearcher().hasQuery());
                    assertEquals(SOURCE, code.getText().toString());
                    current.finish();
                });
                instrumentation.waitForIdleSync();
                previous = current;
            }
        } finally {
            instrumentation.removeMonitor(monitor);
            runTestOnUiThread(() -> {
                Activity last = monitor.getLastActivity();
                if (last != null) last.finish();
                host.finish();
            });
        }
    }

    public void testPendingConfirmationSurvivesHostRecreationAndSavesOnce() throws Throwable {
        verifyRecreatedConfirmation(false);
    }

    public void testRecreatedConfirmationRejectsChangedDuplicateAndKeepsDraft() throws Throwable {
        verifyRecreatedConfirmation(true);
    }

    private void verifyRecreatedConfirmation(boolean changeDuplicate) throws Throwable {
        Activity host = openHost();
        var context = getInstrumentation().getTargetContext();
        try (var store = new ScriptStore(context, null); var log = new ModuleLog()) {
            var ui = new NativeScriptUi(context.getClassLoader(), store, null, null, log);
            String id = store.save(null, SOURCE, false);
            String edited = SOURCE + "// keep inline edits";
            String concurrent = SOURCE + "// changed in another window";
            var state = new Bundle();
            var monitor = getInstrumentation().addMonitor(ScriptEditorActivity.class.getName(),
                    new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true);
            try {
                runTestOnUiThread(() -> {
                    ui.openEditor(host, null, SOURCE);
                    ui.saveHostState(host, state);
                    assertEquals(1, state.size());
                    String draft = state.getString(state.keySet().iterator().next());
                    Intent result = new Intent().putExtra(ScriptEditorActivity.EXTRA_TOKEN, draft)
                            .putExtra(ScriptEditorActivity.RESULT_SAVED_INLINE, edited);
                    assertTrue(ui.activityResult(host, ScriptManagerPage.EDIT_SCRIPT, Activity.RESULT_OK, result));
                    assertFalse(ui.activityResult(host, ScriptManagerPage.EDIT_SCRIPT, Activity.RESULT_OK, result));
                    assertEquals(SOURCE, store.find(id).script.source);
                    state.clear();
                    ui.saveHostState(host, state);
                    ui.destroy(host);
                    assertEquals("missing confirmation after save", 1, state.size());
                    assertEquals(draft, state.getString(state.keySet().iterator().next()));
                    if (changeDuplicate) store.save(id, concurrent, false);
                    ui.restoreHostState(host, state);
                });
                getInstrumentation().waitForIdleSync();
                assertEquals(changeDuplicate ? concurrent : SOURCE, store.find(id).script.source);
                clickDialogButton(host, R.string.save);
                getInstrumentation().waitForIdleSync();
                String token = state.getString(state.keySet().iterator().next());
                var draft = new ScriptDraft(context, token);
                if (changeDuplicate) {
                    assertEquals(2, monitor.getHits());
                    assertEquals(concurrent, store.find(id).script.source);
                    assertEquals(edited, draft.read());
                    runTestOnUiThread(() -> assertTrue(ui.activityResult(host, ScriptManagerPage.EDIT_SCRIPT,
                            Activity.RESULT_CANCELED, new Intent().putExtra(ScriptEditorActivity.EXTRA_TOKEN, token))));
                } else {
                    assertEquals("unexpected editor retry", 1, monitor.getHits());
                    assertEquals(edited, store.find(id).script.source);
                }
                assertFalse(draft.contentFile().exists());
                assertFalse(store.find(id).enabled);
                runTestOnUiThread(() -> {
                    state.clear();
                    ui.saveHostState(host, state);
                    assertTrue(state.isEmpty());
                });
            } finally {
                getInstrumentation().removeMonitor(monitor);
                runTestOnUiThread(() -> { ui.destroy(host); ui.close(); host.finish(); });
            }
        }
    }

    private void clickDialogButton(Activity host, int label) throws InterruptedException {
        String text = host.getString(label);
        long until = SystemClock.uptimeMillis() + 4000;
        do {
            var root = getInstrumentation().getUiAutomation().getRootInActiveWindow();
            if (root != null && host.getPackageName().contentEquals(root.getPackageName())) {
                for (var node : root.findAccessibilityNodeInfosByText(text)) {
                    if (node.isClickable() && text.contentEquals(node.getText())
                            && node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) return;
                }
            }
            Thread.sleep(30);
        } while (SystemClock.uptimeMillis() < until);
        fail("Missing dialog button " + text);
    }

    @SuppressWarnings("deprecation")
    public void testBackDuringDraftRestoreKeepsEditsUntilConfirmed() throws Throwable {
        var instrumentation = getInstrumentation();
        Activity host = openHost();
        var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
        String edited = SOURCE + "// pending edits";
        try {
            var intent = new Intent(host, ScriptEditorActivity.class)
                    .putExtra(ScriptEditorActivity.EXTRA_FALLBACK_SOURCE, SOURCE);
            runTestOnUiThread(() -> host.startActivityForResult(intent, 791));
            Activity first = awaitEditor(monitor, null);
            // Resume runs before the main thread can dispatch the queued draft read result.
            var back = new android.app.Application.ActivityLifecycleCallbacks() {
                final java.util.concurrent.CountDownLatch pressed = new java.util.concurrent.CountDownLatch(1);
                Activity restored;
                @Override public void onActivityResumed(Activity activity) {
                    if (restored == null && activity instanceof ScriptEditorActivity && activity != first
                            && editor(activity.getWindow().getDecorView()) == null) {
                        restored = activity;
                        activity.onBackPressed();
                        pressed.countDown();
                    }
                }
                @Override public void onActivityCreated(Activity a, Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            };
            host.getApplication().registerActivityLifecycleCallbacks(back);
            try {
                runTestOnUiThread(() -> {
                    editor(first.getWindow().getDecorView()).setText(edited);
                    first.recreate();
                });
                assertTrue("Back was not sent during restoration", back.pressed.await(5, java.util.concurrent.TimeUnit.SECONDS));
                assertFalse("Back discarded the pending draft", back.restored.isFinishing());
                clickDialogButton(host, R.string.keep_editing);
                runTestOnUiThread(() -> assertEquals(edited,
                        editor(back.restored.getWindow().getDecorView()).getText().toString()));
            } finally {
                host.getApplication().unregisterActivityLifecycleCallbacks(back);
            }
        } finally {
            instrumentation.removeMonitor(monitor);
            runTestOnUiThread(() -> {
                Activity last = monitor.getLastActivity();
                if (last != null) last.finish();
                host.finish();
            });
        }
    }

    public void testLargeDraftRecreationAndFailedSave() throws Throwable {
        Instrumentation instrumentation = getInstrumentation();
        var context = instrumentation.getTargetContext();
        Activity host = openHost();
        var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
        try (ScriptStore store = new ScriptStore(context, null); ModuleLog log = new ModuleLog()) {
            NativeScriptUi ui = new NativeScriptUi(context.getClassLoader(), store, null, null, log);
            ScriptEditorController controller = new ScriptEditorController(ui, store, log);
            String source = SOURCE + ("//" + "x".repeat(1022) + "\n").repeat(1024);
            String id = store.save(null, source, true);
            String duplicate = SOURCE.replace("@name first", "@name second");
            store.save(null, duplicate, true);
            String changed = duplicate + "// unsaved edits";
            try {
                runTestOnUiThread(() -> controller.openEditor(host, store.find(id), source));
                Activity first = awaitEditor(monitor, null);
                String token = first.getIntent().getStringExtra(ScriptEditorActivity.EXTRA_TOKEN);
                ScriptDraft draft = new ScriptDraft(context, token);
                Bundle state = new Bundle();
                runTestOnUiThread(() -> {
                    CodeEditor code = editor(first.getWindow().getDecorView());
                    assertEquals(source.length(), code.getText().length());
                    code.setText(changed);
                    instrumentation.callActivityOnSaveInstanceState(first, state);
                });
                Parcel parcel = Parcel.obtain();
                try {
                    parcel.writeBundle(state);
                    int bytes = parcel.dataSize();
                    assertTrue("state bytes=" + bytes, bytes < 64 * 1024);
                    Bundle status = new Bundle();
                    status.putString(Instrumentation.REPORT_KEY_STREAMRESULT, "editor state bytes=" + bytes + "\n");
                    instrumentation.sendStatus(0, status);
                } finally { parcel.recycle(); }
                runTestOnUiThread(first::recreate);
                Activity rebuilt = awaitEditor(monitor, first);
                assertNotSame(first, rebuilt);
                runTestOnUiThread(() -> {
                    assertEquals(changed, editor(rebuilt.getWindow().getDecorView()).getText().toString());
                    rebuilt.finish();
                });
                instrumentation.waitForIdleSync();
                // The standalone host has no Chrome result hook. Dispatch the same result explicitly.
                draft.write(changed);
                Intent result = new Intent().putExtra(ScriptEditorActivity.EXTRA_TOKEN, token);
                runTestOnUiThread(() -> assertTrue(controller.handleEditResult(host, ScriptManagerPage.EDIT_SCRIPT,
                        Activity.RESULT_OK, result)));
                Activity retry = awaitEditor(monitor, rebuilt);
                assertEquals(source, store.find(id).script.source);
                runTestOnUiThread(() -> {
                    assertEquals(changed, editor(retry.getWindow().getDecorView()).getText().toString());
                    retry.finish();
                });
                String corrected = SOURCE + "// corrected";
                result.putExtra(ScriptEditorActivity.RESULT_SAVED_INLINE, corrected);
                runTestOnUiThread(() -> assertTrue(controller.handleEditResult(host, ScriptManagerPage.EDIT_SCRIPT,
                        Activity.RESULT_OK, result)));
                assertEquals(corrected, store.find(id).script.source);
                assertFalse(draft.contentFile().exists());
            } finally { runTestOnUiThread(ui::close); }
        } finally {
            instrumentation.removeMonitor(monitor);
            runTestOnUiThread(() -> {
                Activity last = monitor.getLastActivity();
                if (last != null) last.finish();
                host.finishActivity(ScriptManagerPage.EDIT_SCRIPT);
                host.finish();
            });
        }
    }

    public void testClosingHostCannotStartOnlineInstall() throws Throwable {
        Activity host = openHost();
        var network = new java.util.concurrent.ScheduledThreadPoolExecutor(1);
        try (var store = new ScriptStore(getInstrumentation().getTargetContext(), null); var log = new ModuleLog()) {
            runTestOnUiThread(() -> {
                var ui = new NativeScriptUi(host.getClassLoader(), store, null, null, log);
                var remote = new io.github.chromix.script.ScriptRemote(address -> SOURCE);
                var install = new ScriptInstallController(ui, store, null, remote, network, log);
                try {
                    host.finish();
                    assertTrue(host.isFinishing());
                    install.downloadOnline(host, "https://example.test/test.user.js");
                    assertEquals("download submitted without a visible dialog", 0L, network.getTaskCount());
                } finally {
                    install.destroy(host);
                    ui.close();
                }
            });
        } finally {
            network.shutdownNow();
            runTestOnUiThread(host::finish);
        }
    }

    public void testSaveDoesNotCloseNewerEditorContent() throws Throwable {
        var instrumentation = getInstrumentation();
        Activity host = openHost();
        var monitor = instrumentation.addMonitor(ScriptEditorActivity.class.getName(), null, false);
        try {
            var intent = new Intent(host, ScriptEditorActivity.class)
                    .putExtra(ScriptEditorActivity.EXTRA_FALLBACK_SOURCE, SOURCE);
            runTestOnUiThread(() -> host.startActivityForResult(intent, 791));
            Activity activity = awaitEditor(monitor, null);
            try {
                var save = new java.util.concurrent.atomic.AtomicReference<View>();
                String latest = SOURCE + "// newer edit";
                runTestOnUiThread(() -> {
                    var buttons = new java.util.ArrayList<View>();
                    activity.getWindow().getDecorView().findViewsWithText(buttons, activity.getString(R.string.save),
                            View.FIND_VIEWS_WITH_TEXT);
                    for (View button : buttons) if (button instanceof android.widget.Button && button.isShown()) {
                        save.set(button); break;
                    }
                    assertNotNull(save.get());
                    assertTrue(save.get().performClick());
                    assertFalse(save.get().isEnabled());
                    editor(activity.getWindow().getDecorView()).setText(latest);
                });
                long end = SystemClock.uptimeMillis() + 5000;
                boolean[] pending = {true};
                while (pending[0] && SystemClock.uptimeMillis() < end) {
                    runTestOnUiThread(() -> pending[0] = !save.get().isEnabled());
                    if (pending[0]) Thread.sleep(25);
                }
                assertFalse(pending[0]);
                runTestOnUiThread(() -> {
                    assertFalse(activity.isFinishing());
                    assertEquals(latest, editor(activity.getWindow().getDecorView()).getText().toString());
                    assertTrue(save.get().performClick());
                });
                while (!activity.isFinishing() && SystemClock.uptimeMillis() < end) Thread.sleep(25);
                assertTrue(activity.isFinishing());
            } finally { runTestOnUiThread(activity::finish); }
        } finally {
            instrumentation.removeMonitor(monitor);
            runTestOnUiThread(host::finish);
        }
    }
}
