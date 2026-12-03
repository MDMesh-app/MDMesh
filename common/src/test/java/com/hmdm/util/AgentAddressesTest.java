package com.hmdm.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.testsupport.RepoRoot;
import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * AGENT_ADDRESSES: BASE_URL's origin is always first and alone never stops the server; a listed entry that isn't an
 * address, or more than three in all, does. Origins are written as the agent writes them (the shared vectors).
 */
public class AgentAddressesTest {

    private static final String BASE = "https://mdm.example.com";

    @Test
    public void unsetIsBaseUrlsOrigin() {
        assertEquals(Collections.singletonList(BASE), AgentAddresses.parse(null, BASE + "/").list());
        assertEquals(Collections.singletonList(BASE), AgentAddresses.parse("", BASE).list());
        assertEquals(Collections.singletonList(BASE), AgentAddresses.parse(" , ", BASE).list());
    }

    @Test
    public void aBaseUrlThatIsNotAnAddressGivesNoneWithoutStoppingTheServer() {
        assertEquals(Collections.emptyList(), AgentAddresses.parse(null, "not an address").list());
        assertEquals(Collections.emptyList(), AgentAddresses.parse(null, null).list());
        assertEquals(Collections.emptyList(), AgentAddresses.parse(null, "http://[fe80::1%25eth0]:8080").list());
        assertEquals(Collections.singletonList("https://b.example"),
                AgentAddresses.parse("b.example", "ftp://mdm.example.com").list());
    }

    @Test
    public void baseUrlIsPrependedAndRepeatsAreDropped() {
        assertEquals(Arrays.asList(BASE, "https://b.example"),
                AgentAddresses.parse("https://B.example/, " + BASE + ":443", BASE).list());
        // BASE_URL moved under an older list of two: still three in all, so it starts.
        assertEquals(Arrays.asList("https://new.example", "https://a.example", "https://b.example"),
                AgentAddresses.parse("https://a.example,https://b.example", "https://new.example").list());
    }

    @Test
    public void entriesAreTrimmedAndEmptyOnesSkipped() {
        assertEquals(Arrays.asList(BASE, "https://a", "https://b"), AgentAddresses.parse(" a , b ,", BASE).list());
    }

    @Test
    public void anInvalidEntryOrMoreThanThreeStopTheServer() {
        assertFalse(refused("https://a.example, ftp://b.example", "ftp://b.example").contains("xn--"));
        assertTrue(refused("https://bücher.example", "bücher").contains("xn--"));
        refused("https://a.example,https://b.example,https://c.example", "4 addresses in all");
    }

    @Test
    public void containsIsAnExactMatch() {
        AgentAddresses addresses = AgentAddresses.parse("https://b.example:8443", BASE);
        assertTrue(addresses.contains("https://b.example:8443"));
        assertFalse(addresses.contains("https://B.example:8443"));
        assertFalse(addresses.contains(BASE + "/"));
    }

    @Test
    public void originsMatchTheSharedVectors() throws IOException {
        JsonNode vectors = new ObjectMapper().readTree(new File(RepoRoot.get(), "proto/vectors/server-addresses.json"));
        for (JsonNode c : vectors.get("origins")) {
            String expected = c.get("out").isNull() ? null : c.get("out").asText();
            assertEquals(c.get("in").asText(), expected, AgentAddresses.origin(c.get("in").asText()));
        }
        for (JsonNode c : vectors.get("agentOnly")) {
            assertNull(c.get("in").asText(), AgentAddresses.origin(c.get("in").asText()));
        }
        for (JsonNode c : vectors.get("serverRefuses")) {
            assertNull(c.asText(), AgentAddresses.origin(c.asText()));
            refused(c.asText(), c.asText().trim());
        }
        assertTrue(vectors.get("agentOnly").size() > 0 && vectors.get("serverRefuses").size() > 0);
    }

    /** The message {@code setting} is refused with; it names the setting and {@code named}. */
    private static String refused(String setting, String named) {
        try {
            AgentAddresses.parse(setting, BASE);
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("AGENT_ADDRESSES: "));
            assertTrue(e.getMessage(), e.getMessage().contains(named));
            return e.getMessage();
        }
        fail("accepted: " + setting);
        return null;
    }
}
