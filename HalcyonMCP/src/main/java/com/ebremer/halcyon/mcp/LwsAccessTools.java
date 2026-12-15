package com.ebremer.halcyon.mcp;

import com.ebremer.lws.client.AccessRequests;
import com.ebremer.lws.client.LwsClient;
import com.ebremer.lws.config.LwsStorageConfig;
import jakarta.json.Json;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * MCP-13: {@code lws_request_access} — file an LWS <em>access request</em> for
 * a resource, as the caller. This is how an agent that was refused (a 403 from
 * any read tool) asks for access the protocol way: a POST to the storage's
 * Data Sharing Service ({@code .access/requests}).
 *
 * <p>The request grants nothing by itself — it records an {@code AccessRequest} whose access
 * item is an ODRL {@code Request} of the LWS ODRL access profile (w3c/lws-protocol#324: the
 * caller's CID URL as the permission's {@code assignee}, the resource as its {@code target}, the
 * requested actions), and a storage controller answers it with a grant. It is the exact document the
 * storage's own {@code AccessRequestPanel} posts ({@link AccessRequests}); the tool just lets an agent
 * file it for itself.
 */
public class LwsAccessTools {

    /** The actions an access request may name (LWS Data Sharing Service). */
    private static final Set<String> ALLOWED = Set.of("read", "modify", "create", "delete");

    @Tool(name = "lws_request_access",
            description = "File an access request for a Linked Web Storage resource on your own "
                    + "behalf - use this when a resource is forbidden (403) and you need access. "
                    + "It records the request with the storage's data-sharing service; it grants "
                    + "nothing until a storage controller approves it. Actions: any of "
                    + "read, modify, create, delete (comma-separated; default read).")
    public String requestAccess(
            @ToolParam(description = "The resource URI to request access to.")
            String resource,
            @ToolParam(required = false,
                    description = "Comma-separated actions: read, modify, create, delete "
                            + "(default read).")
            String actions,
            ToolContext toolContext) {
        McpCaller caller = McpCallers.require(toolContext);
        LwsStorageConfig cfg = LwsSupport.requireWithinStorage(resource);

        Set<String> requested;
        try {
            requested = parseActions(actions);
        } catch (IllegalArgumentException e) {
            return Json.createObjectBuilder()
                    .add("resource", resource).add("error", e.getMessage()).build().toString();
        }

        String cidUrl = caller.cidUrl();
        if (cidUrl == null || cidUrl.isBlank()) {
            return Json.createObjectBuilder()
                    .add("resource", resource)
                    .add("error", "the caller has no CID URL to assign the request to")
                    .build().toString();
        }

        String doc = accessRequestJson(cfg.storageRootUri(), cidUrl, resource, requested);
        LwsClient.Result r = caller.lwsClient().post(cfg.accessRequestsUri(), null,
                AccessRequests.MEDIA_TYPE, doc.getBytes(StandardCharsets.UTF_8), false);
        if (r.status() == 201) {
            return Json.createObjectBuilder()
                    .add("resource", resource)
                    .add("recorded", true)
                    .add("location", r.location() == null ? "" : r.location())
                    .add("note", "recorded; a storage controller must approve it before it grants "
                            + "anything")
                    .build().toString();
        }
        return Json.createObjectBuilder()
                .add("resource", resource)
                .add("status", r.status())
                .add("error", LwsSupport.problem(r.status(), r.body()))
                .build().toString();
    }

    /**
     * Parse and validate the requested actions, preserving order and
     * defaulting to {@code read}. An unknown action is refused — the request
     * must not be filed with a term the service will not understand.
     */
    static Set<String> parseActions(String actions) {
        if (actions == null || actions.isBlank()) {
            return Set.of("read");
        }
        Set<String> out = new LinkedHashSet<>();
        for (String a : actions.split(",")) {
            String action = a.trim().toLowerCase(Locale.ROOT);
            if (action.isEmpty()) {
                continue;
            }
            if (!ALLOWED.contains(action)) {
                throw new IllegalArgumentException("unknown action '" + action
                        + "'; allowed: read, modify, create, delete");
            }
            out.add(action);
        }
        if (out.isEmpty()) {
            return Set.of("read");
        }
        return out;
    }

    /**
     * The {@code AccessRequest} document — the same one the storage's {@code AccessRequestPanel}
     * posts ({@link AccessRequests#request}). Split out so the payload is testable without a live Data
     * Sharing Service.
     */
    static String accessRequestJson(String storage, String cidUrl, String resource, Set<String> actions) {
        return AccessRequests.request(storage, cidUrl, resource, actions).toString();
    }
}
