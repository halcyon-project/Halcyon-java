package com.ebremer.lws.http;

import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * RFC 8288 web links — the carrier for essentially all LWS metadata.
 *
 * <p>Containment, the linkset, the access control resource, the resource's type
 * and the storage description are all conveyed as {@code Link} headers rather than
 * in the body, which is what lets a client discover them without hardcoding URIs.
 */
public final class LinkHeader {

    // --- Relation types the protocol uses ----------------------------------

    /** The parent container. Required on every non-root resource. */
    public static final String REL_UP = "up";

    /** The resource's linkset (its metadata resource). */
    public static final String REL_LINKSET = "linkset";

    /** The resource's RDF type(s). */
    public static final String REL_TYPE = "type";

    /** The resource's ACP access control resource. */
    public static final String REL_ACL = "acl";

    /**
     * The resource's auxiliary description resource (lws10-core, Metadata, w3c/lws-protocol#323,
     * whose text spells it {@code decribedBy}; the registered relation is {@code describedby}).
     */
    public static final String REL_DESCRIBEDBY = "describedby";

    public static final String REL_FIRST = "first";
    public static final String REL_PREV = "prev";
    public static final String REL_NEXT = "next";
    public static final String REL_LAST = "last";

    private LinkHeader() {
    }

    /**
     * The budget, in bytes, for the {@code Link} header values of a resource's client-managed links:
     * its user-defined links and its declared types.
     *
     * <p>A read of a resource carries every link of its linkset as a {@code Link} header (lws10-core,
     * Metadata, since w3c/lws-protocol#323), and a response's header fields have a ceiling (Jetty's is
     * 8 KiB unless configured otherwise) past which the read fails outright. So a write that would take
     * a linkset past this budget is refused ({@code 422}) rather than accepted and then unreadable,
     * leaving room for the server's own links and every other field of the response.
     */
    public static final int CLIENT_LINKS_BUDGET = 4096;

    /** {@code <target>; rel="rel"} */
    public static String link(String target, String rel) {
        return "<" + target + ">; rel=\"" + rel + "\"";
    }

    /** {@code <target>; rel="rel"; type="mediaType"} */
    public static String link(String target, String rel, String mediaType) {
        return "<" + target + ">; rel=\"" + rel + "\"; type=\"" + mediaType + "\"";
    }

    /**
     * One link-value of a {@code Link} header: {@code <target>; rel="rel"}, with an {@code anchor}
     * parameter when the link's context is not the resource the response is about (RFC 8288 &sect;3.2;
     * one whose anchor is the resource itself MAY omit it, lws10-core says, and here does), and a
     * {@code type} when one is given. IRIs are sent in their ASCII form, since a field value is ASCII.
     *
     * @return the value, or {@code null} when the target or the anchor is not a URI reference
     */
    public static String value(String target, String rel, String anchor, String mediaType) {
        String t = ascii(target);
        String r = rel.indexOf(':') >= 0 ? ascii(rel) : rel;
        String a = anchor == null ? null : ascii(anchor);
        if (t == null || r == null || (anchor != null && a == null)) {
            return null;
        }
        StringBuilder b = new StringBuilder("<").append(t).append(">; rel=\"").append(r).append('"');
        if (a != null) {
            b.append("; anchor=\"").append(a).append('"');
        }
        if (mediaType != null) {
            b.append("; type=\"").append(mediaType).append('"');
        }
        return b.toString();
    }

    /**
     * The bytes a resource's client-managed links take as {@code Link} header values, separators
     * included: its user-defined links, anchor -> relation -> targets, and its declared types, the
     * client's targets of {@code type}. Checked against {@link #CLIENT_LINKS_BUDGET}.
     */
    public static int clientBytes(String primary, java.util.Map<String, ? extends java.util.Map<String,
            ? extends java.util.Collection<String>>> links, java.util.Collection<String> types) {
        int n = 0;
        for (var anchored : links.entrySet()) {
            String anchor = anchored.getKey().equals(primary) ? null : anchored.getKey();
            for (var rel : anchored.getValue().entrySet()) {
                for (String target : rel.getValue()) {
                    n += size(value(target, rel.getKey(), anchor, null));
                }
            }
        }
        if (types != null) {
            for (String type : types) {
                n += size(value(type, REL_TYPE, null, null));
            }
        }
        return n;
    }

    private static int size(String value) {
        return value == null ? 0 : value.length() + 2;
    }

    /** The characters a URI holds as they are; any other is percent-encoded by {@link #ascii}. */
    private static final String URI_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
            + "0123456789-._~:/?#@!$&'()*+,;=";

    private static final String HEX = "0123456789ABCDEF";

    /**
     * {@code iri} as an ASCII URI: an IRI's other characters percent-encoded as UTF-8 (RFC 3987
     * &sect;3.1), and so is any character no URI may hold. The disk mirror names a resource after its
     * file, and a file's name may hold a space or a brace; such a URI is sent as a client would request
     * it, rather than dropped or sent malformed. {@code null} if even that is no URI reference.
     */
    static String ascii(String iri) {
        try {
            return new java.net.URI(iri).toASCIIString();
        } catch (java.net.URISyntaxException e) {
            byte[] bytes = iri.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            StringBuilder b = new StringBuilder(bytes.length + 16);
            for (int i = 0; i < bytes.length; i++) {
                int c = bytes[i] & 0xff;
                boolean escape = c == '%' && i + 2 < bytes.length
                        && HEX.indexOf(Character.toUpperCase(bytes[i + 1])) >= 0
                        && HEX.indexOf(Character.toUpperCase(bytes[i + 2])) >= 0;
                if (escape || (c < 0x80 && URI_CHARS.indexOf(c) >= 0)) {
                    b.append((char) c);
                } else {
                    b.append('%').append(HEX.charAt(c >> 4)).append(HEX.charAt(c & 15));
                }
            }
            try {
                return new java.net.URI(b.toString()).toASCIIString();
            } catch (java.net.URISyntaxException again) {
                return null;
            }
        }
    }

    /**
     * A parsed inbound link. Clients may supply these on POST to seed
     * user-managed metadata, and use {@code rel="type"} to ask for a container
     * rather than a data resource.
     *
     * @param anchor the link's context, from its {@code anchor} parameter, or {@code null} when it has
     *               none, and so is about the request's target
     */
    public record Parsed(String target, String rel, String anchor) {

        public Parsed(String target, String rel) {
            this(target, rel, null);
        }
    }

    private static final Pattern LINK_VALUE = Pattern.compile(
            "<([^>]*)>\\s*((?:;[^,;]*)*)");
    private static final Pattern REL_PARAM = Pattern.compile(
            ";\\s*rel\\s*=\\s*(?:\"([^\"]*)\"|([^;,\\s]+))", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANCHOR_PARAM = Pattern.compile(
            ";\\s*anchor\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);

    /**
     * Parse every {@code Link} header on the request.
     *
     * <p>A header may carry several comma-separated link-values, and each may carry
     * several {@code rel} tokens, so this flattens to one {@link Parsed} per
     * (target, rel) pair. Malformed values are skipped rather than rejected — a
     * client's bad metadata hint should not fail an otherwise valid create.
     */
    public static List<Parsed> parse(HttpServletRequest req) {
        Enumeration<String> headers = req.getHeaders("Link");
        if (headers == null || !headers.hasMoreElements()) {
            return Collections.emptyList();
        }
        List<Parsed> out = new ArrayList<>();
        while (headers.hasMoreElements()) {
            String header = headers.nextElement();
            Matcher m = LINK_VALUE.matcher(header);
            while (m.find()) {
                String target = m.group(1).trim();
                String params = m.group(2) == null ? "" : m.group(2);
                Matcher a = ANCHOR_PARAM.matcher(params);
                String anchor = a.find() ? a.group(1).trim() : null;
                Matcher r = REL_PARAM.matcher(params);
                while (r.find()) {
                    String rel = r.group(1) != null ? r.group(1) : r.group(2);
                    // rel is a space-separated list of relation types.
                    for (String one : rel.trim().split("\\s+")) {
                        if (!one.isEmpty()) {
                            out.add(new Parsed(target, one, anchor));
                        }
                    }
                }
            }
        }
        return out;
    }

    private static final String LWS_NS = "https://www.w3.org/ns/lws#";
    private static final String LDP_NS = "http://www.w3.org/ns/ldp#";

    /**
     * The types a client declares with {@code rel="type"}: absolute IRIs outside the LWS and LDP
     * namespaces, whose classes the server alone assigns (a Container link chooses what is
     * created, it does not add a type). In order, without duplicates. A link with an {@code anchor}
     * is about something else, and declares nothing.
     */
    public static List<String> declaredTypes(List<Parsed> links) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        for (Parsed l : links) {
            if (!REL_TYPE.equalsIgnoreCase(l.rel()) || l.anchor() != null) {
                continue;
            }
            String t = l.target();
            if (t.startsWith(LWS_NS) || t.startsWith(LDP_NS)) {
                continue;
            }
            try {
                java.net.URI u = new java.net.URI(t);
                if (u.isAbsolute()) {
                    out.add(t);
                }
            } catch (java.net.URISyntaxException e) {
                // a malformed hint is skipped, like any malformed Link value
            }
        }
        return new ArrayList<>(out);
    }

    /** True if any inbound {@code Link} declares {@code rel="type"} with the given target. */
    public static boolean declaresType(List<Parsed> links, String typeUri) {
        return links.stream()
                .anyMatch(l -> REL_TYPE.equalsIgnoreCase(l.rel()) && typeUri.equals(l.target()));
    }
}
