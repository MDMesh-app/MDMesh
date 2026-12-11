package com.hmdm.rest.json.agent;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The protocol version the server advertises is the highest row of proto/VERSIONING.md (compared as numbers). */
public class AgentProtocolVersionTest {

    /**
     * Documented rows whose constant bump waits for another branch's merge (say two open PRs that each add a row): the
     * test then skips them when finding the highest row. Empty unless such a wait is in progress; empty it, and set
     * AgentProtocol.VERSION to the highest row, when they merge.
     */
    private static final Set<String> AWAITING_BUMP = Collections.emptySet();

    /**
     * Versions in AWAITING_BUMP whose bump is due (the row below them is documented) but deliberately held, each with
     * why. While held the test passes and prints the due message; it can't be held without a reason, and a held
     * version that is already the protocol version fails (empty both sets then). A release clears every hold first
     * (RELEASING.md, step 2).
     */
    private static final Map<String, String> BUMP_HELD = Collections.emptyMap();

    @Test
    public void theConstantIsTheHighestDocumentedVersion() throws Exception {
        Path doc = Paths.get("..", "proto", "VERSIONING.md");
        if (!Files.exists(doc)) doc = Paths.get("proto", "VERSIONING.md");
        Matcher m = Pattern.compile("(?m)^\\|\\s*(\\d+)\\.(\\d+)\\s*\\|").matcher(new String(Files.readAllBytes(doc), StandardCharsets.UTF_8));
        List<int[]> rows = new ArrayList<>();
        while (m.find()) rows.add(new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))});
        assertTrue("rows found", rows.size() > 3);
        int[] highest = null;
        int[] highestPending = null;
        for (int[] r : rows) {
            boolean pending = AWAITING_BUMP.contains(r[0] + "." + r[1]);
            if (pending) {
                if (highestPending == null || compare(r, highestPending) > 0) highestPending = r;
            } else if (highest == null || compare(r, highest) > 0) {
                highest = r;
            }
        }
        // An exception may only wait for the row just below it: once that row is documented (a 1.9 merged before
        // a branch's 1.10), the bump is due, and so is emptying AWAITING_BUMP.
        assertTrue("every held bump awaits one", AWAITING_BUMP.containsAll(BUMP_HELD.keySet()));
        for (String pending : AWAITING_BUMP) {
            assertFalse(pending + " is the protocol version already: empty AWAITING_BUMP and BUMP_HELD",
                    pending.equals(AgentProtocol.VERSION));
            String[] p = pending.split("\\.");
            int[] below = {Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1};
            boolean due = rows.stream().anyMatch(r -> compare(r, below) == 0);
            String message = pending + " can be the protocol version now (" + below[0] + "." + below[1]
                    + " is documented): set AgentProtocol.VERSION to " + pending + " and empty AWAITING_BUMP";
            String held = BUMP_HELD.get(pending);
            if (due && held != null) {
                assertFalse("a held bump needs its reason", held.trim().isEmpty());
                System.err.println("AgentProtocolVersionTest: " + message + ". Held: " + held + ". Clear the hold "
                        + "before a release (RELEASING.md, step 2).");
            } else {
                assertFalse(message, due);
            }
        }
        assertEquals(highest[0] + "." + highest[1], AgentProtocol.VERSION);
        // Numeric, not string, order: "1.10" is above "1.9" and "1.7".
        if (highestPending != null) assertTrue(compare(highestPending, highest) > 0);
    }

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    /**
     * A release never ships with a bump held: a fragment in changes/ (changes/README.md) must still announce a held
     * version. The release PR renders the fragments into its version's section and deletes them (RELEASING.md, step
     * 2), so this fails on that PR, before anything is tagged, until the hold is cleared.
     */
    @Test
    public void aHeldBumpIsStillUnreleased() throws Exception {
        Path changes = Paths.get("..", "changes");
        if (!Files.isDirectory(changes)) changes = Paths.get("changes");
        String fragments = fragments(changes);
        for (String held : BUMP_HELD.keySet()) {
            String problem = heldBumpProblem(fragments, held);
            assertNull(problem, problem);
        }
    }

    @Test
    public void aHeldBumpNoFragmentAnnouncesIsCaught() throws Exception {
        Path dir = tmp.newFolder("changes").toPath();
        Files.write(dir.resolve("README.md"), "Protocol 1.10, in the example.\n".getBytes(StandardCharsets.UTF_8));
        // The release PR: the fragments rendered and deleted, the hold still there.
        assertNotNull(heldBumpProblem(fragments(dir), "1.10"));
        assertNotNull("no changes/", heldBumpProblem(fragments(dir.resolve("missing")), "1.10"));
        Files.write(dir.resolve("401.under-the-hood.md"), "Protocol 1.100 and protocol 11.10.\n".getBytes(StandardCharsets.UTF_8));
        assertNotNull("another version is not this one", heldBumpProblem(fragments(dir), "1.10"));
        Files.write(dir.resolve("fit.under-the-hood.md"), "Agent protocol 1.10: `fit` (additive).\n".getBytes(StandardCharsets.UTF_8));
        assertNull(heldBumpProblem(fragments(dir), "1.10"));
    }

    /** The text of the changelog fragments in {@code dir} (changes/), README.md left out; empty when there are none. */
    static String fragments(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return "";
        try (Stream<Path> files = Files.list(dir)) {
            List<Path> md = files.filter(f -> f.getFileName().toString().endsWith(".md")
                    && !f.getFileName().toString().equals("README.md")).sorted().collect(Collectors.toList());
            StringBuilder out = new StringBuilder();
            for (Path f : md) out.append(new String(Files.readAllBytes(f), StandardCharsets.UTF_8)).append('\n');
            return out.toString();
        }
    }

    /** Why a held version isn't announced by any of the {@code fragments}; null when it is. */
    static String heldBumpProblem(String fragments, String version) {
        boolean announced = Pattern.compile("(?i)\\bprotocol " + Pattern.quote(version) + "(?![0-9])").matcher(fragments).find();
        return announced ? null : "Agent protocol " + version + " is held (BUMP_HELD) but no fragment in changes/ announces "
                + "it: a release section has it, so clear the hold first (RELEASING.md, step 2: empty AWAITING_BUMP and "
                + "BUMP_HELD, set AgentProtocol.VERSION), or announce it in changes/";
    }

    private static int compare(int[] a, int[] b) {
        return a[0] != b[0] ? Integer.compare(a[0], b[0]) : Integer.compare(a[1], b[1]);
    }
}
