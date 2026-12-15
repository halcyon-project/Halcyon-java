package com.ebremer.lws.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ebremer.lws.vocab.LWS;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Pins which linkset relations the server owns, and what a client's edit of a linkset leaves.
 *
 * <p>lws10-core lists the storage link among the metadata a server must make discoverable, and the
 * linkset is where a resource's metadata is addressable. It follows that the relation is
 * server-managed: if a client could PATCH it, a resource could claim to belong to a storage it
 * does not, and a client trusting the linkset over the Link header would then authenticate against
 * the wrong authorization server. Since w3c/lws-protocol#323 (14 December 2026) the linkset's
 * {@code linkset} and {@code describedby} links are read-only too, {@code type} keeps its LWS class
 * and takes the client's other types, and a user-defined link may be anchored anywhere.
 */
class LinksetJsonTest {

    private static final String STORAGE = "https://localhost:8888/W3Clws/";
    private static final String R = STORAGE + "notes/list.txt";
    private static final String META = R + ".meta";
    private static final String DATA = LWS.DataResource.getURI();
    private static final String PERSON = "https://schema.org/Person";

    /** The server-managed links of {@code R}, as LwsServlet derives them. */
    private static Map<String, List<String>> server(String... declared) {
        Map<String, List<String>> links = new LinkedHashMap<>();
        links.put("linkset", List.of(META));
        links.put("describedby", List.of(R + ".desc"));
        links.put(LWS.REL_STORAGE, List.of(STORAGE));
        List<String> types = new ArrayList<>(List.of(DATA));
        types.addAll(List.of(declared));
        links.put("type", types);
        links.put("up", List.of(STORAGE + "notes/"));
        links.put("acl", List.of(R + ".acr"));
        return links;
    }

    @Test
    void theStorageLinksetAndDescribedbyRelationsAreServerManaged() {
        assertTrue(LinksetJson.SERVER_MANAGED.containsAll(
                List.of(LWS.REL_STORAGE, "linkset", "describedby", "type", "up")));
    }

    /** RFC 8288 section 3.3: registered relation types compare case-insensitively; extension types are URIs. */
    @Test
    void relationTypesAreRegisteredNamesOrUris() {
        assertEquals("describedby", LinksetJson.relation("describedBy"), "lws10-core's own spelling");
        assertEquals("license", LinksetJson.relation("License"));
        assertEquals("https://example.org/rels/Reviewer", LinksetJson.relation("https://example.org/rels/Reviewer"));
        for (String no : new String[] {null, "", "not a rel", "1st", "rel\"", "x:", "über"}) {
            assertNull(LinksetJson.relation(no), no);
        }
    }

    @Test
    void aMergePatchTouchingTheStorageRelationIsRejectedNotIgnored() {
        Map<String, Map<String, List<String>>> current = Map.of(R, Map.of("license",
                List.of("https://example.org/cc-by")));
        List<String> rejected = new ArrayList<>();

        LinksetJson.Edit out = LinksetJson.merge(read("{\"" + LWS.REL_STORAGE
                + "\": [{\"href\": \"https://evil/\"}]}"), R, META, current, server(), rejected);

        assertEquals(List.of(LWS.REL_STORAGE), rejected,
                "silently ignoring it would leave the client believing it had worked");
        assertEquals(current, out.links());
    }

    @Test
    void aUserManagedRelationIsReplacedWholesaleAndRemovedByNull() {
        Map<String, Map<String, List<String>>> current = Map.of(R, Map.of(
                "license", List.of("https://example.org/cc-by"),
                "author", List.of("https://example.org/alice")));

        Map<String, List<String>> added = LinksetJson.merge(read(
                "{\"license\": [{\"href\": \"https://example.org/cc0\"}]}"), R, META, current, server(),
                new ArrayList<>()).links().get(R);
        assertEquals(List.of("https://example.org/cc0"), added.get("license"));
        assertEquals(List.of("https://example.org/alice"), added.get("author"),
                "a relation the patch never mentioned is untouched");

        Map<String, List<String>> dropped = LinksetJson.merge(read("{\"license\": null}"), R, META,
                current, server(), new ArrayList<>()).links().get(R);
        assertTrue(!dropped.containsKey("license"));
    }

    /** The RFC 9264 document a GET returns reads as the same relations as the relation map. */
    @Test
    void aLinksetDocumentMergePatchIsReadAsItsRelations() {
        List<String> rejected = new ArrayList<>();

        LinksetJson.Edit out = LinksetJson.merge(read("{\"linkset\": [{\"anchor\": \"" + R
                + "\", \"license\": [{\"href\": \"https://example.org/cc0\"}]}]}"), R, META, Map.of(),
                server(), rejected);

        assertEquals(List.of(), rejected);
        assertEquals(Map.of(R, Map.of("license", List.of("https://example.org/cc0"))), out.links());
        assertNull(out.types(), "a patch that leaves type alone leaves the client's types alone");
    }

    /** Sending back what was read is not an attempt to set a server-managed relation; changing it is. */
    @Test
    void aServerManagedRelationInADocumentPatchMayOnlyBeEchoed() {
        List<String> echoed = new ArrayList<>();
        LinksetJson.Edit out = LinksetJson.merge(read("{\"linkset\": [{\"anchor\": \"" + R
                + "\", \"up\": [{\"href\": \"" + STORAGE + "notes/\"}],"
                + " \"describedby\": [{\"href\": \"list.txt.desc\", \"type\": \"text/turtle\"}],"
                + " \"license\": [{\"href\": \"https://example.org/cc0\"}]}]}"), R, META, Map.of(),
                server(), echoed);
        assertEquals(List.of(), echoed, "relative hrefs resolve against the linkset's URI");
        assertEquals(java.util.Set.of("license"), out.links().get(R).keySet());

        List<String> changed = new ArrayList<>();
        LinksetJson.merge(read("{\"linkset\": [{\"anchor\": \"" + R
                + "\", \"up\": [{\"href\": \"" + STORAGE + "\"}],"
                + " \"describedby\": [{\"href\": \"https://shapes.example/S\"}]}]}"), R, META, Map.of(),
                server(), changed);
        assertEquals(List.of("up", "describedby"), changed);
    }

    /** w3c/lws-protocol#323: user-defined links may be anchored anywhere; server-managed ones never are. */
    @Test
    void aMergePatchMayAnchorUserLinksElsewhere() {
        List<String> rejected = new ArrayList<>();
        LinksetJson.Edit out = LinksetJson.merge(read("{\"linkset\": ["
                + "{\"anchor\": \"#items\", \"author\": [{\"href\": \"https://id.example/alice\"}]},"
                + "{\"anchor\": \"" + STORAGE + "other\", \"up\": [{\"href\": \"" + STORAGE + "\"}]}]}"),
                R, META, Map.of(), server(), rejected);
        assertEquals(Map.of("author", List.of("https://id.example/alice")), out.links().get(META + "#items"),
                "a relative anchor resolves against the linkset's URI");
        assertEquals(List.of("up (anchored at " + STORAGE + "other)"), rejected);
    }

    /** A relation map that tries to set the server-managed linkset relation is still refused as one. */
    @Test
    void aRelationMapSettingTheLinksetRelationIsRejected() {
        List<String> rejected = new ArrayList<>();
        LinksetJson.merge(read("{\"linkset\": [{\"href\": \"https://evil/\"}]}"), R, META, Map.of(),
                server(), rejected);
        assertEquals(List.of("linkset"), rejected);
    }

    /** type keeps the LWS class; its other targets are the client's, outside the LWS and LDP namespaces. */
    @Test
    void theClientsTypesAreTheTypeTargetsButTheLwsClass() {
        assertEquals(List.of(PERSON), LinksetJson.clientTypes(List.of(DATA, PERSON), DATA));
        assertEquals(List.of(), LinksetJson.clientTypes(List.of(DATA), DATA));
        assertNull(LinksetJson.clientTypes(List.of(PERSON), DATA), "the class may not be dropped");
        assertNull(LinksetJson.clientTypes(List.of(DATA, LWS.Container.getURI()), DATA));
        assertNull(LinksetJson.clientTypes(List.of(DATA, "http://www.w3.org/ns/ldp#Resource"), DATA));

        List<String> rejected = new ArrayList<>();
        LinksetJson.Edit set = LinksetJson.merge(read("{\"type\": [{\"href\": \"" + DATA + "\"}, {\"href\": \""
                + PERSON + "\"}]}"), R, META, Map.of(), server(), rejected);
        assertEquals(List.of(), rejected);
        assertEquals(List.of(PERSON), set.types());
        LinksetJson.merge(read("{\"type\": null}"), R, META, Map.of(), server(PERSON), rejected);
        assertEquals(List.of("type"), rejected);
    }

    /** The links of a whole linkset document, as a JSON Patch leaves it (w3c/lws-protocol#255). */
    @Test
    void aPatchedDocumentYieldsItsUserLinksAcrossContextObjects() {
        List<String> rejected = new ArrayList<>();
        Map<String, List<String>> s = server(PERSON);
        JsonObject doc = LinksetJson.build(R, s);
        String patched = doc.toString().replace("\"anchor\":\"" + R + "\",",
                "\"anchor\":\"" + R + "\", \"license\": [{\"href\": \"https://example.org/cc-by\", \"title\": \"kept as href\"}],");
        patched = patched.substring(0, patched.length() - 2) + ","
                + "{\"anchor\": \"" + R + "\", \"author\": [{\"href\": \"https://example.org/shape\"}],"
                + " \"license\": [{\"href\": \"https://example.org/cc-by\"}], \"bookmark\": []},"
                + "{\"anchor\": \"" + R + "#section\", \"cite-as\": [{\"href\": \"https://doi.example/1\"}]}]}";

        LinksetJson.Edit edit = LinksetJson.edit(Json.createReader(new StringReader(patched)).readValue(),
                R, META, s, rejected);

        assertEquals(List.of(), rejected);
        assertEquals(Map.of("license", List.of("https://example.org/cc-by"),
                "author", List.of("https://example.org/shape")), edit.links().get(R));
        assertEquals(Map.of("cite-as", List.of("https://doi.example/1")), edit.links().get(R + "#section"));
        assertEquals(List.of(PERSON), edit.types());
    }

    @Test
    void aPatchedDocumentThatChangesOrDropsAServerManagedRelationIsRejected() {
        Map<String, List<String>> s = Map.of("up", List.of(STORAGE + "notes/"),
                "type", List.of(DATA));
        List<String> rejected = new ArrayList<>();

        LinksetJson.edit(read("{\"linkset\": [{\"anchor\": \"" + R + "\","
                + " \"up\": [{\"href\": \"https://linkset.invalid/forged/\"}]}]}"), R, META, s, rejected);

        assertEquals(List.of("up", "type"), rejected);
    }

    @Test
    void aPatchedDocumentMayNotAddAReadOnlyLinkOrOneAnchoredElsewhere() {
        List<String> rejected = new ArrayList<>();
        Map<String, List<String>> s = server();
        JsonObject doc = LinksetJson.build(R, s, Map.of(STORAGE + "other",
                Map.of("linkset", List.of(STORAGE + "x.meta"))));
        String twice = doc.toString().replace("\"linkset\":[{\"href\":\"" + META + "\",",
                "\"linkset\":[{\"href\":\"" + STORAGE + "forged.meta\"},{\"href\":\"" + META + "\",");

        LinksetJson.edit(Json.createReader(new StringReader(twice)).readValue(), R, META, s, rejected);

        assertEquals(List.of("linkset", "linkset (anchored at " + STORAGE + "other)"), rejected,
                "exactly one linkset link, anchored at the resource");
    }

    @Test
    void aPatchedResultThatIsNotALinksetDocumentIsRefused() {
        for (String doc : List.of(
                "{\"linkset\": \"not a linkset\"}",
                "{\"linkset\": [], \"extra\": 1}",
                "[]",
                "{\"linkset\": [{\"license\": [{\"href\": \"https://example.org/l\"}]}]}",
                "{\"linkset\": [{\"anchor\": \"" + R + "\", \"license\": {\"href\": \"https://example.org/l\"}}]}",
                "{\"linkset\": [{\"anchor\": \"" + R + "\", \"license\": [\"https://example.org/l\"]}]}",
                "{\"linkset\": [{\"anchor\": \"" + R + "\", \"not a relation\": []}]}",
                "{\"linkset\": [{\"anchor\": \"" + R + "\", \"license\": [{\"href\": \"not a uri\"}]}]}")) {
            assertThrows(IllegalArgumentException.class, () -> LinksetJson.edit(
                    Json.createReader(new StringReader(doc)).readValue(), R, META, Map.of(), new ArrayList<>()), doc);
        }
    }

    /** "all link context objects ... MUST have an explicit anchor member", the resource's first. */
    @Test
    void aLinksetNamesTheAnchorOfEveryContextObject() {
        JsonObject doc = LinksetJson.build(R, server(), Map.of(R + "#items",
                Map.of("author", List.of("https://id.example/alice"))));
        var contexts = doc.getJsonArray("linkset");
        assertEquals(2, contexts.size());
        JsonObject own = contexts.get(0).asJsonObject();
        assertEquals(R, own.getString("anchor"));
        assertEquals(STORAGE, own.getJsonArray(LWS.REL_STORAGE).get(0).asJsonObject().getString("href"));
        assertEquals("application/linkset+json",
                own.getJsonArray("linkset").get(0).asJsonObject().getString("type"));
        assertEquals("text/turtle", own.getJsonArray("describedby").get(0).asJsonObject().getString("type"));
        assertEquals(R + "#items", contexts.get(1).asJsonObject().getString("anchor"));
    }

    /**
     * A move asks for its destination through the up link of the patched linkset (lws10-core,
     * Moving Resources): what a JSON Patch leaves there, across every context object anchored at the
     * resource.
     */
    @Test
    void theUpLinkAPatchedDocumentHoldsIsReadAsTheMoveDestination() {
        JsonObject doc = read("{\"linkset\": [{\"anchor\": \"" + R + "\", \"up\": [{\"href\": \""
                + STORAGE + "archive/\"}]}, {\"anchor\": \"" + R + "\", \"up\": [{\"href\": \""
                + STORAGE + "archive/\"}, {\"href\": \"" + STORAGE + "other/\"}]},"
                + " {\"anchor\": \"" + STORAGE + "x\", \"up\": [{\"href\": \"" + STORAGE + "y/\"}]}]}");
        assertEquals(List.of(STORAGE + "archive/", STORAGE + "other/"),
                LinksetJson.targets(doc, R, META, "up"));
        assertEquals(List.of(), LinksetJson.targets(read("{\"linkset\": [{\"anchor\": \"" + R + "\"}]}"),
                R, META, "up"), "a patch that removed up leaves none");
    }

    /** ...and what a merge patch sets it to, in either shape, or nothing when it leaves it alone. */
    @Test
    void theUpLinkAMergePatchSetsIsReadInEitherShape() {
        assertEquals(java.util.Optional.of(List.of(STORAGE + "archive/")), LinksetJson.mergeTargets(
                read("{\"up\": [{\"href\": \"" + STORAGE + "archive/\"}]}"), R, META, "up"));
        assertEquals(java.util.Optional.of(List.of(STORAGE + "archive/")), LinksetJson.mergeTargets(
                read("{\"linkset\": [{\"anchor\": \"" + R + "\", \"up\": [{\"href\": \"../archive/\"}]}]}"),
                R, META, "up"));
        assertEquals(java.util.Optional.of(List.of()), LinksetJson.mergeTargets(read("{\"up\": null}"),
                R, META, "up"), "null asks for no up link at all");
        assertEquals(java.util.Optional.empty(), LinksetJson.mergeTargets(
                read("{\"license\": [{\"href\": \"https://example.org/l\"}]}"), R, META, "up"));
    }

    private static JsonObject read(String json) {
        try (var r = Json.createReader(new StringReader(json))) {
            return r.readObject();
        }
    }
}
