package ru.minelab.launcher.minecraft;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CatalogTest {
    @Test
    void rankingAndSearchCannotOverrideOneAnother() {
        for (var ranking : BestCraftCatalog.Ranking.values()) {
            String url = BestCraftCatalog.rankingUrl("a&sort=HIDDEN", ranking);
            assertTrue(url.endsWith("&q=a%26sort%3DHIDDEN"));
            assertTrue(url.contains("edition=JAVA&status=ONLINE"));
            assertEquals(ranking != BestCraftCatalog.Ranking.DEFAULT, url.contains("&sort=" + ranking.name()));
            assertTrue(ranking.url().startsWith("https://bestcraft.pro/"));
        }
    }

    @Test
    void includesEveryVersionTypeInManifestOrderWithoutAllowingDirectoryTraversal() {
        var versions = VersionManifestService.parse(JsonParser.parseString("""
                {"versions":[
                  {"id":"26.4","type":"release"},
                  {"id":"1.14 Pre-Release 3","type":"snapshot"},
                  {"id":"1.0","type":"release"},
                  {"id":"b1.7.3","type":"old_beta"},
                  {"id":"rd-132211","type":"old_alpha"},
                  {"id":"../unsafe","type":"release"}]}
                """).getAsJsonObject());
        assertEquals(List.of("26.4", "1.14 Pre-Release 3", "1.0", "b1.7.3", "rd-132211"),
                versions.stream().map(MinecraftVersion::id).toList());
    }

    @Test
    void featuredProjectRequiresMatchingPublicIdAndKeepsItsJavaAddressWhenOffline() {
        var card = JsonParser.parseString("""
                {"id":31,"name":"Маяк","endpoints":[
                  {"platform":"BEDROCK","host":"bedrock.test","status":"ONLINE"},
                  {"platform":"JAVA","host":"beach.test","status":"OFFLINE","onlinePlayers":30,"latencyMs":15}]}
                """).getAsJsonObject();
        assertTrue(BestCraftCatalog.parseFeatured(card, 32).isEmpty());
        var entry = BestCraftCatalog.parseFeatured(card, 31).getFirst();
        assertEquals("beach.test", entry.address());
        assertEquals(-1, entry.players());
        assertEquals(-1, entry.latencyMs());
    }

    @Test
    void preservesIpv6AndRejectsInvalidLiterals() {
        var servers = BestCraftCatalog.parse(JsonParser.parseString("""
                {"content":[
                  {"name":"IPv6","endpoints":[{"platform":"JAVA","status":"ONLINE","host":"[2001:db8::1]","port":25566}]},
                  {"name":"Invalid","endpoints":[{"platform":"JAVA","status":"ONLINE","host":"aa::bb::cc"}]}
                ]}
                """).getAsJsonObject());
        assertEquals(1, servers.size());
        assertEquals("[2001:db8::1]:25566", servers.getFirst().address());
        assertEquals("2001:db8::1", servers.getFirst().target().host);
    }

    @Test
    void takesOnlyOnlineJavaEndpointsAndKeepsNonstandardPort() {
        var results = BestCraftCatalog.parse(JsonParser.parseString("""
                {"content":[
                  {"name":"Crossplay","position":13,"endpoints":[
                    {"platform":"BEDROCK","host":"bedrock.test","status":"ONLINE"},
                    {"platform":"JAVA","host":"java.test","port":25569,"status":"ONLINE",
                     "onlinePlayers":12,"supportedVersions":["1.8","1.20"]}]},
                  {"name":"Launcher-only","endpoints":[]},
                  {"name":"Offline","endpoints":[{"platform":"JAVA","status":"OFFLINE","host":"down.test"}]},
                  {"name":"Invalid","endpoints":[{"platform":"JAVA","status":"ONLINE","host":"--bad"}]},
                  {"name":"Invalid port","endpoints":[{"platform":"JAVA","status":"ONLINE","host":"host.test","port":65536}]}
                ]}
                """).getAsJsonObject());
        assertEquals(1, results.size());
        var server = results.getFirst();
        assertEquals("java.test:25569", server.address());
        assertEquals(server.address(), server.target().address());
        assertEquals(12, server.players());
        assertEquals(13, server.position());
        assertEquals("1.8, 1.20", server.versions());
        assertFalse(server.target().acceptServerResourcePack);
    }
}
