package ru.minelab.launcher.minecraft;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.file.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(12)
class WorldLinkTest {
    @TempDir Path temp;

    @Test void rejectsExternalDestinationsSpoofedChatAndStoppedWorld() throws Exception {
        assertThrows(IOException.class, () -> WorldLink.normalize("https://example.org/BC-23456789AB"));
        assertThrows(IOException.class, () -> WorldLink.normalize("bestcraft://join/BC-23456789AB?host=example.org"));
        assertThrows(IOException.class, () -> WorldLink.lanPort("[Render thread/INFO]: [CHAT] <Guest> Local game hosted on port [2222]"));
        var open = "[12:33:01] [Server thread/INFO]: Started serving on 23456\n";
        assertEquals(23456, WorldLink.lanPort(open));
        assertThrows(IOException.class, () -> WorldLink.lanPort(open + "[12:33:02] [Server thread/INFO]: Stopping server\n"));
        assertThrows(IOException.class, () -> WorldLink.lanPort(open.replace("23456", "99999")));
    }

    @Test void unknownAndRepeatedModsAreRejectedAndNeverSent() throws Exception {
        Files.createDirectory(temp.resolve("mods"));
        Files.writeString(temp.resolve("mods/manual.jar"), "local");
        assertThrows(IOException.class, () -> WorldPack.share(temp, "1.21.1", LoaderType.FABRIC, null));
        var mod = new WorldPack.Required(ModCatalog.Source.MODRINTH, "foo", "bar", "a".repeat(40));
        assertThrows(IllegalArgumentException.class, () -> new WorldPack("1.21.1", LoaderType.VANILLA, List.of(mod)));
        assertThrows(IllegalArgumentException.class, () -> new WorldPack("1.21.1", LoaderType.FABRIC, List.of(mod, mod)));
        assertThrows(IllegalArgumentException.class, () -> new WorldPack("../game", LoaderType.FABRIC, List.of()));
        var out = new ByteArrayOutputStream();
        var data = new DataOutputStream(out);
        data.writeUTF("1.21.1");
        data.writeUTF("FABRIC");
        data.writeByte(65);
        assertThrows(IOException.class, () -> WorldPack.read(new DataInputStream(new ByteArrayInputStream(out.toByteArray()))));
    }

    @Test void resolvesOnlyTheExactOfficialReleaseBeforeInstall() throws Exception {
        var catalog = new ModCatalog(null, null, url -> JsonParser.parseString(switch (url) {
            case "https://api.modrinth.com/v2/project/foo" -> """
                    {"id":"foo","project_type":"mod","title":"Test mod","client_side":"required"}""";
            case "https://api.modrinth.com/v2/version/bar" -> """
                    {"id":"bar","project_id":"foo","version_number":"0.1","loaders":["fabric"],"game_versions":["1.21.1"],
                    "files":[{"primary":true,"filename":"foo.jar","size":20,"url":"https://cdn.modrinth.com/foo.jar",
                    "hashes":{"sha1":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}}]}""";
            default -> throw new AssertionError(url);
        }));
        var mod = new WorldPack.Required(ModCatalog.Source.MODRINTH, "foo", "bar", "a".repeat(40));
        var pack = new WorldPack("1.21.1", LoaderType.FABRIC, List.of(mod));
        var data = new ByteArrayOutputStream();
        pack.write(new DataOutputStream(data));
        assertEquals(pack, WorldPack.read(new DataInputStream(new ByteArrayInputStream(data.toByteArray()))));
        assertEquals(20, pack.resolve(catalog).size());
        var changed = new WorldPack.Required(ModCatalog.Source.MODRINTH, "foo", "bar", "b".repeat(40));
        assertThrows(IOException.class, () -> new WorldPack("1.21.1", LoaderType.FABRIC, List.of(changed)).resolve(catalog));
        assertThrows(IOException.class, () -> new WorldPack("1.21.1", LoaderType.FORGE, List.of(mod)).resolve(catalog));
    }
}
