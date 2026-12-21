package ru.minelab.launcher.minecraft;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class GameSessionTest {
    @TempDir Path game;

    @Test void simultaneousLaunchOrModChangeIsRejectedForTheSameInstance() throws Exception {
        GameSession.exclusive(game, () -> {
            assertThrows(IOException.class, () -> GameSession.exclusive(game, () -> 1));
            assertEquals("ok", GameSession.exclusive(game.resolveSibling("other"), () -> "ok"));
            return true;
        });
        assertTrue(GameSession.exclusive(game, () -> true));
    }

    @Test void exitAndDelayedCrashUseSeparateProcessLogs() throws Exception {
        var runs = new ArrayList<GameSession.Running>();
        var report = GameSession.monitor(child("failure"), game, runs::add);
        assertEquals(CrashDiagnosis.Action.JAVA, report.action());
        assertTrue(report.details().contains("17"));
        assertFalse(report.details().contains("private.example"));
        assertNull(GameSession.monitor(child("exit"), game, runs::add));
        assertEquals(2, runs.size());
        assertNotEquals(runs.get(0).log(), runs.get(1).log());
        assertEquals("", Files.readString(runs.get(1).log()));
    }

    private ProcessBuilder child(String mode) throws Exception {
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", Path.of(Child.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),
                Child.class.getName(), mode);
    }

    public static class Child {
        public static void main(String[] args) throws Exception {
            if ("failure".equals(args[0])) {
                Thread.sleep(2100);
                System.err.println("private.example java.lang.OutOfMemoryError: Java heap space");
                System.exit(17);
            }
        }
    }
}
