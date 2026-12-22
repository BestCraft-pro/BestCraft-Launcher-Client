package ru.minelab.launcher.minecraft;

import java.io.Closeable;
import java.io.IOException;

/** A single world connection. Neither peer can supply a host address or local port. */
public interface WorldChannel extends Closeable {
    String invite() throws IOException;
    String awaitGuest() throws IOException;
    void answer(WorldPack pack) throws IOException;
    WorldPack request(String invitation, String name) throws IOException;
    void host(GameSession.Running game, int port) throws IOException;
    int listen() throws IOException;
    void guest() throws IOException;
    boolean isClosed();
    @Override void close();
}
