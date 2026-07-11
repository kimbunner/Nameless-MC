package io.papermc.paper;

public final class ServerRuntimeTuning {
    private ServerRuntimeTuning() {
    }

    public static int defaultNettyThreads() {
        return Math.max(4, Math.min(12, Runtime.getRuntime().availableProcessors() / 2));
    }

    public static int defaultEntityActivationRange() {
        return 32;
    }

    public static int defaultMobSpawnRange() {
        return 10;
    }
}
