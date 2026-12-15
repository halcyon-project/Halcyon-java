package com.ebremer.halcyon.mcp;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import java.io.StringReader;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ToolContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MCP-13: the caller guard, action parsing/validation, and the AccessRequest
 * payload shape (the same document the storage panel posts). The POST to the
 * Data Sharing Service is runtime-verified.
 */
class LwsAccessToolsTest {

    private static JsonObject parse(String s) {
        try (var r = Json.createReader(new StringReader(s))) {
            return r.readObject();
        }
    }

    @Test
    void refusesWithoutAVerifiedCaller() {
        assertThrows(IllegalStateException.class, () -> new LwsAccessTools()
                .requestAccess("https://evil/x", "read", new ToolContext(Map.of())));
    }

    @Test
    void actionsDefaultToReadAndRejectUnknowns() {
        assertEquals(Set.of("read"), LwsAccessTools.parseActions(null));
        assertEquals(Set.of("read"), LwsAccessTools.parseActions("  "));
        assertEquals(new LinkedHashSet<>(java.util.List.of("read", "modify")),
                LwsAccessTools.parseActions("read, MODIFY"));
        assertThrows(IllegalArgumentException.class,
                () -> LwsAccessTools.parseActions("read,sudo"),
                "an unknown action must be refused, not filed");
    }

    @Test
    void accessRequestPayloadHasTheExpectedShape() {
        JsonObject doc = parse(LwsAccessTools.accessRequestJson("https://s/",
                "https://localhost:8888/user/alice#me",
                "https://s/c/secret.ttl",
                new LinkedHashSet<>(java.util.List.of("read", "modify"))));
        // lws10-access and the LWS ODRL access profile since w3c/lws-protocol#324 (15 December 2026).
        assertEquals("AccessRequest", doc.getJsonArray("type").getString(0));
        assertEquals(java.util.List.of("https://www.w3.org/ns/lws/v1", "https://www.w3.org/ns/lws/odrl/v1"),
                doc.getJsonArray("@context").getValuesAs(jakarta.json.JsonString.class).stream()
                        .map(jakarta.json.JsonString::getString).toList(), "both contexts");
        assertEquals("https://s/", doc.getString("storage"), "the storage is REQUIRED");
        JsonObject policy = doc.getJsonArray("access").getJsonObject(0);
        assertEquals("Request", policy.getJsonArray("type").getString(0));
        assertEquals("https://www.w3.org/TR/lws10-odrl-profile/", policy.getString("profile"));
        JsonObject permission = policy.getJsonArray("permission").getJsonObject(0);
        assertEquals("https://localhost:8888/user/alice#me", permission.getString("assignee"));
        assertEquals("read", permission.getJsonArray("action").getString(0));
        assertEquals("modify", permission.getJsonArray("action").getString(1));
        assertEquals("https://s/c/secret.ttl", permission.getString("target"),
                "the target must be the requested resource");
    }
}
