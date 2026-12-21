package ru.minelab.launcher.minecraft;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalJavaTest {
    @TempDir
    Path root;

    @Test
    void picksTheRequiredLocalJavaAsMinecraftAndLoaderChange() throws IOException {
        Path java8 = runtime("1.8.0_442", OperatingSystem.current().archName());
        Path java21 = runtime("21.0.8", OperatingSystem.current().archName());
        Path java25 = runtime("25.0.1", OperatingSystem.current().archName());
        List<Path> candidates = List.of(java25, java21, java8);

        assertEquals(java8, LocalJava.choose(JavaRequirement.fromProfile(new JsonObject(), LoaderType.VANILLA),
                null, candidates).orElseThrow());
        assertEquals(java21, LocalJava.choose(requirement(21, LoaderType.FORGE),
                java25, candidates).orElseThrow());
        assertEquals(java25, LocalJava.choose(requirement(25, LoaderType.FABRIC),
                java8, candidates).orElseThrow());
        assertEquals(java25, LocalJava.choose(requirement(21, LoaderType.VANILLA),
                java25, candidates).orElseThrow());
    }

    @Test
    void skipsWrongArchitectureAndInsufficientJava() throws IOException {
        Path tooOld = runtime("17.0.16", OperatingSystem.current().archName());
        Path wrongArch = runtime("25.0.1", "unknown-arch");

        assertTrue(LocalJava.choose(requirement(21, LoaderType.VANILLA),
                wrongArch, List.of(tooOld, wrongArch)).isEmpty());
    }

    private static JavaRequirement requirement(int major, LoaderType loader) {
        JsonObject metadata = new JsonObject();
        metadata.addProperty("majorVersion", major);
        JsonObject profile = new JsonObject();
        profile.add("javaVersion", metadata);
        return JavaRequirement.fromProfile(profile, loader);
    }

    private Path runtime(String version, String arch) throws IOException {
        Path home = root.resolve(version);
        Path bin = Files.createDirectories(home.resolve("bin"));
        String executable = OperatingSystem.current() == OperatingSystem.WINDOWS ? "java.exe" : "java";
        Path java = Files.createFile(bin.resolve(executable));
        if (OperatingSystem.current() != OperatingSystem.WINDOWS) {
            assertTrue(java.toFile().setExecutable(true));
        }
        Files.writeString(home.resolve("release"), "JAVA_VERSION=\"" + version + "\"\nOS_ARCH=\"" + arch + "\"\n");
        return java;
    }
}
