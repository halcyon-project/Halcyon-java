package com.ebremer.lws.client;

import com.ebremer.lws.vocab.LWS;
import com.ebremer.lws.vocab.ODRL;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import java.util.Collection;

/**
 * The access request a client files with a storage's access request service, in the shape lws10-access
 * and the LWS ODRL access profile give it since w3c/lws-protocol#324 (15 December 2026): an
 * {@code AccessRequest} naming the storage, whose one access item is an ODRL {@code Request} of the
 * profile, asking that the requesting agent be permitted the actions on one resource.
 *
 * <pre>{@code
 * { "@context": ["https://www.w3.org/ns/lws/v1", "https://www.w3.org/ns/lws/odrl/v1"],
 *   "type": ["AccessRequest"],
 *   "storage": "https://storage.example/",
 *   "access": [{ "type": ["Request"],
 *                "profile": "https://www.w3.org/TR/lws10-odrl-profile/",
 *                "permission": [{ "action": ["read"],
 *                                 "assignee": "https://id.example/agent",
 *                                 "target": "https://storage.example/notes/note1" }] }] }
 * }</pre>
 *
 * <p>The one document Halcyon's clients send — the Storage UI's "Request access" and the MCP
 * {@code lws_request_access} tool — so the two cannot drift apart from each other or from the service.
 */
public final class AccessRequests {

    /** The media type an access request is posted as: JSON-LD in the LWS profile. */
    public static final String MEDIA_TYPE = "application/ld+json; profile=\"" + LWS.CONTEXT + "\"";

    private AccessRequests() {
    }

    /**
     * An access request asking that {@code agent} be permitted {@code actions} on {@code resource}.
     *
     * @param storage  the storage URI the request is filed with
     * @param agent    the requesting agent's URI, which is the permission's assignee: the service
     *                 refuses a request made in anybody else's name
     * @param resource the resource access is asked for, a single Storage Resource
     * @param actions  any of {@code read}, {@code modify}, {@code create}, {@code delete}
     */
    public static JsonObject request(String storage, String agent, String resource, Collection<String> actions) {
        JsonArrayBuilder action = Json.createArrayBuilder();
        actions.forEach(action::add);
        return Json.createObjectBuilder()
                .add("@context", Json.createArrayBuilder().add(LWS.CONTEXT).add(ODRL.LWS_ODRL_CONTEXT))
                .add("type", Json.createArrayBuilder().add("AccessRequest"))
                .add("storage", storage)
                .add("access", Json.createArrayBuilder().add(Json.createObjectBuilder()
                        .add("type", Json.createArrayBuilder().add("Request"))
                        .add("profile", ODRL.LWS_PROFILE)
                        .add("permission", Json.createArrayBuilder().add(Json.createObjectBuilder()
                                .add("action", action)
                                .add("assignee", agent)
                                .add("target", resource)))))
                .build();
    }
}
