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
                    ui.saveEditorState(first, state);
                    ui.destroy(first);
                    assertTrue(draft.contentFile().isFile());
                    EditorHost rebuilt = new EditorHost(context);
                    ui.restoreEditorState(rebuilt, state);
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

    public void testLargeDraftRecreationAndFailedSave() throws Throwable {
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
}
