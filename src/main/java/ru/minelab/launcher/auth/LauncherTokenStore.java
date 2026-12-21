package ru.minelab.launcher.auth;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.platform.win32.Crypt32Util;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.UUID;

/** A local file contains only a random Keychain item name or the current user's DPAPI ciphertext. */
public class LauncherTokenStore {
    private final Path file;

    public LauncherTokenStore(Path directory) {
        file = directory.resolve("bestcraft-device");
    }

    public boolean supported() {
        return Platform.isMac() || Platform.isWindows();
    }

    private String item() throws IOException {
        String id = Files.readString(file, StandardCharsets.US_ASCII);
        if (!UUID.fromString(id).toString().equals(id)) throw new IOException("Некорректный идентификатор устройства.");
        return id;
    }

    public String load() throws IOException {
        if (!supported() || !Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > 4096)
            throw new IOException("Невозможно прочитать данные входа.");
        byte[] bytes = Platform.isMac() ? Mac.read(item()) : Crypt32Util.cryptUnprotectData(Files.readAllBytes(file));
        if (bytes == null) return null;
        String token = new String(bytes, StandardCharsets.US_ASCII);
        if (!BestCraftClient.validSecret(token)) throw new IOException("Сохранённая сессия недействительна.");
        return token;
    }

    public void save(String token) throws IOException {
        if (!supported() || !BestCraftClient.validSecret(token)) throw new IOException("Хранилище недоступно.");
        var temp = Files.createTempFile(file.getParent(), "bestcraft-device-", ".tmp");
        String id = UUID.randomUUID().toString();
        boolean stored = false;
        try {
            var bytes = token.getBytes(StandardCharsets.US_ASCII);
            if (Platform.isMac()) {
                Files.writeString(temp, id, StandardCharsets.US_ASCII);
                Mac.add(id, bytes);
                stored = true;
            } else {
                Files.write(temp, Crypt32Util.cryptProtectData(bytes));
            }
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            stored = false;
        } finally {
            Files.deleteIfExists(temp);
            if (stored) Mac.remove(id);
        }
    }

    public void clear() throws IOException {
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return;
        try {
            if (Platform.isMac() && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == 36)
                Mac.remove(item());
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static final class Mac {
        private interface Security extends Library {
            int SecKeychainAddGenericPassword(Pointer keychain, int serviceLen, String service,
                    int accountLen, String account, int length, byte[] password, PointerByReference item);
            int SecKeychainFindGenericPassword(Pointer keychain, int serviceLen, String service,
                    int accountLen, String account, IntByReference length, PointerByReference data, PointerByReference item);
            int SecKeychainItemFreeContent(Pointer attributes, Pointer data);
            int SecKeychainItemDelete(Pointer item);
        }
        private interface CoreFoundation extends Library {
            void CFRelease(Pointer item);
        }
        private static final Security API = Native.load("Security", Security.class);
        private static final CoreFoundation CF = Native.load("CoreFoundation", CoreFoundation.class);
        private static final String SERVICE = "pro.bestcraft.launcher";
        private static final int NOT_FOUND = -25300;

        private static void check(int status) throws IOException {
            if (status != 0) throw new IOException("Связка ключей недоступна.");
        }

        static void add(String id, byte[] secret) throws IOException {
            check(API.SecKeychainAddGenericPassword(null, SERVICE.length(), SERVICE, id.length(), id,
                    secret.length, secret, null));
        }

        static byte[] read(String id) throws IOException {
            var length = new IntByReference();
            var value = new PointerByReference();
            int status = API.SecKeychainFindGenericPassword(null, SERVICE.length(), SERVICE, id.length(), id,
                    length, value, null);
            if (status == NOT_FOUND) return null;
            check(status);
            try {
                if (length.getValue() != 43) throw new IOException("Некорректная сессия.");
                return value.getValue().getByteArray(0, length.getValue());
            } finally {
                API.SecKeychainItemFreeContent(null, value.getValue());
            }
        }

        static void remove(String id) throws IOException {
            var item = new PointerByReference();
            int status = API.SecKeychainFindGenericPassword(null, SERVICE.length(), SERVICE, id.length(), id,
                    null, null, item);
            if (status == NOT_FOUND) return;
            check(status);
            try { check(API.SecKeychainItemDelete(item.getValue())); }
            finally { CF.CFRelease(item.getValue()); }
        }
    }
}
