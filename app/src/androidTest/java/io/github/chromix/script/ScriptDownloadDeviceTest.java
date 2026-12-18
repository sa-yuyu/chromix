package io.github.chromix.script;

import android.database.Cursor;
import android.net.Uri;
import android.provider.MediaStore;
import android.test.AndroidTestCase;
import java.nio.charset.StandardCharsets;

public final class ScriptDownloadDeviceTest extends AndroidTestCase {
    public void testSavePickerIntentAndCopy() throws Exception {
        android.content.Intent picker = ScriptDownloadPicker.intent("保存.txt", "text/plain; charset=utf-8");
        assertEquals(android.content.Intent.ACTION_CREATE_DOCUMENT, picker.getAction());
        assertTrue(picker.hasCategory(android.content.Intent.CATEGORY_OPENABLE));
        assertEquals("text/plain", picker.getType());
        assertEquals("保存.txt", picker.getStringExtra(android.content.Intent.EXTRA_TITLE));
        assertEquals("application/octet-stream", ScriptDownloadPicker.intent("x.bin", "invalid").getType());
        String prefix = "chrome-userscripts-picker-test-" + System.nanoTime();
        byte[] bytes = "保存内容 中文 😀".getBytes(StandardCharsets.UTF_8);
        String target = null;
        try (ScriptDownload staged = new ScriptDownload(getContext(), prefix + "-stage.txt")) {
            try (java.io.OutputStream output = staged.open()) { output.write(bytes); }
            try (ScriptDownload destination = new ScriptDownload(getContext(), prefix + "-target.txt")) {
                try (java.io.OutputStream output = destination.open()) { output.write(new byte[1024]); }
                target = destination.publish("text/plain");
            }
            staged.copyTo(Uri.parse(target), new ScriptNetwork.Cancellation());
            try (java.io.InputStream input = getContext().getContentResolver().openInputStream(Uri.parse(target))) {
                assertTrue(java.util.Arrays.equals(bytes, input.readAllBytes()));
            }
            ScriptNetwork.Cancellation cancelled = new ScriptNetwork.Cancellation(); cancelled.abort();
            try { staged.copyTo(Uri.parse(target), cancelled); fail("Cancelled copy accepted"); }
            catch (java.io.IOException expected) { }
            try (java.io.InputStream input = getContext().getContentResolver().openInputStream(Uri.parse(target))) {
                assertTrue(java.util.Arrays.equals(bytes, input.readAllBytes()));
            }
            try { staged.copyTo(Uri.parse("file:///invalid"), new ScriptNetwork.Cancellation()); fail("Non-document accepted"); }
            catch (java.io.IOException expected) { }
        } finally { if (target != null) getContext().getContentResolver().delete(Uri.parse(target), null, null); }
        try (Cursor cursor = getContext().getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Downloads._ID}, MediaStore.Downloads.DISPLAY_NAME + "=?",
                new String[]{prefix + "-stage.txt"}, null)) { assertEquals(0, cursor.getCount()); }
    }

    public void testNamesCannotEscapeDownloads() {
        for (String name : new String[]{"../x", "a/b", "a\\b", "a\nb", ".", "..", "", " ", "中".repeat(61)}) {
            try { ScriptDownload.filename(name); fail("Invalid name accepted"); }
            catch (IllegalArgumentException expected) { }
        }
        assertEquals("测试.txt", ScriptDownload.filename("测试.txt"));
    }

    public void testStalledCopyReleasesWindowForNextPicker() throws Exception {
        class Window extends android.app.Activity {
            int code;
            @Override public boolean hasWindowFocus() { return true; }
            @Override public void startActivityForResult(android.content.Intent intent, int request) { code = request; }
        }
        String name = "chromix-timeout-" + System.nanoTime() + ".txt";
        try (ScriptDownload first = new ScriptDownload(getContext(), name);
             ScriptDownload second = new ScriptDownload(getContext(), "second-" + name)) {
            var task = new java.util.concurrent.FutureTask<Void>(() -> {
                Window window = new Window();
                ScriptDownloadPicker.host(Window.class);
                var cancelled = new ScriptNetwork.Cancellation();
                boolean[] timeout = {false};
                Object owner = new Object();
                try {
                    ScriptDownloadPicker.show(owner, window, first, name, "text/plain", cancelled,
                            () -> true, (uri, error, aborted, timedOut) -> timeout[0] = timedOut);
                    int oldCode = window.code;
                    // Simulate a writer blocked in a document provider, without a minute-long sleep.
                    var active = ScriptDownloadPicker.class.getDeclaredField("ACTIVE");
                    active.setAccessible(true);
                    Object pending = ((java.util.Map<?, ?>) active.get(null)).get(oldCode);
                    for (String field : new String[]{"selecting", "copying"}) {
                        var flag = pending.getClass().getDeclaredField(field);
                        flag.setAccessible(true); flag.setBoolean(pending, field.equals("copying"));
                    }
                    var progress = ScriptDownload.class.getDeclaredField("copyProgressNanos");
                    progress.setAccessible(true);
                    progress.setLong(first, System.nanoTime() - java.util.concurrent.TimeUnit.SECONDS.toNanos(61));
                    var monitor = pending.getClass().getDeclaredField("monitor");
                    monitor.setAccessible(true); ((Runnable) monitor.get(pending)).run();
                    assertTrue(timeout[0]); assertTrue(cancelled.cancelled);
                    ScriptDownloadPicker.show(owner, window, second, name, "text/plain", new ScriptNetwork.Cancellation(),
                            () -> true, (uri, error, aborted, timedOut) -> {});
                    assertFalse(ScriptDownloadPicker.result(window, oldCode, android.app.Activity.RESULT_CANCELED, null));
                    assertTrue(ScriptDownloadPicker.result(window, window.code, android.app.Activity.RESULT_CANCELED, null));
                } finally { ScriptDownloadPicker.cancelOwner(owner); }
                return null;
            });
            new android.os.Handler(android.os.Looper.getMainLooper()).post(task);
            task.get(10, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    public void testPublishedBytesAndUnfinishedFileCleanup() throws Exception {
        String prefix = "chrome-userscripts-device-test-" + System.nanoTime();
        String uri = null;
        try {
            try (ScriptDownload download = new ScriptDownload(getContext(), prefix + ".txt")) {
                try (java.io.OutputStream output = download.open()) { output.write("中文 download".getBytes(StandardCharsets.UTF_8)); }
                uri = download.publish("text/plain; charset=utf-8");
            }
            try (java.io.InputStream input = getContext().getContentResolver().openInputStream(Uri.parse(uri))) {
                java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[1024]; int size;
                while ((size = input.read(buffer)) != -1) output.write(buffer, 0, size);
                assertEquals("中文 download", output.toString(StandardCharsets.UTF_8.name()));
            }
            try (Cursor cursor = getContext().getContentResolver().query(Uri.parse(uri),
                    new String[]{MediaStore.Downloads.IS_PENDING}, null, null, null)) {
                assertTrue(cursor.moveToFirst()); assertEquals(0, cursor.getInt(0));
            }
            try (ScriptDownload abandoned = new ScriptDownload(getContext(), prefix + "-aborted.txt")) {
                try (java.io.OutputStream output = abandoned.open()) { output.write(1); }
            }
            try (Cursor cursor = getContext().getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    new String[]{MediaStore.Downloads._ID}, MediaStore.Downloads.DISPLAY_NAME + "=?",
                    new String[]{prefix + "-aborted.txt"}, null)) { assertEquals(0, cursor.getCount()); }
        } finally { if (uri != null) getContext().getContentResolver().delete(Uri.parse(uri), null, null); }
    }

    public void testPendingDownloadIsRemovedWhenShutdownDropsCallback() throws Exception {
        var handler = new android.os.Handler(android.os.Looper.getMainLooper());
        for (boolean cancelledFirst : new boolean[]{false, true}) {
            String name = "chromix-abandon-" + System.nanoTime() + ".bin";
            try (var file = new ScriptDownload(getContext(), name)) {
                try (var output = file.open()) { output.write(1); }
                // MediaStore may prefix pending filenames. Identify the exact row we own.
                var field = ScriptDownload.class.getDeclaredField("uri");
                field.setAccessible(true);
                Uri row = (Uri) field.get(file);
                try (Cursor cursor = getContext().getContentResolver().query(row,
                        new String[]{MediaStore.Downloads.IS_PENDING}, null, null, null)) {
                    assertTrue(cursor.moveToFirst());
                    assertEquals(1, cursor.getInt(0));
                }
                var cancel = new ScriptNetwork.Cancellation();
                var task = new java.util.concurrent.FutureTask<Void>(() -> {
                    if (cancelledFirst) cancel.abort();
                    ScriptTransfers.postDownload(handler, cancel, file, () -> fail("cancelled download published"));
                    cancel.abort();
                    handler.removeCallbacksAndMessages(null);
                    return null;
                });
                assertTrue(handler.post(task));
                task.get(5, java.util.concurrent.TimeUnit.SECONDS);
                try (Cursor cursor = getContext().getContentResolver().query(row,
                        new String[]{MediaStore.Downloads._ID}, null, null, null)) {
                    assertEquals(0, cursor.getCount());
                }
            }
        }
    }
}
