package com.narezany.nexo;

import android.app.Application;
import android.os.StrictMode;

public class NexoApp extends Application {
    public static final String VERSION = "1.0.0";
    public static final long STARTED_AT = System.currentTimeMillis();
    private static NexoApp INSTANCE;

    @Override
    public void onCreate() {
        super.onCreate();
        INSTANCE = this;
        try {
            StrictMode.setVmPolicy(new StrictMode.VmPolicy.Builder().build());
        } catch (Exception ignored) { }
        Storage.init(this);
        Config.init(this);
        LogBus.init(this);
        LogBus.setVerbose(Config.getBool("dev_verbose", true));
        PromptStore.init(this);
        CloudStore.init();
        SeedreamClient.get().init(this);
        LogBus.i("NEXO", "App iniciada • armazenamento " + (Storage.hasAllFiles() ? "liberado" : "limitado (modo pasta do app)"));
    }

    public static NexoApp get() { return INSTANCE; }
}
