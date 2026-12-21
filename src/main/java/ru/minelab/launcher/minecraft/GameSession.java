package ru.minelab.launcher.minecraft;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.Consumer;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** One launcher at a time may play or change a particular instance. */
public final class GameSession {
    private GameSession() {}

    @FunctionalInterface public interface Operation<T> { T run() throws Exception; }

    public static <T> T exclusive(Path game, Operation<T> action) throws Exception {
        Files.createDirectories(game);
        if (!Files.isDirectory(game, NOFOLLOW_LINKS)) throw new IOException("Недоступная папка сборки");
        try (var file = FileChannel.open(game.resolve(".bestcraft-session.lock"), CREATE, WRITE, NOFOLLOW_LINKS);
             var lock = file.tryLock()) {
            if (lock == null) throw busy();
            return action.run();
        } catch (OverlappingFileLockException locked) {
            throw busy();
        }
    }

    private static IOException busy() {
        return new IOException("Сборка уже используется в другом окне. Сначала закройте игру.");
    }

    public record Running(Process process, Path log, long startedAt) {}

    /** Use one fresh log per launch. The child keeps writing to it even during a late crash. */
    public static CrashDiagnosis monitor(ProcessBuilder command, Path game, Consumer<Running> started)
            throws IOException, InterruptedException {
        Path logs = game.resolve("logs");
        Files.createDirectories(logs);
        if (!Files.isDirectory(logs, NOFOLLOW_LINKS)) throw new IOException("Недоступна папка журналов");
        Path log = Files.createTempFile(logs, "bestcraft-client-", ".log");
        command.redirectErrorStream(true);
        command.redirectOutput(log.toFile());
        long start = System.currentTimeMillis();
        Process process = command.start();
        started.accept(new Running(process, log, start));
        int code = process.waitFor();
        return code == 0 ? null : CrashDiagnosis.analyze(game, log, start, code);
    }
}
