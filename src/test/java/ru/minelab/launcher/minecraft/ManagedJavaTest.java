package ru.minelab.launcher.minecraft;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.OptionalLong;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ManagedJavaTest {
    private static final ManagedJava.Platform WINDOWS = new ManagedJava.Platform("windows", "x64", false);
    private static final ManagedJava.Platform MAC = new ManagedJava.Platform("macos", "aarch64", false);
    private static final ManagedJava.Platform LINUX = new ManagedJava.Platform("linux", "x64", false);
    private static final String JAVA_CONTENT = "fixture runtime";
    private static final String PACKAGE_ID = "b47bc131-cc83-49c7-a1ab-c02909babfb0";

    @TempDir
    Path clientRoot;

    @Test
    void selectsPinnedWindowsZipAndReusesVerifiedInstallationOffline() throws Exception {
        byte[] archive = zip("distribution/bin/java.exe");
        List<URI> requests = new ArrayList<>();
        ManagedJava runtime = fixture(WINDOWS, archive, archive, requests);

        ManagedJava.Distribution distribution = runtime.lookup(21);
        Path java = runtime.install(distribution, ignored -> {});

        assertEquals(21, distribution.major());
        assertEquals(archive.length, distribution.size());
        assertEquals("zulu21-test.zip", distribution.name());
        assertEquals("cdn.azul.com", distribution.url().getHost());
        assertTrue(requests.getFirst().getQuery().contains("os=windows&arch=x64&archive_type=zip"));
        assertTrue(requests.getFirst().getQuery().contains("java_package_type=jre"));
        assertEquals("/metadata/v1/zulu/packages/" + PACKAGE_ID, requests.get(1).getPath());
        assertEquals(distribution.url(), requests.get(2)); // HEAD
        assertEquals(distribution.url(), requests.get(3)); // GET
        assertEquals(JAVA_CONTENT, Files.readString(java));
        ManagedJava offline = new ManagedJava(clientRoot, WINDOWS, ignored -> {
            throw new IOException("offline");
        });
        assertEquals(java, offline.installed(21).orElseThrow());
        assertEquals(java, offline.install(distribution, null));
        assertTrue(offline.installed(17).isEmpty());
        assertNoStagingDirectories();
    }

    @Test
    void preservesMacBundleAndExecutablePermission() throws Exception {
        assumeTrue(Files.getFileStore(clientRoot).supportsFileAttributeView("posix"));
        byte[] archive = zip("distribution/Contents/Home/bin/java");
        ManagedJava runtime = fixture(MAC, archive, archive, new ArrayList<>());

        Path java = runtime.install(runtime.lookup(21), null);

        assertTrue(java.endsWith("distribution/Contents/Home/bin/java"));
        assertTrue(Files.isExecutable(java));
        assertNoStagingDirectories();
    }

    @Test
    void extractsLinuxArchiveAndResolvesExistingLicenseLinks() throws Exception {
        assumeTrue(Files.getFileStore(clientRoot).supportsFileAttributeView("posix"));
        byte[] archive = tar(TarConstants.LF_SYMLINK, "../base/LICENSE");
        List<URI> requests = new ArrayList<>();
        ManagedJava runtime = fixture(LINUX, archive, archive, requests);

        Path java = runtime.install(runtime.lookup(21), null);

        assertTrue(requests.getFirst().getQuery().contains("os=linux-glibc"));
        assertTrue(requests.getFirst().getQuery().contains("crac_supported=false"));
        assertTrue(Files.isExecutable(java));
        Path license = java.getParent().getParent().resolve("legal/dependent/LICENSE");
        assertTrue(Files.isSymbolicLink(license));
        assertEquals("license", Files.readString(license));
        assertNoStagingDirectories();
    }

    @Test
    void refusesManagedJavaOnMuslWithoutContactingProvider() throws Exception {
        ManagedJava runtime = new ManagedJava(clientRoot, new ManagedJava.Platform("linux", "x64", true), ignored -> {
            throw new AssertionError("Unexpected network request");
        });
        assertTrue(runtime.installed(21).isEmpty());
        IOException error = assertThrows(IOException.class, () -> runtime.lookup(21));
        assertTrue(error.getMessage().contains("musl"));
    }

    @Test
    void usesCdnLengthInsteadOfRoundedMetadataSize() throws Exception {
        byte[] archive = zip("bin/java.exe");
        var lengths = new ArchiveLengths(archive.length + 35, OptionalLong.of(archive.length),
                OptionalLong.of(archive.length));
        ManagedJava runtime = fixture(WINDOWS, archive, archive, new ArrayList<>(), lengths);

        ManagedJava.Distribution distribution = runtime.lookup(21);

        assertEquals(archive.length, distribution.size());
        assertTrue(distribution.sizeExact());
        assertTrue(Files.isRegularFile(runtime.install(distribution, null)));
    }

    @Test
    void checksDigestWhenNeitherCdnResponseContainsLength() throws Exception {
        byte[] archive = zip("bin/java.exe");
        var lengths = new ArchiveLengths(archive.length - 7, OptionalLong.empty(), OptionalLong.empty());
        byte[] corrupt = archive.clone();
        corrupt[0] ^= 1;
        ManagedJava broken = fixture(WINDOWS, archive, corrupt, new ArrayList<>(), lengths);
        assertThrows(IOException.class, () -> broken.install(broken.lookup(21), null));

        ManagedJava runtime = fixture(WINDOWS, archive, archive, new ArrayList<>(), lengths);
        var distribution = runtime.lookup(21);
        assertEquals(archive.length - 7, distribution.size());
        assertFalse(distribution.sizeExact());
        assertTrue(Files.isRegularFile(runtime.install(distribution, null)));
        assertNoStagingDirectories();
    }

    @Test
    void rejectsTruncatedAndChangedArchivesBeforeExtractionAndAllowsRetry() throws Exception {
        byte[] archive = zip("bin/java.exe");
        byte[] truncated = java.util.Arrays.copyOf(archive, archive.length - 1);
        byte[] changed = archive.clone();
        changed[0] ^= 1;
        byte[] oversized = java.util.Arrays.copyOf(archive, archive.length + 1);
        for (byte[] invalid : List.of(truncated, changed, oversized)) {
            ManagedJava runtime = fixture(WINDOWS, archive, invalid, new ArrayList<>());
            List<String> progress = new ArrayList<>();
            assertThrows(IOException.class, () -> runtime.install(runtime.lookup(21), progress::add));
            assertEquals(1, progress.size());
            assertTrue(progress.getFirst().startsWith("Загрузка"));
            assertTrue(runtime.installed(21).isEmpty());
            assertNoStagingDirectories();
        }
        ManagedJava retry = fixture(WINDOWS, archive, archive, new ArrayList<>());
        assertTrue(Files.isRegularFile(retry.install(retry.lookup(21), null)));
    }

    @Test
    void rejectsUnsafePathsAndSpecialTarEntries() throws Exception {
        for (String invalid : List.of("../elsewhere", "/absolute", "dist/../elsewhere", "dist/sub:stream", "dist/NUL")) {
            byte[] archive = zip(invalid);
            ManagedJava runtime = fixture(WINDOWS, archive, archive, new ArrayList<>());
            assertThrows(IOException.class, () -> runtime.install(runtime.lookup(21), null), invalid);
            assertTrue(runtime.installed(21).isEmpty());
            assertNoStagingDirectories();
        }
        for (byte type : List.of(TarConstants.LF_SYMLINK, TarConstants.LF_LINK, TarConstants.LF_CHR, TarConstants.LF_FIFO)) {
            byte[] archive = tar(type, "../../../../elsewhere");
            ManagedJava runtime = fixture(LINUX, archive, archive, new ArrayList<>());
            assertThrows(IOException.class, () -> runtime.install(runtime.lookup(21), null));
            assertTrue(runtime.installed(21).isEmpty());
            assertNoStagingDirectories();
        }
    }

    @Test
    void repairsAStaleCanonicalCacheWithoutRemovingItsFiles() throws Exception {
        Path cached = clientRoot.resolve("runtimes/zulu/windows-x64/21");
        Path stale = Files.createDirectories(cached.resolve("bin")).resolve("java.exe");
        Files.writeString(stale, "old runtime");
        Files.writeString(cached.resolve("release"), release("1.8.0_514", "Windows", "amd64"));
        byte[] archive = zip("bin/java.exe");
        ManagedJava runtime = fixture(WINDOWS, archive, archive, new ArrayList<>());

        assertTrue(runtime.installed(21).isEmpty());
        Path java = runtime.install(runtime.lookup(21), null);

        assertFalse(java.startsWith(cached));
        assertEquals(java, runtime.installed(21).orElseThrow());
        assertEquals(JAVA_CONTENT, Files.readString(java));
        assertEquals("old runtime", Files.readString(stale));
        assertNoStagingDirectories();
    }

    @Test
    void rejectsArchivesWithMismatchedRuntimeVersionOrPlatform() throws Exception {
        for (byte[] archive : List.of(
                zip("bin/java.exe", release("1.8.0_514", "Windows", "amd64")),
                zip("bin/java.exe", release("21.0.4", "Windows", "aarch64")),
                zip("bin/java.exe", release("21.0.4", "Linux", "amd64")))) {
            ManagedJava runtime = fixture(WINDOWS, archive, archive, new ArrayList<>());
            assertThrows(IOException.class, () -> runtime.install(runtime.lookup(21), null));
            assertTrue(runtime.installed(21).isEmpty());
            assertNoStagingDirectories();
        }
    }

    @Test
    void refusesUntrustedArchiveUrlBeforeTransfer() throws Exception {
        byte[] archive = zip("bin/java.exe");
        ManagedJava runtime = fixture(WINDOWS, archive, archive, new ArrayList<>());
        ManagedJava.Distribution verified = runtime.lookup(21);
        for (String invalid : List.of(
                "http://cdn.azul.com/zulu/bin/zulu21-test.zip",
                "https://cdn.azul.com.example.test/zulu/bin/zulu21-test.zip",
                "https://cdn.azul.com/zulu/bin/zulu21-test.zip?redirect=yes")) {
            ManagedJava.Distribution unsafe = new ManagedJava.Distribution(21, verified.name(), verified.size(),
                    URI.create(invalid), verified.sha256(), true);
            assertThrows(IOException.class, () -> runtime.install(unsafe, null), invalid);
        }
        assertTrue(runtime.installed(21).isEmpty());
        assertNoStagingDirectories();
    }

    @Test
    void interruptionDuringTransferLeavesNoInstallOrTemporaryFiles() throws Exception {
        byte[] archive = zip("bin/java.exe");
        ManagedJava.Distribution distribution = fixture(WINDOWS, archive, archive, new ArrayList<>()).lookup(21);
        ManagedJava runtime = new ManagedJava(clientRoot, WINDOWS, ignored -> new ManagedJava.Response(new InputStream() {
            @Override
            public int read() throws IOException {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted read");
            }
        }, OptionalLong.empty()));
        try {
            assertThrows(InterruptedException.class, () -> runtime.install(distribution, null));
        } finally {
            Thread.interrupted();
        }
        assertTrue(runtime.installed(21).isEmpty());
        assertNoStagingDirectories();
    }

    private ManagedJava fixture(ManagedJava.Platform platform, byte[] metadataArchive, byte[] download,
                                List<URI> requests) throws Exception {
        var lengths = new ArchiveLengths(metadataArchive.length, OptionalLong.of(metadataArchive.length),
                OptionalLong.of(metadataArchive.length));
        return fixture(platform, metadataArchive, download, requests, lengths);
    }

    private ManagedJava fixture(ManagedJava.Platform platform, byte[] metadataArchive, byte[] download,
                                List<URI> requests, ArchiveLengths lengths) throws Exception {
        String name = "zulu21-test." + platform.archiveType();
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(metadataArchive));
        String metadata = """
                {
                  "name": "%s",
                  "download_url": "https://cdn.azul.com/zulu/bin/%s",
                  "size": %d,
                  "sha256_hash": "%s",
                  "java_version": [21, 0, 1],
                  "os": "%s",
                  "arch": "%s",
                  "archive_type": "%s",
                  "hw_bitness": 64,
                  "java_package_type": "jre",
                  "availability_type": "CA",
                  "release_status": "ga",
                  "javafx_bundled": false,
                  "crac_supported": false,
                  "lib_c_type": %s
                }
                """.formatted(name, name, lengths.estimate, hash, platform.os(), platform.archFamily(),
                platform.archiveType(), platform.isLinux() ? "\"glibc\"" : "null");
        return new ManagedJava(clientRoot, platform, new ManagedJava.Source() {
            @Override
            public ManagedJava.Response open(URI uri) {
                requests.add(uri);
                if ("api.azul.com".equals(uri.getHost())) {
                    String body = uri.getPath().endsWith("/")
                            ? "[{\"package_uuid\": \"" + PACKAGE_ID + "\"}]"
                            : metadata;
                    return new ManagedJava.Response(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),
                            OptionalLong.empty());
                }
                assertEquals("cdn.azul.com", uri.getHost());
                return new ManagedJava.Response(new ByteArrayInputStream(download), lengths.get);
            }

            @Override
            public OptionalLong archiveLength(URI uri) {
                requests.add(uri);
                assertEquals("cdn.azul.com", uri.getHost());
                return lengths.head;
            }
        });
    }

    private record ArchiveLengths(long estimate, OptionalLong head, OptionalLong get) {
    }

    private static String release(String version, String os, String arch) {
        return "JAVA_VERSION=" + version + "\nOS_NAME=" + os + "\nOS_ARCH=" + arch + "\n";
    }

    private static byte[] zip(String binary) throws IOException {
        String release = binary.endsWith(".exe") ? release("21.0.4", "Windows", "amd64")
                : release("21.0.4", "Darwin", "aarch64");
        return zip(binary, release);
    }

    private static byte[] zip(String binary, String release) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(bytes)) {
            zipFile(zip, binary, JAVA_CONTENT, 0755);
            if (binary.contains("bin/")) {
                zipFile(zip, binary.substring(0, binary.lastIndexOf("bin/")) + "release", release, 0644);
            }
        }
        return bytes.toByteArray();
    }

    private static void zipFile(ZipArchiveOutputStream archive, String name, String content, int mode)
            throws IOException {
        var entry = new ZipArchiveEntry(name);
        entry.setUnixMode(UnixStat.FILE_FLAG | mode);
        archive.putArchiveEntry(entry);
        archive.write(content.getBytes(StandardCharsets.UTF_8));
        archive.closeArchiveEntry();
    }

    private static byte[] tar(byte type, String target) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(new GZIPOutputStream(bytes))) {
            tarFile(tar, "distribution/bin/java", JAVA_CONTENT, 0755);
            tarFile(tar, "distribution/release", release("21.0.4", "Linux", "amd64"), 0644);
            tarFile(tar, "distribution/legal/base/LICENSE", "license", 0644);
            var entry = new TarArchiveEntry("distribution/legal/dependent/LICENSE", type);
            entry.setLinkName(target);
            tar.putArchiveEntry(entry);
            tar.closeArchiveEntry();
        }
        return bytes.toByteArray();
    }

    private static void tarFile(TarArchiveOutputStream archive, String name, String content, int mode)
            throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        var entry = new TarArchiveEntry(name);
        entry.setMode(mode);
        entry.setSize(bytes.length);
        archive.putArchiveEntry(entry);
        archive.write(bytes);
        archive.closeArchiveEntry();
    }

    private void assertNoStagingDirectories() throws IOException {
        try (var paths = Files.walk(clientRoot)) {
            assertFalse(paths.anyMatch(path -> path.getFileName().toString().startsWith(".java-")));
        }
    }
}
