package com.ebremer.lws.sharing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ebremer.lws.auth.AgentContext;
import com.ebremer.lws.authz.AccessControl;
import com.ebremer.lws.authz.Operation;
import com.ebremer.lws.config.LwsStorageConfig;
import com.ebremer.lws.config.NamingPolicyType;
import com.ebremer.lws.http.Problem;
import com.ebremer.lws.odrl.Odrl;
import com.ebremer.lws.odrl.OdrlPolicyStore;
import com.ebremer.lws.odrl.OdrlProfile;
import com.ebremer.lws.store.LwsResource;
import com.ebremer.lws.store.LwsStore;
import com.ebremer.lws.store.ResourceRegistry;
import com.ebremer.lws.store.ResourceType;
import com.ebremer.lws.vocab.ACL;
import com.ebremer.lws.vocab.ACP;
import com.ebremer.lws.vocab.LWS;
import com.ebremer.lws.vocab.ODRL;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import java.io.StringReader;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.vocabulary.RDF;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

/**
 * Access requests and grants whose access items are ODRL policies of the LWS ODRL access profile, as
 * lws10-access and lws10-odrl-profile have them since w3c/lws-protocol#324 (15 December 2026): a
 * {@code Request} or an {@code Agreement}, naming the profile, with permissions whose targets are a
 * single Storage Resource or an {@code AssetCollection} of a container, narrowed by refinements.
 *
 * <p>Each case runs under both policy languages: under ODRL the grant's Agreement is installed as it
 * stands, under ACP it is translated, and either way bob gets exactly the access it describes.
 */
class OdrlAccessPolicyTest {

    private static final String SITE = "https://localhost:8888";
    private static final String ROOT = SITE + "/W3Clws/";
    private static final String CONTAINER = ROOT + "notes/";
    private static final String NOTE = CONTAINER + "note.txt";
    private static final String DATA = ROOT + "list.txt";
    private static final String CSV = ROOT + "table.csv";
    private static final String ALICE = "https://alice.example/#me";
    private static final String BOB = "https://bob.example/#me";
    private static final String BOBS_CLIENT = "https://app.example/c";
    private static final String CONTEXT = "\"@context\": [\"" + LWS.CONTEXT + "\", \"" + ODRL.LWS_ODRL_CONTEXT + "\"]";

    @Nested
    class UnderAcp extends Cases {
        UnderAcp() {
            super(AccessControl.ACP);
        }

        /** ACP cannot express a logical constraint, or an operator past eq and isAnyOf: refused, not narrowed. */
        @Test
        void whatAcpCannotExpressIsRefused() {
            assertEquals(422, refused(grant(asset(DATA), "[{\"or\": [" + c("client", "eq", "\"" + BOBS_CLIENT + "\"")
                    + "]}]")).status());
            assertEquals(422, refused(grant(asset(DATA), "[" + c("client", "neq", "\"https://evil.example/\"")
                    + "]")).status());
        }
    }

    @Nested
    class UnderOdrl extends Cases {
        UnderOdrl() {
            super(AccessControl.ODRL);
        }

        /** The ODRL engine evaluates what ACP cannot: a neq constraint, a logical one. */
        @Test
        void theOdrlEngineEvaluatesEveryConstraintOfTheProfile() {
            create(grant(asset(DATA), "[" + c("client", "neq", "\"https://evil.example/\"") + "]"));
            assertTrue(bobMay(DATA));
            create(grant(asset(CSV), "[{\"or\": [" + c("client", "eq", "\"https://other.example/\"") + "]}]"));
            assertFalse(bobMay(CSV));
        }
    }

    abstract class Cases {
        private Path dir;
        private LwsStore store;
        private LwsStorageConfig cfg;
        private AccessSharing sharing;
        private final AccessControl language;

        Cases(AccessControl language) {
            this.language = language;
        }

        @BeforeEach
        void open() throws Exception {
            dir = Files.createTempDirectory("odrl-access-policy");
            Constructor<LwsStore> ctor = LwsStore.class.getDeclaredConstructor(String.class);
            ctor.setAccessible(true);
            store = ctor.newInstance((String) null);
            cfg = new LwsStorageConfig("/W3Clws", dir.resolve("content"), NamingPolicyType.UUID, SITE);
            sharing = new AccessSharing(store, cfg, null, language);

            store.write(() -> {
                ResourceRegistry reg = new ResourceRegistry(store, cfg);
                reg.seedRoot();
                reg.create(container(CONTAINER, ROOT), null);
                reg.create(data(NOTE, CONTAINER, "text/plain"), null);
                reg.create(data(DATA, ROOT, "text/plain"), null);
                reg.create(data(CSV, ROOT, "text/csv"), null);

                // Alice controls the whole storage.
                if (language == AccessControl.ODRL) {
                    OdrlPolicyStore.install(store, new Odrl.Policy(ROOT + ".acr", Set.of(ODRL.Set.getURI()),
                            ODRL.LWS_PROFILE, null, List.of(new Odrl.Rule(Odrl.Kind.PERMISSION,
                                    Set.of(OdrlProfile.READ, OdrlProfile.GRANT_USE), ALICE, null,
                                    List.of(new Odrl.Collection(ROOT, List.of())), List.of()))));
                    return;
                }
                Model acp = store.acp();
                Resource acr = acp.createResource(ROOT + ".acr");
                Resource ac = acp.createResource(ROOT + ".acr#ac");
                Resource policy = acp.createResource(ROOT + ".acr#policy");
                Resource matcher = acp.createResource(ROOT + ".acr#matcher");
                acr.addProperty(RDF.type, ACP.AccessControlResource);
                acr.addProperty(ACP.resource, acp.createResource(ROOT));
                acr.addProperty(ACP.memberAccessControl, ac);
                acr.addProperty(ACP.accessControl, ac);
                ac.addProperty(ACP.apply, policy);
                policy.addProperty(RDF.type, ACP.Policy);
                policy.addProperty(ACP.anyOf, matcher);
                policy.addProperty(ACP.allow, ACL.Control);
                policy.addProperty(ACP.allow, ACL.Read);
                matcher.addProperty(ACP.agent, acp.createResource(ALICE));
            });
        }

        @AfterEach
        void close() {
            try {
                store.raw().close();
            } catch (RuntimeException ignore) {
                // best effort
            }
            try (var walk = Files.walk(dir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            } catch (Exception ignore) {
                // a leftover temp dir is harmless
            }
        }

        private static LwsResource container(String uri, String parent) {
            return new LwsResource(uri, ResourceType.CONTAINER, List.of(), null, 0, Instant.now(),
                    "\"c0\"", null, null, parent, 0, ALICE, ALICE, null);
        }

        private static LwsResource data(String uri, String parent, String mediaType) {
            return new LwsResource(uri, ResourceType.DATA_RESOURCE, List.of(), mediaType, 5,
                    Instant.now(), "\"d0\"", "k", "txt", parent, 0, ALICE, ALICE, null);
        }

        // --- Documents -----------------------------------------------------------

        String asset(String uri) {
            return "\"" + uri + "\"";
        }

        String collection(String source, String refinements) {
            return "{\"type\": \"AssetCollection\", \"source\": \"" + source + "\""
                    + (refinements == null ? "" : ", \"refinement\": " + refinements) + "}";
        }

        String c(String left, String op, String right) {
            return "{\"leftOperand\": \"" + left + "\", \"operator\": \"" + op + "\", \"rightOperand\": " + right + "}";
        }

        /** An access grant document: one Agreement giving bob read on {@code target}. */
        String grant(String target, String constraints) {
            return "{" + CONTEXT + ", \"type\": [\"AccessGrant\"], \"storage\": \"" + ROOT + "\","
                    + "\"access\": [{\"type\": [\"Agreement\"], \"uid\": \"https://access.example/grant/1#policy\","
                    + " \"profile\": \"" + ODRL.LWS_PROFILE + "\","
                    + " \"permission\": [{\"action\": [\"read\"], \"assigner\": \"" + ALICE + "\","
                    + "  \"assignee\": \"" + BOB + "\", \"target\": " + target
                    + (constraints == null ? "" : ", \"constraint\": " + constraints) + "}]}]}";
        }

        String request(String assignee, String type) {
            return "{" + CONTEXT + ", \"type\": [\"AccessRequest\"], \"storage\": \"" + ROOT + "\","
                    + "\"access\": [{\"type\": [\"" + type + "\"], \"profile\": \"" + ODRL.LWS_PROFILE + "\","
                    + " \"permission\": [{\"action\": [\"read\", \"create\"], \"assignee\": \"" + assignee + "\","
                    + "  \"target\": {\"type\": \"AssetCollection\", \"source\": \"" + CONTAINER + "\"},"
                    + "  \"constraint\": [{\"leftOperand\": \"purpose\", \"operator\": \"eq\","
                    + "   \"rightOperand\": {\"id\": \"https://purpose.example/collaboration\"}}]}]}]}";
        }

        JsonObject json(String doc) {
            try (var r = Json.createReader(new StringReader(doc))) {
                return r.readObject();
            }
        }

        String create(String doc) {
            AgentContext alice = new AgentContext(ALICE, BOBS_CLIENT, null, List.of());
            return sharing.createGrant(alice, language.engine(store), json(doc));
        }

        Problem refused(String doc) {
            return assertThrows(Problem.class, () -> create(doc), doc);
        }

        boolean bobMay(String target) {
            AgentContext bob = new AgentContext(BOB, BOBS_CLIENT, null, List.of());
            return store.read(() -> language.engine(store).allows(bob, target, Operation.READ));
        }

        String id(String grantUri) {
            return grantUri.substring(grantUri.lastIndexOf('/') + 1);
        }

        // --- Grants --------------------------------------------------------------------

        /** "A target value that is a URI identifies a single Storage Resource ... The permission applies only to that resource." */
        @Test
        void aSingleResourceTargetGrantsThatResourceAlone() {
            create(grant(asset(DATA), null));
            assertTrue(bobMay(DATA));
            assertFalse(bobMay(CSV));

            create(grant(asset(CONTAINER), null));
            assertTrue(bobMay(CONTAINER));
            assertFalse(bobMay(NOTE), "a container target does not reach the resources within it");
        }

        /** "The asset collection of a container consists of the container itself and all Storage Resources contained ... within" it. */
        @Test
        void anAssetCollectionReachesTheContainerAndEverythingWithin() {
            create(grant(collection(CONTAINER, null), null));
            assertTrue(bobMay(CONTAINER));
            assertTrue(bobMay(NOTE));
            assertFalse(bobMay(DATA));
        }

        /** "The permission applies to every member of the collection that satisfies all of the collection's refinements." */
        @Test
        void aRefinementNarrowsTheCollection() {
            create(grant(collection(ROOT, "[" + c("format", "isAnyOf", "[\"text/csv\"]") + "]"), null));
            assertTrue(bobMay(CSV));
            assertFalse(bobMay(DATA));
            assertFalse(bobMay(ROOT), "refinements are evaluated against the container itself too");
        }

        /** "When multiple constraint objects are present, all of them MUST be satisfied." */
        @Test
        void everyConstraintMustHold() {
            create(grant(asset(DATA), "[" + c("client", "eq", "\"" + BOBS_CLIENT + "\"") + ", "
                    + c("dateTime", "lteq", "{\"@value\": \"2099-01-01T00:00:00Z\", \"type\": \"xsd:dateTime\"}") + "]"));
            assertTrue(bobMay(DATA));
            create(grant(asset(CSV), "[" + c("dateTime", "lteq", "{\"@value\": \"2001-01-01T00:00:00Z\", \"type\": \"xsd:dateTime\"}") + "]"));
            assertFalse(bobMay(CSV), "an expired grant grants nothing");
        }

        @Test
        void revokingAGrantRemovesWhatItInstalled() {
            String uri = create(grant(collection(CONTAINER, null), null));
            assertTrue(bobMay(NOTE));
            store.write(() -> sharing.remove(true, id(uri)));
            assertFalse(bobMay(NOTE));
            assertFalse(bobMay(CONTAINER));
        }

        @Test
        void onlyAnAgentWithControlOverATargetGrantsIt() {
            AgentContext bob = new AgentContext(BOB, BOBS_CLIENT, null, List.of());
            Problem p = assertThrows(Problem.class,
                    () -> sharing.createGrant(bob, language.engine(store), json(grant(asset(DATA), null))));
            assertEquals(403, p.status());
        }

        /** A grant that is not one of the profile is refused whole, before anything is installed. */
        @Test
        void aGrantOutsideTheProfileIsRefused() {
            String good = grant(asset(DATA), null);
            assertEquals(400, refused(good.replace(", \"" + ODRL.LWS_ODRL_CONTEXT + "\"", "")).status(),
                    "both contexts");
            assertEquals(400, refused(good.replace("[\"Agreement\"]", "[\"Request\"]")).status(),
                    "a grant's policy is an Agreement");
            assertEquals(400, refused(good.replace(" \"profile\": \"" + ODRL.LWS_PROFILE + "\",", "")).status(),
                    "the profile is REQUIRED");
            assertEquals(422, refused(good.replace(ODRL.LWS_PROFILE, "https://example.org/other-profile")).status());
            assertEquals(400, refused(good.replace("\"assigner\": \"" + ALICE + "\",", "")).status(),
                    "an assigner on every permission of an Agreement");
            assertEquals(422, refused(good.replace("[\"read\"]", "[\"grantUse\"]")).status());
            assertEquals(422, refused(good.replace("\"permission\":", "\"prohibition\": [], \"permission\":")).status());
            assertEquals(422, refused(grant(asset("https://elsewhere.example/x"), null)).status());
            assertEquals(422, refused(grant(collection(DATA, null), null)).status(), "a collection's source is a container");
            assertEquals(422, refused(grant(asset(DATA), null).replace("[\"read\"]", "[\"create\"]")).status(),
                    "a create target that is a single resource is a container");
            assertFalse(bobMay(DATA), "nothing was installed");
        }

        /** "it is advisable for a server to filter that grant from responses to requests made by other clients." */
        @Test
        void aGrantForOneClientIsNotShownToAnother() {
            String uri = create(grant(asset(DATA), "[" + c("client", "eq", "\"" + BOBS_CLIENT + "\"") + "]"));
            AgentContext viaHisClient = new AgentContext(BOB, BOBS_CLIENT, null, List.of());
            AgentContext viaAnother = new AgentContext(BOB, "https://other.example/app", null, List.of());
            AgentContext alice = new AgentContext(ALICE, "https://other.example/app", null, List.of());
            store.read(() -> {
                assertTrue(sharing.maySee(viaHisClient, true, id(uri), false));
                assertFalse(sharing.maySee(viaAnother, true, id(uri), false));
                assertTrue(sharing.maySee(alice, true, id(uri), false), "the grantor sees it by any client");
                assertEquals(1, sharing.visible(viaHisClient, true, false).size());
                assertEquals(0, sharing.visible(viaAnother, true, false).size());
                return null;
            });
        }

        // --- Requests ------------------------------------------------------------------

        /** The request Halcyon's own clients file (the Storage UI, the MCP lws_request_access tool) is one the service takes. */
        @Test
        void theRequestHalcyonsClientsFileIsTaken() {
            AgentContext bob = new AgentContext(BOB, BOBS_CLIENT, null, List.of());
            JsonObject doc = com.ebremer.lws.client.AccessRequests.request(ROOT, BOB, DATA, List.of("read", "modify"));
            assertTrue(sharing.createRequest(bob, doc).startsWith(cfg.accessRequestsUri() + "/"));
        }

        @Test
        void anAgentRequestsAccessForItself() {
            AgentContext bob = new AgentContext(BOB, BOBS_CLIENT, null, List.of());
            String uri = sharing.createRequest(bob, json(request(BOB, "Request")));
            assertTrue(uri.startsWith(cfg.accessRequestsUri() + "/"));
            assertTrue(sharing.createRequest(bob, json(request(OdrlProfile.PUBLIC, "Request")))
                    .startsWith(cfg.accessRequestsUri() + "/"), "or for everyone");
            assertEquals(403, assertThrows(Problem.class,
                    () -> sharing.createRequest(bob, json(request(ALICE, "Request")))).status(),
                    "not in somebody else's name");
            assertEquals(400, assertThrows(Problem.class,
                    () -> sharing.createRequest(bob, json(request(BOB, "Agreement")))).status(),
                    "a request's policy is a Request");
            assertFalse(bobMay(CONTAINER), "a request grants nothing");
        }
    }
}
