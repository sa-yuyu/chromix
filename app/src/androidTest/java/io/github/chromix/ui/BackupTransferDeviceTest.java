package io.github.chromix.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.test.InstrumentationTestCase;
import io.github.chromix.core.BackupArchive;
import io.github.chromix.script.ScriptStore;
import java.io.File;
import java.io.FileInputStream;
import java.util.EnumSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public final class BackupTransferDeviceTest extends InstrumentationTestCase {
    private static final class Host extends Activity {
        int launches;
        boolean failLaunch;
        File cache;

        Host(Context context) { attachBaseContext(context); }

        @Override public File getCacheDir() { return cache == null ? super.getCacheDir() : cache; }

        @Override public void startActivityForResult(Intent intent, int code) {
            if (failLaunch) throw new android.content.ActivityNotFoundException();
            assertEquals(Intent.ACTION_CREATE_DOCUMENT, intent.getAction());
            assertEquals(BackupTransferController.EXPORT, code);
            launches++;
        }
    }

    public void testSecondExportCannotReplacePendingPicker() throws Throwable {
        var context = getInstrumentation().getTargetContext();
        runTestOnUiThread(() -> {
            Host host = new Host(context);
            var ui = new NativeScriptUi(context.getClassLoader(), null, null, null, null);
            var transfers = new BackupTransferController(ui, null, null, null);
            try {
                transfers.export(host, "first", "a.txt", "text/plain");
                transfers.export(host, "second", "b.txt", "text/plain");
                assertEquals(1, host.launches);
                assertTrue(transfers.handleActivityResult(host, BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
                host.failLaunch = true;
                try { transfers.export(host, "fail", "c.txt", "text/plain"); fail(); }
                catch (android.content.ActivityNotFoundException expected) { }
                host.failLaunch = false;
                transfers.export(host, "retry", "d.txt", "text/plain");
                assertEquals(2, host.launches);
                transfers.destroy(host);
                assertFalse(transfers.handleActivityResult(host, BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
            } finally { transfers.close(); ui.close(); }
        });
    }

    public void testBackupReservesExportBeforeWorkerRuns() throws Throwable {
        var context = getInstrumentation().getTargetContext();
        var done = new CountDownLatch(1);
        File cache = new File(context.getCacheDir(), "export-" + java.util.UUID.randomUUID());
        assertTrue(cache.mkdir());
        try (var store = new ScriptStore(context, null)) {
            var ui = new NativeScriptUi(context.getClassLoader(), store, null, null, null);
            var transfers = new BackupTransferController(ui, store, null, null);
            Host[] hosts = new Host[1];
            try {
                runTestOnUiThread(() -> {
                    Host host = hosts[0] = new Host(context);
                    host.cache = cache;
                    transfers.startBackupExport(host, EnumSet.of(BackupArchive.Part.CHROME));
                    transfers.export(host, "other", "other.txt", "text/plain");
                    transfers.startBackupExport(host, EnumSet.of(BackupArchive.Part.USERSCRIPTS));
                    transfers.runFile(done::countDown);
                });
                assertTrue(done.await(5, TimeUnit.SECONDS));
                getInstrumentation().waitForIdleSync();
                File[] backups = cache.listFiles();
                assertNotNull(backups);
                assertEquals(1, backups.length);
                try (var in = new FileInputStream(backups[0])) {
                    assertEquals(EnumSet.of(BackupArchive.Part.CHROME), BackupArchive.read(in).sections().keySet());
                }
                runTestOnUiThread(() -> {
                    assertEquals(1, hosts[0].launches);
                    assertTrue(transfers.handleActivityResult(hosts[0], BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
                    assertFalse(backups[0].exists());
                    transfers.export(hosts[0], "retry", "retry.txt", "text/plain");
                    assertEquals(2, hosts[0].launches);
                });
            } finally {
                runTestOnUiThread(() -> { transfers.destroy(hosts[0]); transfers.close(); ui.close(); });
            }
        } finally {
            File[] leftovers = cache.listFiles();
            if (leftovers != null) for (File file : leftovers) file.delete();
            cache.delete();
        }
    }
}
