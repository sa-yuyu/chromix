package io.github.chromix.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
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
            assertEquals(code == BackupTransferController.EXPORT
                    ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT, intent.getAction());
            launches++;
        }
    }

    public void testExportResultFollowsOnlyRecreatedOwner() throws Throwable {
        var context = getInstrumentation().getTargetContext();
        runTestOnUiThread(() -> {
            var ui = new NativeScriptUi(context.getClassLoader(), null, null, null, null);
            try {
                Host first = new Host(context), next = new Host(context);
                var state = new Bundle();
                ui.export(first, "x".repeat(500000), "a.txt", "text/plain");
                ui.saveHostState(first, state);
                assertEquals(1, state.size());
                assertTrue(state.getString(state.keySet().iterator().next()).length() < 100);
                ui.destroy(first);
                ui.restoreHostState(next, state);
                assertFalse(ui.activityResult(first, BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
                assertFalse(ui.activityResult(next, BackupTransferController.IMPORT_SCRIPT, Activity.RESULT_CANCELED, null));
                assertTrue(ui.activityResult(next, BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
                assertFalse(ui.activityResult(next, BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
                assertEquals(0, next.launches);
            } finally { ui.close(); }
        });
    }

    public void testRecreatedPickerAcceptsOnlyMatchingImportOnce() throws Throwable {
        var context = getInstrumentation().getTargetContext();
        runTestOnUiThread(() -> {
            var ui = new NativeScriptUi(context.getClassLoader(), null, null, null, null);
            var transfers = new BackupTransferController(ui, null, null, null);
            try {
                for (int code : new int[]{BackupTransferController.IMPORT_SCRIPT, BackupTransferController.IMPORT_BACKUP}) {
                    int other = code == BackupTransferController.IMPORT_SCRIPT
                            ? BackupTransferController.IMPORT_BACKUP : BackupTransferController.IMPORT_SCRIPT;
                    Host first = new Host(context), next = new Host(context);
                    transfers.selectFile(first, code);
                    transfers.selectFile(first, other);
                    assertEquals(1, first.launches);
                    Bundle state = new Bundle();
                    transfers.saveState(first, state);
                    transfers.destroy(first);
                    transfers.restoreState(next, state);
                    assertFalse(transfers.handleActivityResult(first, code, Activity.RESULT_CANCELED, null));
                    assertFalse(transfers.handleActivityResult(next, other, Activity.RESULT_CANCELED, null));
                    assertTrue(transfers.handleActivityResult(next, code, Activity.RESULT_CANCELED, null));
                    transfers.restoreState(next, state);
                    assertFalse(transfers.handleActivityResult(next, code, Activity.RESULT_CANCELED, null));
                    assertEquals(0, next.launches);
                }
            } finally { transfers.close(); ui.close(); }
        });
    }

    public void testSecondExportCannotReplacePendingPicker() throws Throwable {
        var context = getInstrumentation().getTargetContext();
        runTestOnUiThread(() -> {
            Host host = new Host(context);
            var ui = new NativeScriptUi(context.getClassLoader(), null, null, null, null);
            var transfers = new BackupTransferController(ui, null, null, null);
            try {
                assertTrue(transfers.export(host, "first", "a.txt", "text/plain"));
                assertFalse(transfers.export(host, "second", "b.txt", "text/plain"));
                assertEquals(1, host.launches);
                assertTrue(transfers.handleActivityResult(host, BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
                host.failLaunch = true;
                try { transfers.export(host, "fail", "c.txt", "text/plain"); fail(); }
                catch (android.content.ActivityNotFoundException expected) { }
                host.failLaunch = false;
                assertTrue(transfers.export(host, "retry", "d.txt", "text/plain"));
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
            Bundle state = new Bundle();
            try {
                runTestOnUiThread(() -> {
                    Host host = hosts[0] = new Host(context);
                    host.cache = cache;
                    transfers.startBackupExport(host, EnumSet.of(BackupArchive.Part.CHROME));
                    transfers.export(host, "other", "other.txt", "text/plain");
                    transfers.startBackupExport(host, EnumSet.of(BackupArchive.Part.USERSCRIPTS));
                    transfers.saveState(host, state);
                    transfers.destroy(host);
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
                    assertEquals(0, hosts[0].launches);
                    hosts[0] = new Host(context);
                    transfers.restoreState(hosts[0], state);
                });
                getInstrumentation().waitForIdleSync();
                runTestOnUiThread(() -> {
                    assertEquals(1, hosts[0].launches);
                    Host next = new Host(context);
                    state.clear();
                    transfers.saveState(hosts[0], state);
                    transfers.destroy(hosts[0]);
                    assertTrue(backups[0].exists());
                    transfers.restoreState(next, state);
                    assertFalse(transfers.handleActivityResult(hosts[0], BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
                    assertTrue(transfers.handleActivityResult(next, BackupTransferController.EXPORT, Activity.RESULT_CANCELED, null));
                    assertFalse(backups[0].exists());
                    transfers.export(next, "retry", "retry.txt", "text/plain");
                    assertEquals(1, next.launches);
                    hosts[0] = next;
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

    public void testStaleExportDoesNotDeleteAnotherActiveExport() throws Exception {
        File folder = new File(getInstrumentation().getTargetContext().getCacheDir(),
                "backup-test-" + java.util.UUID.randomUUID());
        assertTrue(folder.mkdir());
        File first = null, second = null;
        File leftover = new File(folder, "chromix-backup-123.zip");
        File unrelated = new File(folder, "other.zip");
        try {
            first = BackupTransferController.createExport(folder);
            assertTrue(leftover.createNewFile());
            assertTrue(unrelated.createNewFile());
            second = BackupTransferController.createExport(folder);
            assertTrue(first.isFile());
            assertTrue(second.isFile());
            assertTrue(unrelated.isFile());
            assertFalse(leftover.exists());
        } finally {
            BackupTransferController.discardExport(first);
            BackupTransferController.discardExport(second);
            unrelated.delete(); leftover.delete(); folder.delete();
        }
    }
}
