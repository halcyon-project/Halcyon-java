package com.ebremer.lws.store;

import com.ebremer.lws.vocab.LWSX;
import org.apache.jena.datatypes.xsd.XSDDatatype;
import org.apache.jena.rdf.model.Model;
import org.apache.jena.rdf.model.ModelFactory;
import org.apache.jena.rdf.model.Resource;
import org.apache.jena.rdf.model.ResourceFactory;
import org.apache.jena.rdf.model.Statement;

/**
 * A resource's auxiliary description resource: arbitrary RDF a client attaches to a container or
 * data resource (lws10-core, Metadata, since w3c/lws-protocol#323).
 *
 * <p>lws10-core requires every container and data resource to have one, created with it, deleted
 * only with it, and available as {@code text/turtle}. Here it is a named graph per resource, which
 * exists, empty, from the moment the resource does, so creating the resource creates it and nothing
 * has to be written for it until a client does. The resource's linkset reaches it by
 * {@code describedby}.
 *
 * <p>The graph's name is {@link #GRAPH_PREFIX} followed by the resource's URI, not the
 * description's own URI. A named graph whose name is a URI of this storage is read as that
 * resource's metadata by the query views and the type index, and the disk mirror keeps the entries an
 * earlier build adopted for files whose names now read as a description resource ({@code
 * scan.svs.desc}): a graph named for the description's URI would be the very graph such an entry
 * already owns. Under its own prefix it can collide with nothing, and the query views, which grant
 * only on a resource's own graph, never show it.
 */
public final class DescriptionStore {

    /** The prefix of every description graph's name: never a URI of a storage. */
    public static final String GRAPH_PREFIX = "urn:lws:description:";

    private DescriptionStore() {
    }

    /** The named graph holding the description of {@code resourceUri}. */
    public static String graphUri(String resourceUri) {
        return GRAPH_PREFIX + resourceUri;
    }

    /**
     * A copy of the description of {@code resourceUri}, detached from the store so it can be written
     * out after the transaction ends. Empty for a resource no client has described. Assumes a
     * transaction.
     */
    public static Model read(LwsStore store, String resourceUri) {
        Model copy = ModelFactory.createDefaultModel();
        copy.add(store.raw().getNamedModel(graphUri(resourceUri)));
        copy.setNsPrefixes(store.raw().getNamedModel(graphUri(resourceUri)).getNsPrefixMap());
        return copy;
    }

    /**
     * Replace the description of {@code resourceUri} with {@code graph} and bump its entity tag.
     * Must be called inside a write transaction.
     *
     * @return the new entity tag
     */
    public static String replace(LwsStore store, String resourceUri, Model graph) {
        Model g = store.raw().getNamedModel(graphUri(resourceUri));
        g.removeAll();
        g.add(graph);

        Model sys = store.system();
        Resource s = ResourceFactory.createResource(resourceUri);
        long v = 0;
        Statement st = sys.getProperty(s, LWSX.descriptionVersion);
        if (st != null && st.getObject().isLiteral()) {
            try {
                v = st.getLong();
            } catch (RuntimeException ignored) {
                v = 0;
            }
        }
        v++;
        String etag = "\"d" + v + "\"";
        sys.removeAll(s, LWSX.descriptionVersion, null);
        sys.removeAll(s, LWSX.descriptionEtag, null);
        sys.add(s, LWSX.descriptionVersion,
                ResourceFactory.createTypedLiteral(String.valueOf(v), XSDDatatype.XSDlong));
        sys.add(s, LWSX.descriptionEtag, sys.createLiteral(etag));
        return etag;
    }

    /** The description's current entity tag; {@code "d0"} until a client first writes it. */
    public static String etag(LwsStore store, String resourceUri) {
        Statement st = store.system().getProperty(ResourceFactory.createResource(resourceUri),
                LWSX.descriptionEtag);
        return st == null ? "\"d0\"" : st.getString();
    }
}
