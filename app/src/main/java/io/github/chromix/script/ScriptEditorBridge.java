// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;



import io.github.chromix.BuildConfig;
import io.github.chromix.ScriptEditorActivity;
import android.content.Context;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;

/**
 * Private Binder FD bridge transferring arbitrarily large userscript drafts between
 * Chrome's SettingsActivity and the module's standalone ScriptEditorActivity without
 * hitting Android's Binder transaction limit or requiring a world-visible ContentProvider.
 */
public final class ScriptEditorBridge {
    private static final String DESCRIPTOR = "io.github.chromix.IScriptEditorBridge";
    private static final int OP_OPEN_FD = IBinder.FIRST_CALL_TRANSACTION;

    private ScriptEditorBridge() {}

    public static Binder create(Context context, File file) {
        Context app = context.getApplicationContext();
        return new Binder() {
            @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
                if (code == INTERFACE_TRANSACTION) {
                    reply.writeString(DESCRIPTOR);
                    return true;
                }
                if (code != OP_OPEN_FD) return super.onTransact(code, data, reply, flags);
                data.enforceInterface(DESCRIPTOR);
                if (!allowedCaller(app, Binder.getCallingUid())) {
                    throw new SecurityException("Unauthorized editor bridge caller");
                }
                try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE)) {
                    reply.writeNoException();
                    reply.writeParcelable(pfd, 0);
                    return true;
                } catch (IOException failure) {
                    throw new IllegalStateException("无法打开脚本草稿文件", failure);
                }
            }
        };
    }

    private static boolean allowedCaller(Context context, int uid) {
        if (uid == android.os.Process.myUid()) return true;
        String[] packages = context.getPackageManager().getPackagesForUid(uid);
        if (packages == null) return false;
        for (String pkg : packages) {
            if (BuildConfig.APPLICATION_ID.equals(pkg)) return true;
        }
        return false;
    }

    public static String read(IBinder bridge) throws IOException {
        try (ParcelFileDescriptor pfd = openFd(bridge);
             FileInputStream in = new FileInputStream(pfd.getFileDescriptor())) {
            in.getChannel().position(0);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int total = 0;
            for (int n; (n = in.read(buf)) >= 0;) {
                total += n;
                if (total > UserScript.MAX_BYTES) throw new IOException("脚本超过大小限制");
                out.write(buf, 0, n);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    public static void write(IBinder bridge, String source) throws IOException {
        byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > UserScript.MAX_BYTES) throw new IOException("脚本超过大小限制");
        try (ParcelFileDescriptor pfd = openFd(bridge);
             FileOutputStream out = new FileOutputStream(pfd.getFileDescriptor())) {
            FileChannel channel = out.getChannel();
            channel.position(0);
            channel.truncate(0);
            out.write(bytes);
            out.flush();
            out.getFD().sync();
        }
    }

    private static ParcelFileDescriptor openFd(IBinder bridge) throws IOException {
        if (bridge == null) throw new IOException("编辑器通道不可用");
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(DESCRIPTOR);
            if (!bridge.transact(OP_OPEN_FD, data, reply, 0)) {
                throw new IOException("编辑器通道已断开");
            }
            reply.readException();
            ParcelFileDescriptor pfd = reply.readParcelable(ParcelFileDescriptor.class.getClassLoader());
            if (pfd == null) throw new IOException("未获取到草稿文件描述符");
            return pfd;
        } catch (RemoteException failure) {
            throw new IOException("编辑器跨进程通信失败", failure);
        } finally {
            data.recycle();
            reply.recycle();
        }
    }
}
