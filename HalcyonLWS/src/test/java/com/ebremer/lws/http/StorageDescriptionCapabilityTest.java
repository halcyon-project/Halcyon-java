package com.ebremer.lws.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.ebremer.lws.capability.CapabilityDescriptor;
import com.ebremer.lws.config.LwsStorageConfig;
import com.ebremer.lws.config.NamingPolicyType;
import com.ebremer.lws.json.LwsJson;
import com.ebremer.lws.json.LwsRdf;
import jakarta.json.JsonArray;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.json.JsonValue;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.riot.Lang;
import org.apache.jena.riot.RDFDataMgr;
import org.apache.jena.vocabulary.DCTerms;
import org.junit.jupiter.api.Test;

/**
 * Pins how the storage description renders capability descriptors: a descriptor's {@code service}
 * and/or {@code capability} entry is advertised only when that capability is installed — a
 * capability entry is a contract, not decoration. The IIIF Image service is the archetype and is
 * used here as the example descriptor.
 */
class StorageDescriptionCapabilityTest {

    private static LwsStorageConfig cfg() {
        return new LwsStorageConfig("/W3Clws", Path.of("build/tmp/iiif-test"),
                NamingPolicyType.UUID, "https://localhost:8888");
    }

    /** An IIIF-shaped descriptor, exactly as the app-side IIIF capability contributes. */
    private static CapabilityDescriptor iiifDescriptor(LwsStorageConfig c) {
        String endpoint = c.baseUri() + "/.iiif";
        return CapabilityDescriptor.of(
                new CapabilityDescriptor.ServiceEntry("ImageService", endpoint,
                        List.of("https://iiif.io/api/image/2.0/"), null),
                new CapabilityDescriptor.CapabilityEntry("http://iiif.io/api/image", endpoint,
                        "query dialect: ?iiif={imageUri}/…"));
    }

    @Test
    void advertisesServiceAndCapabilityEntriesWhenInstalled() {
        JsonObject with = LwsJson.storageDescription(cfg(), List.of(iiifDescriptor(cfg())));

        assertTrue(hasEntry(with, "service", "type", "ImageService"),
                "an installed capability's service entry is listed");
        assertEquals(cfg().baseUri() + "/.iiif",
                entryValue(with, "service", "type", "ImageService", "serviceEndpoint"));
        assertTrue(hasEntry(with, "capability", "type", "http://iiif.io/api/image"),
                "…and its capability entry");
    }

    @Test
    void advertisesNothingExtraWhenNoCapabilityInstalled() {
        JsonObject without = LwsJson.storageDescription(cfg(), List.of());

        assertFalse(hasEntry(without, "service", "type", "ImageService"),
                "a capability entry is a contract — never advertised when absent");
        assertFalse(hasEntry(without, "capability", "type", "http://iiif.io/api/image"));
    }

    /**
     * lws10-core since w3c/lws-protocol#317 (18 December 2026): {@code conformsTo} is REQUIRED on the
     * {@code StorageRoot}, where it "MUST contain the URI https://www.w3.org/TR/lws10-core/", and each
     * additional service SHOULD name "the specifications that define it" — the notification suite by
     * the URI it gives itself, the sharing services by the access profile, as before, and one a
     * capability contributes by whatever that capability says.
     */
    @Test
    void everyServiceNamesTheSpecificationsItImplements() {
        JsonObject d = LwsJson.storageDescription(cfg(), List.of(iiifDescriptor(cfg())));

        Map<String, List<String>> conformsTo = new TreeMap<>();
        for (JsonValue v : d.getJsonArray("service")) {
            JsonObject service = v.asJsonObject();
            // "Its value MUST be a set of URIs": an array, for a set of one too.
            JsonArray uris = service.getJsonArray("conformsTo");
            conformsTo.put(service.getString("type"),
                    uris.stream().map(u -> ((JsonString) u).getString()).toList());
        }
        assertEquals(new TreeMap<>(Map.of(
                "StorageRoot", List.of("https://www.w3.org/TR/lws10-core/"),
                "TypeIndexService", List.of("https://www.w3.org/TR/lws10-index/"),
                "TypeSearchService", List.of("https://www.w3.org/TR/lws10-index/"),
                "NotificationService", List.of("https://www.w3.org/TR/lws10-notifications-webhook/"),
                "AccessRequestService", List.of("https://www.w3.org/TR/lws10-odrl-profile/"),
                "AccessGrantService", List.of("https://www.w3.org/TR/lws10-odrl-profile/"),
                "ImageService", List.of("https://iiif.io/api/image/2.0/"))), conformsTo);
        conformsTo.values().forEach(uris -> uris.forEach(u ->
                assertTrue(URI.create(u).isAbsolute(), u)));
    }

    /**
     * The vocabulary gives {@code dcterms:conformsTo} an IRI range since #317, so its values are IRIs
     * in the description's RDF, not strings.
     */
    @Test
    void conformsToIsAnIriInTheDescriptionsRdf() {
        JsonObject d = LwsJson.storageDescription(cfg(), List.of());
        Model m = ModelFactory.createDefaultModel();
        RDFDataMgr.read(m, new ByteArrayInputStream(LwsRdf.toTurtle(d)), Lang.TURTLE);

        var values = m.listObjectsOfProperty(DCTerms.conformsTo).toList();
        assertTrue(values.contains(m.createResource("https://www.w3.org/TR/lws10-core/")),
                values.toString());
        assertTrue(values.stream().allMatch(n -> n.isURIResource()), values.toString());
    }

    private static boolean hasEntry(JsonObject doc, String array, String key, String value) {
        return doc.getJsonArray(array).stream()
                .map(JsonValue::asJsonObject)
                .anyMatch(o -> value.equals(o.getString(key, null)));
    }

    private static String entryValue(JsonObject doc, String array, String key, String value,
            String field) {
        return doc.getJsonArray(array).stream()
                .map(JsonValue::asJsonObject)
                .filter(o -> value.equals(o.getString(key, null)))
                .findFirst().orElseThrow()
                .getString(field);
    }
}
