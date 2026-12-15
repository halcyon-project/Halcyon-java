package com.ebremer.lws.store;

import com.ebremer.lws.config.LwsStorageConfig;
import com.ebremer.lws.json.LinksetJson;
import com.ebremer.lws.vocab.LWSX;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.Property;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.rdf.model.Statement;
import org.apache.jena.rdf.model.StmtIterator;

/**
 * The client's half of a resource's linkset: its user-defined links.
 *
 * <p>Stored in a named graph beside the resource, as one triple per link — anchor, relation,
 * target — so that a relation is directly queryable. That matters for the Type Search Service,
 * which may index <em>descriptive</em> relations and filter on them by name — a design that only
 * works if a relation is a predicate rather than a blob of JSON. It reads the links anchored at the
 * resource; a link a client anchored elsewhere (w3c/lws-protocol#323 lets it) says nothing of the
 * resource, and is not searched.
 *
 * <p>A registered relation name is mapped into the IANA relation registry namespace;
 * an extension relation is already a URI and is used as-is. So {@code license}
 * becomes {@code http://www.iana.org/assignments/relation/license}, and the
 * round-trip back to the wire form is exact.
 *
 * <p>Server-managed relations ({@code up}, {@code type}, {@code linkset}, {@code describedby},
 * {@code acl}, the pagination links, the storage link) never live here. They are derived from the
 * store on every response, and a client that tries to write one is told so rather than quietly
 * ignored. ({@code describedby} was a client's relation until #323, and may still be stored from
 * then: it is not read back.) The client's targets of {@code type} are the resource's declared types,
 * kept by the {@link ResourceRegistry}.
 */
public final class LinksetStore {

    private static final String IANA = "http://www.iana.org/assignments/relation/";

    private LinksetStore() {
    }

    public static String graphUri(String resourceUri) {
        return resourceUri + LwsStorageConfig.LINKSET_SUFFIX;
    }

    /** {@code license} -> the IANA registry URI; an extension relation is already one. */
    public static Property predicateFor(String rel) {
        return ResourceFactory.createProperty(rel.contains(":") ? rel : IANA + rel);
    }

    private static String relFor(String predicateUri) {
        return predicateUri.startsWith(IANA) ? predicateUri.substring(IANA.length()) : predicateUri;
    }

    /** The user-defined links anchored at the resource itself, relation -> targets. */
    public static Map<String, List<String>> read(LwsStore store, String resourceUri) {
        return new LinkedHashMap<>(readAll(store, resourceUri).getOrDefault(resourceUri, Map.of()));
    }

    /**
     * Every user-defined link of the resource's linkset, anchor -> relation -> targets: the links
     * anchored at the resource first, then the others by anchor.
     *
     * <p>Sorted, so the serialized linkset is stable between reads of an unchanged resource — a
     * client comparing two fetches should not see spurious churn. A relation the server has since
     * taken over ({@code describedby}) is skipped: the server's own link is the one that counts.
     */
    public static Map<String, Map<String, List<String>>> readAll(LwsStore store, String resourceUri) {
        Model g = store.raw().getNamedModel(graphUri(resourceUri));
        Map<String, Map<String, List<String>>> sorted = new TreeMap<>();
        for (StmtIterator it = g.listStatements(); it.hasNext();) {
            Statement st = it.next();
            if (!st.getSubject().isURIResource() || !st.getObject().isURIResource()) {
                continue;
            }
            String rel = LinksetJson.relation(relFor(st.getPredicate().getURI()));
            if (rel == null || LinksetJson.SERVER_MANAGED.contains(rel)) {
                continue;
            }
            sorted.computeIfAbsent(st.getSubject().getURI(), k -> new TreeMap<>())
                    .computeIfAbsent(rel, k -> new ArrayList<>())
                    .add(st.getObject().asResource().getURI());
        }
        Map<String, Map<String, List<String>>> out = new LinkedHashMap<>();
        Map<String, List<String>> own = sorted.remove(resourceUri);
        if (own != null) {
            out.put(resourceUri, own);
        }
        out.putAll(sorted);
        out.values().forEach(rels -> rels.values().forEach(java.util.Collections::sort));
        return out;
    }

    /**
     * Replace the user-defined links anchored at the resource itself, leaving any anchored elsewhere,
     * and bump the linkset's entity tag. Must be called inside a write transaction.
     */
    public static String replace(LwsStore store, String resourceUri,
            Map<String, List<String>> links) {
        Model g = store.raw().getNamedModel(graphUri(resourceUri));
        Resource s = ResourceFactory.createResource(resourceUri);
        g.removeAll(s, null, null);
        add(g, s, links);
        return touch(store, resourceUri);
    }

    /**
     * Replace every user-defined link of the resource's linkset, anchor -> relation -> targets, and
     * bump its entity tag. Must be called inside a write transaction.
     */
    public static String replaceAll(LwsStore store, String resourceUri,
            Map<String, Map<String, List<String>>> links) {
        Model g = store.raw().getNamedModel(graphUri(resourceUri));
        g.removeAll();
        links.forEach((anchor, rels) -> add(g, ResourceFactory.createResource(anchor), rels));
        return touch(store, resourceUri);
    }

    private static void add(Model g, Resource anchor, Map<String, List<String>> rels) {
        rels.forEach((rel, targets) -> {
            Property p = predicateFor(rel);
            targets.forEach(t -> g.add(anchor, p, ResourceFactory.createResource(t)));
        });
    }

    /**
     * Bump the linkset's entity tag without touching the links stored here: for a change to links
     * the server derives, such as the resource's declared types, which its {@code type} relation
     * shows.
     *
     * <p>The linkset is versioned independently of the resource's content: changing a
     * resource's license should not invalidate a cached copy of its bytes, and
     * replacing its bytes should not invalidate a cached copy of its metadata.
     *
     * <p>Must be called inside a write transaction.
     */
    public static String touch(LwsStore store, String resourceUri) {
        Resource s = ResourceFactory.createResource(resourceUri);
        Model sys = store.system();
        long v = 0;
        Statement st = sys.getProperty(s, LWSX.linksetVersion);
        if (st != null && st.getObject().isLiteral()) {
            try {
                v = st.getLong();
            } catch (RuntimeException ignored) {
                v = 0;
            }
        }
        v++;
        String etag = "\"l" + v + "\"";
        sys.removeAll(s, LWSX.linksetVersion, null);
        sys.removeAll(s, LWSX.linksetEtag, null);
        sys.add(s, LWSX.linksetVersion,
                ResourceFactory.createTypedLiteral(String.valueOf(v), XSDDatatype.XSDlong));
        sys.add(s, LWSX.linksetEtag, sys.createLiteral(etag));
        return etag;
    }

    /** The linkset's current entity tag, minting the initial one on first read. */
    public static String etag(LwsStore store, String resourceUri) {
        Model sys = store.system();
        Resource s = ResourceFactory.createResource(resourceUri);
        Statement st = sys.getProperty(s, LWSX.linksetEtag);
        return st == null ? "\"l0\"" : st.getString();
    }
}
