package ru.minelab.launcher.minecraft;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/** A single-use invitation. The only possible local destination is the active game's LAN world. */
public final class WorldLink implements WorldChannel {
    static final int TIMEOUT = 600_000;
    static final int PROTOCOL = 0x42435701;
    private static final Pattern CODE = Pattern.compile("BC-[A-HJ-NP-Z2-9]{10}");
    private static final Pattern LAN = Pattern.compile(
            "(?m)^(?:\\[[0-9:. -]+]\\s*)?\\[(?:Server|Render) thread/INFO]"
            + "(?: \\[[a-zA-Z0-9_./$-]+])?: (?:Started serving on (?:port )?([0-9]{4,5})"
            + "|(Stopping server|Stopping integrated server|Starting integrated minecraft server).*?)\\s*$");
    private final Socket connection;
    private final DataInputStream input;
    private final DataOutputStream output;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile ServerSocket listener;

    public static boolean configured() {
        return !System.getProperty("bestcraft.worldRelay", "").isBlank();
    }

    public static String normalize(String invitation) throws IOException {
        String code = invitation.strip().replaceFirst("(?i)^bestcraft://join/", "").toUpperCase(Locale.ROOT);
        if (!CODE.matcher(code).matches()) throw new IOException("Проверьте код или ссылку приглашения.");
        return code;
    }

    public static WorldLink connect() throws IOException {
        if (!configured()) throw new IOException("Сервис приглашений ещё не подключён к этой сборке.");
        URI endpoint;
        try { endpoint = URI.create(System.getProperty("bestcraft.worldRelay")); }
        catch (IllegalArgumentException invalid) { throw new IOException("Проверьте адрес сервиса приглашений."); }
        if (!"tls".equals(endpoint.getScheme()) || endpoint.getHost() == null || endpoint.getPort() < 1
                || endpoint.getPort() > 65535 || endpoint.getUserInfo() != null || !endpoint.getPath().isEmpty()
                || endpoint.getQuery() != null || endpoint.getFragment() != null)
            throw new IOException("Нужен адрес сервиса в формате tls://домен:порт.");
        var tcp = new Socket();
        try {
            tcp.connect(new InetSocketAddress(endpoint.getHost(), endpoint.getPort()), 8000);
            var factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
            var tls = (SSLSocket) factory.createSocket(tcp, endpoint.getHost(), endpoint.getPort(), true);
            tls.setSoTimeout(10000);
            var parameters = tls.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            tls.setSSLParameters(parameters);
            tls.startHandshake();
            return new WorldLink(tls);
        } catch (IOException error) {
            tcp.close();
            throw error;
        }
    }

    WorldLink(Socket connection) throws IOException {
        this.connection = connection;
        connection.setSoTimeout(TIMEOUT);
        input = new DataInputStream(connection.getInputStream());
        output = new DataOutputStream(connection.getOutputStream());
        output.writeInt(PROTOCOL);
    }

    public String invite() throws IOException {
        output.writeBoolean(true);
        return normalize(input.readUTF());
    }

    public String awaitGuest() throws IOException {
        String name = input.readUTF();
        if (!name.matches("[A-Za-z0-9_]{3,16}")) throw new IOException("Некорректное имя гостя.");
        return name;
    }

    public void answer(WorldPack pack) throws IOException {
        output.writeBoolean(pack != null);
        if (pack != null) pack.write(output);
    }

    public WorldPack request(String invitation, String name) throws IOException {
        if (!name.matches("[A-Za-z0-9_]{3,16}")) throw new IOException("Укажите никнейм в главном меню.");
        output.writeBoolean(false);
        output.writeUTF(normalize(invitation));
        output.writeUTF(name);
        return switch (input.readUnsignedByte()) {
            case 0 -> throw new IOException("Код истёк, уже использован или отозван.");
            case 1 -> throw new IOException("Хозяин не подтвердил вход.");
            case 2 -> WorldPack.read(input);
            default -> throw new IOException("Неподдерживаемый ответ сервиса.");
        };
    }

    public static int publishedPort(GameSession.Running game) throws IOException {
        if (game == null || !game.process().isAlive()) throw new IOException("Сначала запустите мир из лаунчера.");
        try (var in = Files.newInputStream(game.log(), LinkOption.NOFOLLOW_LINKS)) {
            long length = Files.size(game.log());
            if (length > 524288) in.skipNBytes(length - 524288);
            return lanPort(new String(in.readNBytes(524288), StandardCharsets.UTF_8));
        }
    }

    static int lanPort(String log) throws IOException {
        var matcher = LAN.matcher(log);
        int port = -1;
        while (matcher.find()) {
            if (matcher.group(2) != null) { port = -1; continue; }
            port = Integer.parseInt(matcher.group(1));
        }
        if (port < 1024 || port > 65535) throw new IOException("В меню паузы откройте мир для локальной сети и повторите.");
        return port;
    }

    public void host(GameSession.Running game, int port) throws IOException {
        if (input.readUnsignedByte() != 1 || publishedPort(game) != port) throw new IOException("Мир уже закрыт.");
        try (Socket local = new Socket()) {
            local.connect(new InetSocketAddress("127.0.0.1", port), 4000);
            bridge(connection, local);
        } finally { close(); }
    }

    public int listen() throws IOException {
        var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        listener = socket;
        if (closed.get()) { socket.close(); throw new IOException("Приглашение закрыто."); }
        socket.setSoTimeout(TIMEOUT);
        return socket.getLocalPort();
    }

    public void guest() throws IOException {
        try (Socket game = listener.accept()) {
            listener.close();
            output.writeByte(1);
            bridge(connection, game);
        } finally { close(); }
    }

    public boolean isClosed() { return closed.get(); }

    @Override public void close() {
        closed.set(true);
        try { if (listener != null) listener.close(); } catch (IOException ignored) {}
        try { connection.close(); } catch (IOException ignored) {}
    }

    static void bridge(Socket a, Socket b) throws IOException {
        var done = new AtomicBoolean();
        Thread reverse = Thread.startVirtualThread(() -> {
            try { b.getInputStream().transferTo(a.getOutputStream()); }
            catch (IOException ignored) { /* the other end closed */ }
            finally {
                done.set(true);
                try { a.close(); } catch (IOException ignored) {}
            }
        });
        try { a.getInputStream().transferTo(b.getOutputStream()); }
        catch (IOException failure) { if (!done.get()) throw failure; }
        finally {
            reverse.interrupt();
            try { b.close(); } finally { a.close(); }
        }
    }
}
