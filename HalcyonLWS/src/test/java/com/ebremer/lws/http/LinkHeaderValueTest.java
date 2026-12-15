package com.ebremer.lws.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The {@code Link} header values a read of a resource carries for every link of its linkset
 * (lws10-core, Metadata, w3c/lws-protocol#323), and the budget they are kept within.
 */
class LinkHeaderValueTest {

    private static final String R = "https://storage.example/alice/notes/list.txt";

    @Test
    void aLinkAnchoredAtTheResourceOmitsTheAnchorAndOneAnchoredElsewhereNamesIt() {
        assertEquals("<" + R + ".meta>; rel=\"linkset\"; type=\"application/linkset+json\"",
                LinkHeader.value(R + ".meta", "linkset", null, "application/linkset+json"));
        assertEquals("<https://id.example/alice>; rel=\"author\"; anchor=\"" + R + "#milk\"",
                LinkHeader.value("https://id.example/alice", "author", R + "#milk", null));
        assertEquals("<https://example.org/x>; rel=\"https://example.org/rels/reviewer\"",
                LinkHeader.value("https://example.org/x", "https://example.org/rels/reviewer", null, null));
    }

    /** The disk mirror names a resource after its file, whose name may hold what a URI may not. */
    @Test
    void whatAUriMayNotHoldIsPercentEncodedNotDropped() {
        assertEquals("https://storage.example/alice/my%20scan%7B1%7D.svs.meta",
                LinkHeader.ascii("https://storage.example/alice/my scan{1}.svs.meta"));
        assertEquals("https://storage.example/alice/r%C3%A9sum%C3%A9.txt",
                LinkHeader.ascii("https://storage.example/alice/résumé.txt"));
        assertEquals("https://storage.example/alice/50%25%20off.txt",
                LinkHeader.ascii("https://storage.example/alice/50% off.txt"));
        assertEquals("https://storage.example/alice/a%2Fb.txt",
                LinkHeader.ascii("https://storage.example/alice/a%2Fb.txt"), "an escape stays one");
        assertTrue(LinkHeader.value("https://storage.example/alice/my scan.svs", "up", null, null)
                .startsWith("<https://storage.example/alice/my%20scan.svs>"));
        assertNull(LinkHeader.ascii("://no scheme"), "no URI reference at all");
    }

    @Test
    void theBudgetCountsTheClientsLinksAndTypesAsTheyAreSent() {
        String one = LinkHeader.value("https://example.org/l", "license", null, null);
        String elsewhere = LinkHeader.value("https://id.example/a", "author", R + "#x", null);
        String type = LinkHeader.value("https://schema.org/Person", "type", null, null);
        assertEquals(one.length() + 2 + elsewhere.length() + 2 + type.length() + 2,
                LinkHeader.clientBytes(R, Map.of(R, Map.of("license", List.of("https://example.org/l")),
                        R + "#x", Map.of("author", List.of("https://id.example/a"))),
                        List.of("https://schema.org/Person")));
        assertEquals(0, LinkHeader.clientBytes(R, Map.of(), null));
    }
}
