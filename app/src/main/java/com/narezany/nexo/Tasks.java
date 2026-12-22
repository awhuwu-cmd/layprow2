package com.narezany.nexo;

import android.content.Context;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

public final class Tasks {
    private static final AtomicInteger ACTIVE = new AtomicInteger(0);
    private static final AtomicInteger TID = new AtomicInteger(1);
    private static final ExecutorService POOL = Executors.newCachedThreadPool(new ThreadFactory() {
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "nexo-task-" + TID.getAndIncrement());
            t.setDaemon(false);
            return t;
        }
    });

    private Tasks() {}

    public static void launch(String label, Runnable work) {
        Context ctx = NexoApp.get();
        if (ctx != null) NexoService.ensureRunning(ctx, label);
        ACTIVE.incrementAndGet();
        if (ctx != null) NexoService.refresh(ctx);
        POOL.execute(() -> {
            try {
                work.run();
            } catch (Throwable t) {
                LogBus.e("Tarefa", label + " falhou: " + Fmt.humanError(t));
            } finally {
                int left = ACTIVE.decrementAndGet();
                Context c = NexoApp.get();
                if (c != null) {
                    if (left <= 0) NexoService.stopIfIdle(c);
                    else NexoService.refresh(c);
                }
            }
        });
    }

    public static int activeCount() { return ACTIVE.get(); }
}
