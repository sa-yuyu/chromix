package io.github.chromix.core;

import java.util.concurrent.ThreadFactory;

public final class ReloadWorkers {
    private ReloadWorkers() {}

    public static Thread thread(Runnable task, String name) {
        return new Thread(task, name);
    }

    public static ThreadFactory named(String name) { return task -> thread(task, name); }
}
