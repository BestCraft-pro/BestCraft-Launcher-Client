package ru.minelab.launcher.auth;

import java.net.URI;

public final class LoopbackClient {
    private LoopbackClient() {}

    public static BestCraftClient at(int port) {
        return new BestCraftClient(URI.create("http://127.0.0.1:" + port + "/api/launcher/"));
    }
}
