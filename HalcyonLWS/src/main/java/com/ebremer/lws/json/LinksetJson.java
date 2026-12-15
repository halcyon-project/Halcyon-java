package com.ebremer.lws.json;

import com.ebremer.lws.vocab.LWS;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonValue;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A resource's linkset: its links, as an RFC 9264 {@code application/linkset+json} document.
 *
 * <p>Since w3c/lws-protocol#323 (lws10-core, Metadata, 14 December 2026) the linkset resource is
 * what lets a client manage the {@code Link} headers of its primary resource: every link in it is a
 * {@code Link} header of a read of the resource, and it holds two kinds of link, told apart by
 * relation type.
 *
 * <ul>
 *   <li><strong>Server-managed</strong> ({@link #SERVER_MANAGED}). Read-only: {@code linkset} (the
 *       linkset itself), {@code describedby} (the auxiliary description resource), the storage link,
 *       and here {@code acl} and the paging relations — exactly one of each, anchored at the
 *       resource, which a client that tries to change is refused. Modifiable within limits: {@code
 *       type}, whose one LWS class (Container or DataResource) is fixed and whose other targets are
 *       the client's ({@link #clientTypes}); and {@code up}, which a move changes.</li>
 *   <li><strong>User-defined</strong>: every other relation, which a client may add and remove
 *       freely, anchored at the resource or anywhere else.</li>
 * </ul>
 *
 * <p>Shape (RFC 9264): one link context object per anchor, every one with an explicit {@code
 * anchor} (which #323 requires), the resource's first; each relation type a key whose value is an
 * array of link target objects with an {@code href}.
 *
 * <pre>{@code
 * { "linkset": [ { "anchor": "…/list.txt",
 *                  "linkset":     [ { "href": "…/list.txt.meta", "type": "application/linkset+json" } ],
 *                  "describedby": [ { "href": "…/list.txt.desc", "type": "text/turtle" } ],
 *                  "up":          [ { "href": "…/notes/" } ],
 *                  "license":     [ { "href": "https://creativecommons.org/licenses/by/4.0/" } ] },
 *                { "anchor": "…/list.txt#items",
 *                  "author":      [ { "href": "https://id.example/alice" } ] } ] }
 * }</pre>
 *
 * <p>Links are kept as anchor, relation and target; a link target object's attributes other than
 * {@code href} are not kept.
 */
public final class LinksetJson {

    private LinksetJson() {
    }

    /**
     * Relations the server owns, wherever they are anchored.
     *
     * <p>The storage relation is among them: lws10-core lists the storage link as metadata a
     * server must make discoverable, and letting a client rewrite it in the linkset would let
     * a resource claim to belong to a storage it does not. So is {@code describedby}, since
     * w3c/lws-protocol#323 a read-only link whose target is the resource's auxiliary description
     * resource; it was a client's relation before. Two of them a client may change within limits:
     * {@code type} ({@link #clientTypes}) and {@code up} (a move).
     */
    public static final List<String> SERVER_MANAGED =
            List.of("up", "linkset", "type", "acl", "first", "prev", "next", "last",
                    LWS.REL_STORAGE, "describedby");

    /** The {@code type} target attribute of the server's links to its own auxiliary resources. */
    private static final Map<String, String> TARGET_TYPES =
            Map.of("linkset", "application/linkset+json", "describedby", "text/turtle");

    /** RFC 8288 &sect;3.3 {@code reg-rel-type}, once folded to lower case. */
    private static final Pattern REG_REL_TYPE = Pattern.compile("[a-z][a-z0-9.\\-]*");

    /** The two namespaces whose classes the server alone assigns. */
    private static final String LDP_NS = "http://www.w3.org/ns/ldp#";

    /**
     * A relation type as this storage keeps it, or {@code null} if {@code rel} is none (RFC 8288
     * &sect;3.3): a registered relation type, compared case-insensitively and so folded to lower case
     * ({@code describedBy}, as lws10-core's text spells it, is {@code describedby}), or an extension
     * relation type, which is an absolute URI and kept as it is.
     */
    public static String relation(String rel) {
        if (rel == null || rel.isEmpty()) {
            return null;
        }
        if (rel.indexOf(':') >= 0) {
            return isAbsolute(rel) ? rel : null;
        }
        String folded = rel.toLowerCase(Locale.ROOT);
        return REG_REL_TYPE.matcher(folded).matches() ? folded : null;
    }

    /** The media type a {@code Link} to one of the server's own auxiliary resources names, or null. */
    public static String targetType(String rel) {
        return TARGET_TYPES.get(rel);
    }

    /**
     * Build the linkset document of a resource whose links are all anchored at it.
     *
     * @param anchor the resource being described
     * @param links  relation type -> target URIs, in insertion order
     */
    public static JsonObject build(String anchor, Map<String, List<String>> links) {
        return build(anchor, links, Map.of());
    }

    /**
     * Build a linkset document: the resource's own link context object first, then one per other
     * anchor, each naming its anchor.
     *
     * @param primary the resource being described
     * @param links   its links, relation type -> target URIs, in insertion order
     * @param others  links anchored elsewhere, anchor -> relation type -> target URIs
     */
    public static JsonObject build(String primary, Map<String, List<String>> links,
            Map<String, Map<String, List<String>>> others) {
        JsonArrayBuilder contexts = Json.createArrayBuilder().add(context(primary, links, true));
        others.forEach((anchor, rels) -> {
            if (!anchor.equals(primary) && !rels.isEmpty()) {
                contexts.add(context(anchor, rels, false));
            }
        });
        return Json.createObjectBuilder().add("linkset", contexts).build();
    }

    private static JsonObjectBuilder context(String anchor, Map<String, List<String>> links,
            boolean primary) {
        JsonObjectBuilder entry = Json.createObjectBuilder().add("anchor", anchor);
        links.forEach((rel, targets) -> {
            JsonArrayBuilder arr = Json.createArrayBuilder();
            String type = primary ? TARGET_TYPES.get(rel) : null;
            targets.forEach(href -> {
                JsonObjectBuilder target = Json.createObjectBuilder().add("href", href);
                if (type != null) {
                    target.add("type", type);
                }
                arr.add(target);
            });
            entry.add(rel, arr);
        });
        return entry;
    }

    /**
     * What a client's edit leaves of a linkset.
     *
     * @param links the user-defined links: anchor -> relation type -> targets, the resource's own
     *              anchor first, with no empty relation or anchor
     * @param types the client's targets of {@code type} (every one but the LWS class), or {@code null}
     *              when the edit leaves them as they are
     */
    public record Edit(Map<String, Map<String, List<String>>> links, List<String> types) {
    }

    /**
     * The client's targets of a {@code type} relation that keeps the resource's LWS class, or
     * {@code null} when it does not: the class must be among the targets, and every other target must
     * be an absolute IRI outside the LWS and LDP namespaces, whose classes the server alone assigns
     * (lws10-core, Metadata: {@code type} "MUST have one target which is" the class, and "MAY have
     * additional targets, managed by clients, but server implementations MAY restrict the use of other
     * target URIs").
     */
    public static List<String> clientTypes(Collection<String> targets, String lwsClass) {
        if (lwsClass == null || !targets.contains(lwsClass)) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (String t : targets) {
            if (t.equals(lwsClass)) {
                continue;
            }
            if (t.startsWith(LWS.NS) || t.startsWith(LDP_NS) || !isAbsolute(t)) {
                return null;
            }
            if (!out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * The user-defined links and the client's types of a whole linkset document: what a JSON Patch
     * (RFC 6902) leaves once it has been applied to the document a GET returns.
     *
     * <p>JSON Patch is the format lws10-core requires on a linkset (w3c/lws-protocol#255). It edits
     * the representation by pointer, so its result is the new linkset entire. That result must still
     * be an RFC 9264 linkset document: an object whose sole member is {@code linkset}, an array of
     * link context objects, each naming its {@code anchor}, each relation an array of link target
     * objects with an {@code href}. Anchors and targets may be relative, and resolve against {@code
     * base}, the linkset's own URI. A relation spread over several context objects with one anchor is
     * one relation.
     *
     * <p>The server-managed links of the resource must come out as they went in, in any order, save
     * {@code type}'s client targets: a read-only relation the patch changes, a {@code type} that loses
     * the LWS class or gains a class the server assigns, and a changed {@code up} (which a caller that
     * moves resources reads as a move) are named in {@code rejected}; so is a server-managed relation
     * anchored anywhere else, as "{@code rel} (anchored at {@code anchor})". Every other relation is a
     * user-defined link from now on, so one the patch removed is gone.
     *
     * @param document    the linkset after the patch
     * @param primary     the resource the linkset describes
     * @param base        the URI relative anchors and targets resolve against
     * @param serverLinks the server-managed links currently derived for it
     * @param rejected    receives the server-managed relations the patch changed
     * @throws IllegalArgumentException if the result is not a linkset document
     */
    public static Edit edit(JsonValue document, String primary, String base,
            Map<String, List<String>> serverLinks, List<String> rejected) {
        if (document.getValueType() != JsonValue.ValueType.OBJECT
                || document.asJsonObject().size() != 1
                || !document.asJsonObject().containsKey("linkset")
                || document.asJsonObject().get("linkset").getValueType() != JsonValue.ValueType.ARRAY) {
            throw new IllegalArgumentException("a linkset document is an object whose sole member is "
                    + "linkset, an array of link context objects (RFC 9264 section 4.2.1)");
        }
        Map<String, Map<String, LinkedHashSet<String>>> all = new LinkedHashMap<>();
        all.put(primary, new LinkedHashMap<>());
        for (JsonValue v : document.asJsonObject().getJsonArray("linkset")) {
            if (v.getValueType() != JsonValue.ValueType.OBJECT) {
                throw new IllegalArgumentException("each member of linkset is a link context object");
            }
            JsonObject entry = v.asJsonObject();
            String anchor = anchorOf(entry, base);
            var rels = all.computeIfAbsent(anchor, k -> new LinkedHashMap<>());
            for (String key : entry.keySet()) {
                if ("anchor".equals(key)) {
                    continue;
                }
                String rel = relationOrThrow(key);
                JsonValue targets = entry.get(key);
                if (targets.getValueType() != JsonValue.ValueType.ARRAY) {
                    throw new IllegalArgumentException("relation " + key + " is an array of link "
                            + "target objects (RFC 9264 section 4.2.2)");
                }
                var hrefs = rels.computeIfAbsent(rel, k -> new LinkedHashSet<>());
                for (JsonValue t : targets.asJsonArray()) {
                    String href = t.getValueType() == JsonValue.ValueType.OBJECT ? hrefOf(t) : null;
                    if (href == null) {
                        throw new IllegalArgumentException("each target of relation " + key
                                + " is an object with an href (RFC 9264 section 4.2.3)");
                    }
                    hrefs.add(resolve(base, href));
                }
            }
        }

        Map<String, LinkedHashSet<String>> own = all.get(primary);
        List<String> types = null;
        for (String rel : SERVER_MANAGED) {
            Set<String> now = own.getOrDefault(rel, new LinkedHashSet<>());
            if ("type".equals(rel) && serverLinks.containsKey(rel)) {
                types = clientTypes(now, lwsClass(serverLinks));
                if (types == null) {
                    rejected.add(rel);
                }
            } else if (!new HashSet<>(serverLinks.getOrDefault(rel, List.of())).equals(now)) {
                rejected.add(rel);
            }
        }
        rejectElsewhere(all, primary, rejected);

        Map<String, Map<String, List<String>>> links = new LinkedHashMap<>();
        all.forEach((anchor, rels) -> rels.forEach((rel, hrefs) -> {
            if (!SERVER_MANAGED.contains(rel) && !hrefs.isEmpty()) {
                links.computeIfAbsent(anchor, k -> new LinkedHashMap<>()).put(rel, List.copyOf(hrefs));
            }
        }));
        return new Edit(links, types);
    }

    /**
     * Apply an RFC 7396 JSON Merge Patch to a resource's links.
     *
     * <p>Merge Patch semantics, which is what made it a good fit here: a relation present in the
     * patch replaces that relation wholesale, and a relation whose value is <strong>null</strong>
     * removes it. So a client adds a license with {@code {"license": [{"href": "…"}]}} and drops it
     * again with {@code {"license": null}}, without a read-modify-write of the whole document.
     *
     * <p>A client may write the patch in either of two shapes:
     * <ul>
     *   <li>the <strong>relation map</strong>, {@code {"license": [{"href": "…"}]}}, keyed by
     *       relation type, for links anchored at the resource; or</li>
     *   <li>the <strong>linkset document</strong>, {@code {"linkset": [{"anchor": "…",
     *       "license": [{"href": "…"}]}]}}: the RFC 9264 form a GET returns. Each context object is
     *       merged into its anchor's links one relation at a time, exactly as the relation map is: a
     *       relation the entry leaves out is left alone, and {@code null} removes one. (A literal RFC
     *       7396 array replacement would make every such patch delete the links it did not repeat,
     *       server-managed ones included, which no client means.)</li>
     * </ul>
     *
     * <p>A server-managed relation of the resource is accepted only as an echo, one whose targets
     * equal the current ones, save {@code type}, which replaces the client's types ({@link
     * #clientTypes}): anything else lands in {@code rejected}, and so does every server-managed relation
     * a relation map names, and one anchored anywhere but the resource.
     *
     * @param patch       the parsed merge patch
     * @param primary     the resource the linkset describes
     * @param base        the URI relative anchors and targets resolve against
     * @param current     the resource's user-defined links, anchor -> relation type -> targets
     * @param serverLinks the server-managed links currently derived for it
     * @param rejected    receives the server-managed relations the patch tried to change
     * @throws IllegalArgumentException if the patch is malformed
     */
    public static Edit merge(JsonObject patch, String primary, String base,
            Map<String, Map<String, List<String>>> current, Map<String, List<String>> serverLinks,
            List<String> rejected) {
        Map<String, Map<String, List<String>>> out = new LinkedHashMap<>();
        out.put(primary, new LinkedHashMap<>());
        current.forEach((anchor, rels) -> out.computeIfAbsent(anchor, k -> new LinkedHashMap<>()).putAll(rels));
        List<String> types = null;

        if (!isDocument(patch)) {
            for (String key : patch.keySet()) {
                String rel = relationOrThrow(key);
                if ("type".equals(rel)) {
                    types = mergeTypes(patch.get(key), base, serverLinks, rejected);
                } else if (SERVER_MANAGED.contains(rel)) {
                    // Naming one at all is an attempt to set it: a relation map carries no echo.
                    addOnce(rejected, rel);
                } else {
                    apply(out.get(primary), rel, patch.get(key), base);
                }
            }
        } else {
            if (patch.size() != 1) {
                throw new IllegalArgumentException("a linkset document has no member but linkset");
            }
            for (JsonValue v : patch.getJsonArray("linkset")) {
                JsonObject entry = v.asJsonObject();
                String anchor = anchorOf(entry, base);
                for (String key : entry.keySet()) {
                    if ("anchor".equals(key)) {
                        continue;
                    }
                    String rel = relationOrThrow(key);
                    JsonValue value = entry.get(key);
                    if (anchor.equals(primary) && "type".equals(rel)) {
                        types = mergeTypes(value, base, serverLinks, rejected);
                    } else if (anchor.equals(primary) && SERVER_MANAGED.contains(rel)) {
                        if (!sameTargets(value, serverLinks.get(rel), base)) {
                            addOnce(rejected, rel);
                        }
                    } else if (SERVER_MANAGED.contains(rel)) {
                        addOnce(rejected, elsewhere(rel, anchor));
                    } else {
                        apply(out.computeIfAbsent(anchor, k -> new LinkedHashMap<>()), rel, value, base);
                    }
                }
            }
        }
        out.values().removeIf(Map::isEmpty);
        return new Edit(out, types);
    }

    /**
     * The targets a whole linkset document gives one of the resource's relations, across every link
     * context object anchored at it, in document order and without repeats; empty when the document
     * has none. Read from the result of a JSON Patch once {@link #edit} has accepted it as a linkset
     * document, which is how a move asks for its destination: the patch replaces the target of
     * {@code up} (lws10-core, Moving Resources).
     */
    public static List<String> targets(JsonValue document, String primary, String base, String rel) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (JsonValue v : document.asJsonObject().getJsonArray("linkset")) {
            JsonObject entry = v.asJsonObject();
            if (!primary.equals(anchorOf(entry, base))) {
                continue;
            }
            for (String key : entry.keySet()) {
                if (!rel.equals(relation(key)) || entry.get(key).getValueType() != JsonValue.ValueType.ARRAY) {
                    continue;
                }
                for (JsonValue t : entry.get(key).asJsonArray()) {
                    String href = hrefOf(t);
                    if (href != null) {
                        out.add(resolve(base, href));
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * The targets a merge patch sets one of the resource's relations to, or empty if it leaves the
     * relation alone.
     *
     * <p>Read in either of the shapes {@link #merge} accepts. In the relation map the relation's own
     * member decides; in the linkset document form every context object anchored at the resource
     * that names the relation contributes. {@code null} sets no targets at all, which for {@code up}
     * is a request to leave the resource in no container.
     */
    public static Optional<List<String>> mergeTargets(JsonObject patch, String primary, String base,
            String rel) {
        List<JsonValue> values = new ArrayList<>();
        if (isDocument(patch)) {
            for (JsonValue v : patch.getJsonArray("linkset")) {
                JsonObject entry = v.asJsonObject();
                if (primary.equals(anchorOf(entry, base))) {
                    entry.forEach((key, value) -> {
                        if (rel.equals(relation(key))) {
                            values.add(value);
                        }
                    });
                }
            }
        } else {
            patch.forEach((key, value) -> {
                if (rel.equals(relation(key))) {
                    values.add(value);
                }
            });
        }
        if (values.isEmpty()) {
            return Optional.empty();
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        values.forEach(value -> out.addAll(hrefs(value, base)));
        return Optional.of(List.copyOf(out));
    }

    // --- Helpers -------------------------------------------------------------

    /** The anchor of a link context object, resolved: RFC 9264 requires it be named, and #323 too. */
    private static String anchorOf(JsonObject entry, String base) {
        if (!entry.containsKey("anchor") || entry.get("anchor").getValueType() != JsonValue.ValueType.STRING) {
            throw new IllegalArgumentException("every link context object names its anchor "
                    + "(lws10-core, Metadata)");
        }
        return resolve(base, entry.getString("anchor"));
    }

    private static String relationOrThrow(String key) {
        String rel = relation(key);
        if (rel == null) {
            throw new IllegalArgumentException(key + " is not a link relation type: a registered "
                    + "relation type or an absolute URI (RFC 8288 section 3.3)");
        }
        return rel;
    }

    /** {@code ref} resolved against {@code base}, which must yield an absolute URI. */
    private static String resolve(String base, String ref) {
        try {
            URI u = new URI(ref);
            if (!u.isAbsolute() && base != null) {
                u = new URI(base).resolve(u);
            }
            if (!u.isAbsolute()) {
                throw new IllegalArgumentException(ref + " is not a URI reference this linkset can resolve");
            }
            return u.toString();
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException(ref + " is not a URI reference");
        }
    }

    private static boolean isAbsolute(String s) {
        try {
            URI u = new URI(s);
            return u.isAbsolute() && u.getRawSchemeSpecificPart() != null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /** The resource's LWS class, among the targets of the {@code type} the server derives. */
    private static String lwsClass(Map<String, List<String>> serverLinks) {
        for (String t : serverLinks.getOrDefault("type", List.of())) {
            if (t.startsWith(LWS.NS)) {
                return t;
            }
        }
        return null;
    }

    /** Merge-patch value of {@code type}: the client's types, or null (and a rejection) if it drops the class. */
    private static List<String> mergeTypes(JsonValue value, String base,
            Map<String, List<String>> serverLinks, List<String> rejected) {
        List<String> types = value == null || value.getValueType() == JsonValue.ValueType.NULL ? null
                : clientTypes(hrefs(value, base), lwsClass(serverLinks));
        if (types == null) {
            addOnce(rejected, "type");
        }
        return types;
    }

    private static void rejectElsewhere(Map<String, ? extends Map<String, ?>> all, String primary,
            List<String> rejected) {
        all.forEach((anchor, rels) -> {
            if (!anchor.equals(primary)) {
                rels.keySet().stream().filter(SERVER_MANAGED::contains)
                        .forEach(rel -> addOnce(rejected, elsewhere(rel, anchor)));
            }
        });
    }

    private static String elsewhere(String rel, String anchor) {
        return rel + " (anchored at " + anchor + ")";
    }

    private static void addOnce(List<String> list, String value) {
        if (!list.contains(value)) {
            list.add(value);
        }
    }

    /** One relation of a merge patch onto {@code rels}: a value replaces it, null or no target removes it. */
    private static void apply(Map<String, List<String>> rels, String rel, JsonValue value, String base) {
        List<String> targets = value == null ? List.of() : hrefs(value, base);
        if (targets.isEmpty()) {
            rels.remove(rel);
        } else {
            rels.put(rel, targets);
        }
    }

    /**
     * The targets a merge patch value names: an array of link target objects (or bare strings), a
     * single one, or none for null. A number or boolean is not a link target and names none.
     */
    private static List<String> hrefs(JsonValue value, String base) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        switch (value.getValueType()) {
            case ARRAY -> value.asJsonArray().forEach(v -> {
                String href = hrefOf(v);
                if (href != null) {
                    out.add(resolve(base, href));
                }
            });
            case OBJECT, STRING -> {
                String href = hrefOf(value);
                if (href != null) {
                    out.add(resolve(base, href));
                }
            }
            default -> {
                // null removes the relation; anything else names no target
            }
        }
        return List.copyOf(out);
    }

    /**
     * True if {@code patch} is a linkset document rather than a relation map: a {@code linkset}
     * member holding an array of objects that each name an {@code anchor}. A relation map trying
     * to set the server-managed {@code linkset} relation would hold link targets instead, and is
     * left to be refused as one.
     */
    private static boolean isDocument(JsonObject patch) {
        var ls = patch.get("linkset");
        if (ls == null || ls.getValueType() != JsonValue.ValueType.ARRAY || ls.asJsonArray().isEmpty()) {
            return false;
        }
        for (JsonValue v : ls.asJsonArray()) {
            if (v.getValueType() != JsonValue.ValueType.OBJECT
                    || !v.asJsonObject().containsKey("anchor")
                    || v.asJsonObject().get("anchor").getValueType() != JsonValue.ValueType.STRING) {
                return false;
            }
        }
        return true;
    }

    /** True if a patch value names exactly {@code current}'s targets, in any order. */
    private static boolean sameTargets(JsonValue value, List<String> current, String base) {
        List<String> now = current == null ? List.of() : current;
        if (value == null || value.getValueType() == JsonValue.ValueType.NULL) {
            return now.isEmpty();
        }
        return new HashSet<>(hrefs(value, base)).equals(new HashSet<>(now));
    }

    private static String hrefOf(JsonValue v) {
        return switch (v.getValueType()) {
            case STRING -> ((jakarta.json.JsonString) v).getString();
            case OBJECT -> {
                JsonObject o = v.asJsonObject();
                yield o.containsKey("href") && o.get("href").getValueType() == JsonValue.ValueType.STRING
                        ? o.getString("href") : null;
            }
            default -> null;
        };
    }
}
