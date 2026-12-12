package io.github.chromix.core;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class ReloadWorkers {
    private static final int WRITER_IDLE_SECONDS = 3;

    private ReloadWorkers() {}

    public static Thread thread(Runnable task, String name) {
        return new Thread(task, name);
    }

    public static ThreadFactory named(String name) { return task -> thread(task, name); }

    // A blocked socket must never occupy another connection's writer.
    static ExecutorService connectionWriter() {
        ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, WRITER_IDLE_SECONDS, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(), task -> {
                    Thread worker = thread(task, "Chrome-CDP-write");
                    worker.setDaemon(true);
                    return worker;
                });
        writer.allowCoreThreadTimeOut(true);
        return writer;
    }
}
