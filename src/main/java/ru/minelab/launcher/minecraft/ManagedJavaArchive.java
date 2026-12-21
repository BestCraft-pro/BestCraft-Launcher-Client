package ru.minelab.launcher.minecraft;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarConstants;
import org.apache.commons.compress.archivers.zip.UnixStat;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

final class ManagedJavaArchive {
    private static final long MAX_EXTRACTED_BYTES = 2L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 100_000;
    private static final int MAX_LINK_LENGTH = 4096;
    private static final Pattern WINDOWS_DEVICE_NAME = Pattern.compile(
            "(?i)(?:CON|PRN|AUX|NUL|COM[1-9¹²³]|LPT[1-9¹²³])(?:\\..*)?");

    private final Path directory;
    private final List<SymbolicLink> links = new ArrayList<>();
    private final byte[] buffer = new byte[64 * 1024];
    private long remainingBytes = MAX_EXTRACTED_BYTES;
    private int entries;

    private ManagedJavaArchive(Path directory) {
        this.directory = directory;
    }

    static void extract(Path archive, Path directory, String archiveType) throws IOException, InterruptedException {
        ManagedJavaArchive extractor = new ManagedJavaArchive(directory);
        switch (archiveType) {
            case "zip" -> extractor.extractZip(archive);
            case "tar.gz" -> extractor.extractTar(archive);
            default -> throw new IOException("Неизвестный формат архива Java");
        }
        extractor.createLinks();
    }

    private void extractZip(Path archive) throws IOException, InterruptedException {
        try (ZipFile zip = ZipFile.builder().setPath(archive).get()) {
            var members = zip.getEntries();
            while (members.hasMoreElements()) {
                ZipArchiveEntry entry = members.nextElement();
                Path path = entryPath(entry.getName(), entry.isDirectory());
                int mode = entry.getUnixMode();
                int type = mode & UnixStat.FILE_TYPE_FLAG;
                if (entry.isDirectory() && (type == 0 || type == UnixStat.DIR_FLAG)) {
                    Files.createDirectories(path);
                } else if (entry.isUnixSymlink() && !entry.isDirectory()) {
                    try (InputStream input = zip.getInputStream(entry)) {
                        byte[] bytes = input.readNBytes(MAX_LINK_LENGTH + 1);
                        if (bytes.length > MAX_LINK_LENGTH || bytes.length != entry.getSize()) {
                            throw invalidArchive();
                        }
                        deferLink(path, new String(bytes, StandardCharsets.UTF_8));
                    }
                } else if (!entry.isDirectory() && (type == 0 || type == UnixStat.FILE_FLAG)
                        && zip.canReadEntryData(entry)) {
                    try (InputStream input = zip.getInputStream(entry)) {
                        extractFile(path, input, entry.getSize(), mode);
                    }
                } else {
                    throw invalidArchive();
                }
            }
        }
    }

    private void extractTar(Path archive) throws IOException, InterruptedException {
        try (var tar = new TarArchiveInputStream(new GZIPInputStream(Files.newInputStream(archive)))) {
            for (TarArchiveEntry entry; (entry = tar.getNextEntry()) != null; ) {
                byte type = entry.getLinkFlag();
                boolean directoryEntry = type == TarConstants.LF_DIR;
                Path path = entryPath(entry.getName(), directoryEntry);
                if (!entry.isCheckSumOK()) {
                    throw invalidArchive();
                }
                if (directoryEntry && entry.getSize() == 0) {
                    Files.createDirectories(path);
                } else if (type == TarConstants.LF_SYMLINK && entry.getSize() == 0) {
                    deferLink(path, entry.getLinkName());
                } else if ((type == TarConstants.LF_NORMAL || type == TarConstants.LF_OLDNORM)
                        && !entry.isSparse() && tar.canReadEntryData(entry)) {
                    extractFile(path, tar, entry.getSize(), entry.getMode());
                } else {
                    throw invalidArchive();
                }
            }
        }
    }

    private Path entryPath(String name, boolean isDirectory) throws IOException, InterruptedException {
        ManagedJava.verifyNotInterrupted();
        if (++entries > MAX_ENTRIES) {
            throw invalidArchive();
        }
        Path relative = relativePath(name);
        for (Path component : relative) {
            if (component.toString().equals("..")) {
                throw invalidArchive();
            }
        }
        Path path = directory.resolve(relative).normalize();
        if (!path.startsWith(directory) || (!isDirectory && path.equals(directory))) {
            throw invalidArchive();
        }
        return path;
    }

    private static Path relativePath(String name) throws IOException {
        if (name.isBlank() || name.charAt(0) == '/' || name.contains("\\") || name.contains(":")) {
            throw invalidArchive();
        }
        try {
            Path relative = Path.of(name);
            for (Path component : relative) {
                String part = component.toString();
                if (part.equals(".") || part.equals("..")) {
                    continue;
                }
                if (part.endsWith(" ") || part.endsWith(".") || WINDOWS_DEVICE_NAME.matcher(part).matches()) {
                    throw invalidArchive();
                }
            }
            return relative;
        } catch (InvalidPathException ex) {
            throw new IOException("Недопустимый путь в архиве Java", ex);
        }
    }

    private void extractFile(Path path, InputStream input, long size, int mode) throws IOException, InterruptedException {
        if (size < 0 || size > remainingBytes) {
            throw invalidArchive();
        }
        remainingBytes -= size;
        Files.createDirectories(path.getParent());
        long written = 0;
        try (var output = Files.newOutputStream(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            for (int count; (count = input.read(buffer)) != -1; ) {
                ManagedJava.verifyNotInterrupted();
                written += count;
                if (written > size) {
                    throw invalidArchive();
                }
                output.write(buffer, 0, count);
            }
        }
        if (written != size) {
            throw invalidArchive();
        }
        if ((mode & 0111) != 0 && Files.getFileAttributeView(path, PosixFileAttributeView.class) != null) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    private void deferLink(Path path, String name) throws IOException {
        Path target = path.getParent().resolve(relativePath(name)).normalize();
        if (!target.startsWith(directory)) {
            throw invalidArchive();
        }
        Files.createDirectories(path.getParent());
        links.add(new SymbolicLink(path, target));
    }

    private void createLinks() throws IOException, InterruptedException {
        // Resolve against regular files already written, before any links can affect traversal.
        for (SymbolicLink link : links) {
            if (!Files.isRegularFile(link.target, LinkOption.NOFOLLOW_LINKS)) {
                throw invalidArchive();
            }
        }
        for (SymbolicLink link : links) {
            ManagedJava.verifyNotInterrupted();
            Files.createSymbolicLink(link.path, link.path.getParent().relativize(link.target));
        }
    }

    private static IOException invalidArchive() {
        return new IOException("Архив Java содержит недопустимые или повреждённые записи");
    }

    private record SymbolicLink(Path path, Path target) {
    }
}
