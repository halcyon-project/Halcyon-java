package com.ebremer.lws.oauth;

import com.ebremer.lws.config.LwsSettings;
import com.ebremer.lws.config.LwsStorageConfig;
import java.util.List;
import java.util.Set;

/**
 * Where this deployment's embedded LWS authorization server lives, and which storages it issues
 * tokens for.
 *
 * <p>One authorization server per Halcyon instance, not per storage. lws10-core allows either — the
 * authorization server "may be the same server as the storage server or it may be a separate
 * entity" — and one per instance is what the discovery rules make natural: RFC 8414 fixes the
 * metadata at {@code {issuer}/.well-known/lws-configuration}, so an issuer with a path would need
 * the metadata at the host root anyway. The issuer is therefore the instance's own origin, and the
 * {@code aud} of a token is the storage it was minted for, which is what keeps a token for one
 * storage from working on another in the same instance.
 *
 * <p>The paths are fixed rather than configurable. They are discovered — a client reads
 * {@code token_endpoint} and {@code jwks_uri} out of the metadata document and never constructs
 * them — so a knob here would only create a way to misconfigure something nothing hardcodes.
 */
public final class AuthorizationServerSettings {

    /** RFC 8414 + lws10-core: the metadata MUST be at this path. */
    public static final String METADATA_PATH = "/.well-known/lws-configuration";

    /** The URL tree the authorization server's own endpoints live under. */
    public static final String BASE_PATH = "/lws-as";

    public static final String TOKEN_PATH = BASE_PATH + "/token";
    public static final String JWKS_PATH = BASE_PATH + "/jwks";

    private final String origin;
    private final boolean enabled;
    private final long lifetimeSeconds;
    private final boolean acceptCredentialsDirectly;
    private final List<String> realms;

    public AuthorizationServerSettings(String origin, boolean enabled, long lifetimeSeconds,
            boolean acceptCredentialsDirectly, List<String> realms) {
        this.origin = strip(origin);
        this.enabled = enabled;
        this.lifetimeSeconds = lifetimeSeconds;
        this.acceptCredentialsDirectly = acceptCredentialsDirectly;
        this.realms = List.copyOf(realms);
    }

    /** This deployment's settings: the configured origin, flags, and every mounted storage. */
    public static AuthorizationServerSettings fromSettings() {
        LwsSettings lws = LwsSettings.get();
        List<String> realms = lws.storages().stream().map(LwsStorageConfig::realm).toList();
        return new AuthorizationServerSettings(
                com.ebremer.halcyon.server.utils.HalcyonSettings.getSettings().getProxyHostName(),
                lws.authorizationServerEnabled() && !realms.isEmpty(),
                lws.accessTokenLifetimeSeconds(),
                lws.acceptAuthenticationCredentials(),
                realms);
    }

    /**
     * Whether this instance runs an authorization server at all.
     *
     * <p>False with no storages mounted: there would be nothing to issue tokens for, and an
     * endpoint that answers every request {@code invalid_target} is worse than no endpoint.
     */
    public boolean enabled() {
        return enabled;
    }

    /**
     * The {@code iss} of every token this server issues, the issuer every storage's protected
     * resource metadata names in {@code authorization_servers} (and its legacy challenge as
     * {@code as_uri}), and the base RFC 8414 resolves {@link #METADATA_PATH} against.
     */
    public String issuer() {
        return origin;
    }

    public String metadataUri() {
        return origin + METADATA_PATH;
    }

    public String tokenEndpointUri() {
        return origin + TOKEN_PATH;
    }

    public String jwksUri() {
        return origin + JWKS_PATH;
    }

    /** How long an issued token lives. lws10-core RECOMMENDS 300 seconds or less. */
    public long accessTokenLifetimeSeconds() {
        return lifetimeSeconds;
    }

    /**
     * Whether a storage still accepts a bare authentication credential presented as a bearer token,
     * in addition to an access token from this server.
     *
     * <p>lws10-core allows it — "a server MAY support additional authorization mechanisms beyond
     * this baseline" — and it is on by default because turning it off logs out every existing
     * client of this deployment at once. Turning it off is what makes the audience-confinement
     * property of an exchanged token actually hold: while a credential is accepted directly, a
     * client can skip the exchange and so can anyone who captures the credential.
     */
    public boolean acceptCredentialsDirectly() {
        return acceptCredentialsDirectly;
    }

    /**
     * The storages this server issues tokens for, by their base URI ({@link LwsStorageConfig#realm()},
     * the {@code realm} of their legacy challenges).
     */
    public List<String> realms() {
        return realms;
    }

    /**
     * The realm URI of the resource a {@code resource} parameter identifies, or {@code null} if it
     * belongs to no realm this server issues tokens for.
     *
     * <p>lws10-oauth (since w3c/lws-protocol#325): the {@code resource} parameter "MUST be the
     * requested URI that produced the 401 (Unauthorized) response", and "the authorization server MUST
     * determine the realm URI of the identified resource". A storage's realm is its base URI, so a
     * resource belongs to it when it is the base URI or lies beneath it — the storage URI itself (what
     * the drafts before #325 sent), a container, a data resource, an auxiliary resource, a page with
     * its query. The longest such base wins, should one storage's lie beneath another's.
     *
     * <p>Refused ({@code null}, and so {@code invalid_target}): a value that is not an absolute
     * hierarchical URI, one with a fragment (RFC 8707 §2: the resource "MUST NOT include a fragment
     * component"), one whose path holds dot segments, and one that merely begins with a storage's base
     * ({@code …/W3Clws-other} is not within {@code …/W3Clws}) — the path-traversal-ish values by which a
     * client could otherwise obtain a token for one storage while naming another.
     */
    public String realmFor(String resource) {
        if (resource == null) {
            return null;
        }
        java.net.URI u;
        try {
            u = new java.net.URI(resource.trim());
        } catch (java.net.URISyntaxException e) {
            return null;
        }
        if (!u.isAbsolute() || u.isOpaque() || u.getRawAuthority() == null || u.getRawFragment() != null) {
            return null;
        }
        String path = u.getRawPath() == null ? "" : u.getRawPath();
        if (!path.equals(u.normalize().getRawPath() == null ? "" : u.normalize().getRawPath())
                || path.contains("/./") || path.contains("/../")) {
            return null;
        }
        String identified = u.getScheme().toLowerCase(java.util.Locale.ROOT) + "://"
                + u.getRawAuthority().toLowerCase(java.util.Locale.ROOT) + path;
        String best = null;
        for (String realm : realms) {
            String r = strip(realm);
            String lower = lowerOrigin(r);
            if ((identified.equals(lower) || identified.startsWith(lower + "/"))
                    && (best == null || r.length() > best.length())) {
                best = r;
            }
        }
        return best;
    }

    /** A realm with its scheme and authority in lower case, as {@link #realmFor} compares them. */
    private static String lowerOrigin(String uri) {
        int scheme = uri.indexOf("://");
        if (scheme < 0) {
            return uri;
        }
        int path = uri.indexOf('/', scheme + 3);
        return path < 0 ? uri.toLowerCase(java.util.Locale.ROOT)
                : uri.substring(0, path).toLowerCase(java.util.Locale.ROOT) + uri.substring(path);
    }

    /**
     * The {@code aud} to mint for a {@code resource} parameter, or {@code null} if it belongs to no
     * realm of this server: its realm URI, which lws10-oauth (since #325) requires {@code aud} to
     * include, and which a client checks it does against the challenge's {@code realm}.
     *
     * <p>A client of the drafts before #325 sent the storage URI the 401's {@code Link} named, with its
     * trailing slash, and was promised an {@code aud} that includes it; such a request gets that
     * spelling too, after the realm. The storage accepts either ({@link #storageUris}).
     */
    public List<String> audienceFor(String resource) {
        String realm = realmFor(resource);
        if (realm == null) {
            return null;
        }
        String asSent = resource.trim();
        return asSent.equals(realm + "/") ? List.of(realm, realm + "/") : List.of(realm);
    }

    /**
     * The URIs that identify the storage whose base URI is {@code realm}: the storage URI, which
     * carries a trailing slash ({@link LwsStorageConfig#storageRootUri()}) and is what a
     * {@code 401}'s {@code Link} names, and the base URI without it, which the earlier drafts'
     * challenge named as {@code realm}. An access token for the storage names one of them in
     * {@code aud}.
     */
    public static Set<String> storageUris(String realm) {
        String base = strip(realm);
        return Set.of(base, base + "/");
    }

    private static String strip(String uri) {
        if (uri == null) {
            return null;
        }
        String s = uri.trim();
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }
}
