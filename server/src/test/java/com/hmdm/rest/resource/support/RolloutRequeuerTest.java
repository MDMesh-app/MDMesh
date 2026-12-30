package com.hmdm.rest.resource.support;

import com.hmdm.persistence.RolloutDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.RolloutDeviceRow;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Check-in re-queue of a staged agent update (#74), against a fake DAO (Mockito 1.x cannot proxy on JDK 17). */
public class RolloutRequeuerTest {

    private static final String PKG = "com.mdmesh.agent";
    private static final long CREATED = 1_000_000L;
    private static final String CAPS = "{\"appManagement\":[\"silentInstall\"]}";

    /** A RolloutDAO answering from fields and recording which queries ran. */
    private static final class FakeRolloutDAO extends RolloutDAO {
        AgentRollout active;
        boolean canary = true;
        RolloutDeviceRow row;
        List<AgentCommand> installs = new ArrayList<>();
        final List<String> calls = new ArrayList<>();

        FakeRolloutDAO() { super(null); }

        @Override public AgentRollout findActiveByCustomer(int customerId) { calls.add("active"); return active; }
        @Override public boolean isCanary(int rolloutId, String deviceNumber) { calls.add("canary"); return canary; }
        @Override public RolloutDeviceRow findDeviceRow(String deviceNumber) { calls.add("row"); return row; }
        @Override public List<AgentCommand> listInstallsSince(String deviceNumber, long since) {
            calls.add("installs:" + deviceNumber + "@" + since);
            return installs;
        }
        @Override public boolean insertIfNotInFlight(AgentCommand cmd) {
            if (alreadyInFlight) return false;
            inserted.add(cmd);
            return true;
        }
        boolean alreadyInFlight;
        final List<AgentCommand> inserted = new ArrayList<>();
        /** The device's commands as completeOpenInstalls sees them; it applies the WHERE that RolloutInstallSqlTest pins. */
        List<AgentCommand> stored = new ArrayList<>();

        @Override public int completeOpenInstalls(int rolloutId, int customerId, String deviceNumber, String payload,
                                                  long since, long now, String detail) {
            calls.add("complete:" + deviceNumber + "@" + since);
            boolean hasTagged = stored.stream().anyMatch(c -> Integer.valueOf(rolloutId).equals(c.getRolloutId()));
            int n = 0;
            for (AgentCommand c : stored) {
                boolean owns = Integer.valueOf(rolloutId).equals(c.getRolloutId())
                        || (!hasTagged && c.getRolloutId() == null && c.getDeliveredAt() != null);
                boolean newest = stored.stream().noneMatch(o -> o.getDeviceNumber().equals(c.getDeviceNumber())
                        && "app.install".equals(o.getType()) && c.getPayload().equals(o.getPayload())
                        && java.util.Objects.equals(o.getRolloutId(), c.getRolloutId())
                        && o.getId() != null && o.getId() > c.getId());
                if (deviceNumber.equals(c.getDeviceNumber()) && "app.install".equals(c.getType())
                        && payload.equals(c.getPayload()) && owns && c.getCreatedAt() >= since
                        && ("pending".equals(c.getStatus()) || "delivered".equals(c.getStatus())
                            || ("expired".equals(c.getStatus()) && c.getDeliveredAt() != null
                                && c.getDetail() == null && newest))) {
                    c.setStatus("done");
                    c.setCompletedAt(now);
                    c.setDetail(detail);
                    n++;
                }
            }
            return n;
        }
    }

    private FakeRolloutDAO rolloutDAO;
    private RolloutRequeuer requeuer;
    private AgentRollout rollout;
    private Device device;
    private List<AgentCommand> inserted;

    @Before
    public void setUp() {
        rolloutDAO = new FakeRolloutDAO();
        requeuer = new RolloutRequeuer(rolloutDAO);
        inserted = rolloutDAO.inserted;

        rollout = new AgentRollout();
        rollout.setId(7);
        rollout.setCustomerId(1);
        rollout.setTargetVersion("0.3.3");
        rollout.setPackageName(PKG);
        rollout.setApkUrl("https://mdm.example.com/update/agent.apk?v=303");
        rollout.setStage("canary");
        rollout.setCreatedAt(CREATED);
        rolloutDAO.active = rollout;
        rolloutDAO.row = row("0.3.1", CAPS);

        device = new Device();
        device.setNumber("d1");
        device.setCustomerId(1);
    }

    private static RolloutDeviceRow row(String version, String caps) {
        RolloutDeviceRow r = new RolloutDeviceRow();
        r.setDeviceNumber("d1");
        r.setAgentVersion(version);
        r.setCapabilitiesJson(caps);
        return r;
    }

    private static AgentCommand install(String pkg, String status, long createdAt) {
        AgentCommand c = new AgentCommand();
        c.setDeviceNumber("d1");
        c.setType("app.install");
        c.setPayload("{\"url\":\"https://x/a.apk\",\"packageName\":\"" + pkg + "\"}");
        c.setStatus(status);
        c.setCreatedAt(createdAt);
        c.setDeliveredAt("pending".equals(status) ? null : createdAt + 1);
        return c;
    }

    private static AgentCommand undelivered(AgentCommand c) {
        c.setDeliveredAt(null);
        return c;
    }

    /** Newest first, as the DAO returns them. */
    private void installs(AgentCommand... newestFirst) {
        rolloutDAO.installs = Arrays.asList(newestFirst);
    }

    @Test
    public void expiredIsQueuedAgain() {
        installs(install(PKG, "expired", CREATED + 10));
        assertTrue(requeuer.requeue(device, CREATED + 100));
        assertEquals(1, inserted.size());
        assertTrue(inserted.get(0).getPayload().contains("\"packageName\":\"" + PKG + "\""));
        assertEquals("pending", inserted.get(0).getStatus());
        assertEquals(rollout.getId(), inserted.get(0).getRolloutId());
    }

    @Test
    public void neverQueuedIsQueued() {
        installs(install("org.fdroid.fdroid", "pending", CREATED + 10)); // an unrelated install does not count
        assertTrue(requeuer.requeue(device, CREATED + 100));
        assertEquals(1, inserted.size());
    }

    @Test
    public void failedIsRetriedUpToThreeAttempts() {
        installs(install(PKG, "failed", CREATED + 20), install(PKG, "failed", CREATED + 10));
        assertTrue(requeuer.requeue(device, CREATED + 100));
        assertEquals(1, inserted.size());
    }

    @Test
    public void failedThreeTimesIsNotRetried() {
        installs(install(PKG, "failed", CREATED + 30), install(PKG, "expired", CREATED + 20),
                install(PKG, "failed", CREATED + 10));
        assertFalse(requeuer.requeue(device, CREATED + 100));
        assertTrue(inserted.isEmpty());
    }

    @Test
    public void inFlightIsNotQueuedAgain() {
        installs(install(PKG, "delivered", CREATED + 20), install(PKG, "expired", CREATED + 10));
        assertFalse(requeuer.requeue(device, CREATED + 100));
        assertTrue(inserted.isEmpty());
    }

    @Test
    public void deviceOutsideTheCanaryIsSkippedDuringCanary() {
        rolloutDAO.canary = false;
        installs();
        assertFalse(requeuer.requeue(device, CREATED + 100));
        assertTrue(inserted.isEmpty());
    }

    @Test
    public void fleetStageCoversEveryDevice() {
        rollout.setStage("fleet");
        rolloutDAO.canary = false;
        installs();
        assertTrue(requeuer.requeue(device, CREATED + 100));
    }

    @Test
    public void onlyCommandsFromThisRolloutCount() {
        // The DAO is asked only for commands since the rollout was created: three failures from an earlier
        // rollout (before CREATED) never reach the decision.
        installs();
        assertTrue(requeuer.requeue(device, CREATED + 100));
        assertTrue(rolloutDAO.calls.contains("installs:d1@" + CREATED));
    }

    @Test
    public void failuresTaggedWithAnotherRolloutDoNotExhaustThisRollout() {
        // A replacement rollout created in the same millisecond ignores rows tagged with an earlier rolloutId.
        AgentCommand f1 = install(PKG, "failed", CREATED);
        AgentCommand f2 = install(PKG, "failed", CREATED);
        AgentCommand f3 = install(PKG, "failed", CREATED);
        f1.setRolloutId(6);
        f2.setRolloutId(6);
        f3.setRolloutId(6);
        installs(f1, f2, f3);
        assertTrue(requeuer.requeue(device, CREATED + 100));
        assertEquals(1, inserted.size());
        assertEquals(rollout.getId(), inserted.get(0).getRolloutId());
    }

    @Test
    public void updatedOrIneligibleDevicesSkipTheInstallQuery() {
        rolloutDAO.row = row("0.3.3", CAPS);
        assertFalse(requeuer.requeue(device, CREATED + 100));
        rolloutDAO.row = row("0.3.1", "{}");
        assertFalse(requeuer.requeue(device, CREATED + 100));
        assertFalse(rolloutDAO.calls.stream().anyMatch(c -> c.startsWith("installs:")));
        assertTrue(inserted.isEmpty());
    }

    private int nextId = 1;

    /** The rollout's own app.install (the payload it queues) with this status, created at {@code createdAt}; ids rise
     *  in the order a test makes them. */
    private AgentCommand rolloutInstall(String status, long createdAt) {
        requeuer.enqueue(rollout, "d1", createdAt);
        AgentCommand c = inserted.remove(inserted.size() - 1);
        c.setId(nextId++);
        c.setStatus(status);
        c.setDeliveredAt("pending".equals(status) ? null : createdAt + 1);
        return c;
    }

    @Test
    public void anUpdatedDeviceEndsTheRolloutsOpenInstallsAsDone() {
        // The agent replaced itself while running the install, and the old process took the result with it.
        AgentCommand delivered = rolloutInstall("delivered", CREATED + 10);
        AgentCommand pending = rolloutInstall("pending", CREATED + 20);
        AgentCommand failed = rolloutInstall("failed", CREATED + 5);
        AgentCommand earlier = rolloutInstall("delivered", CREATED - 10);   // before this rollout
        AgentCommand other = install("org.fdroid.fdroid", "delivered", CREATED + 10);
        other.setPayload(delivered.getPayload().replace(PKG, "org.fdroid.fdroid"));
        rolloutDAO.stored = Arrays.asList(delivered, pending, failed, earlier, other);
        rolloutDAO.row = row("0.3.3", CAPS);

        assertFalse(requeuer.requeue(device, CREATED + 100));

        for (AgentCommand c : Arrays.asList(delivered, pending)) {
            assertEquals("done", c.getStatus());
            assertEquals("agent reports version 0.3.3", c.getDetail());
            assertEquals(Long.valueOf(CREATED + 100), c.getCompletedAt());
        }
        assertEquals("failed", failed.getStatus());
        assertEquals("delivered", earlier.getStatus());
        assertEquals("delivered", other.getStatus());
        assertTrue(rolloutDAO.calls.contains("complete:d1@" + CREATED));
        assertFalse(rolloutDAO.calls.stream().anyMatch(c -> c.startsWith("installs:")));
        assertTrue(inserted.isEmpty());
    }

    @Test
    public void anInstallThatExpiredAfterReachingTheDeviceEndsAsDoneOnceItReportsTheTarget() {
        // Delivered, then expired by the 6 h leash before the updated agent first checked in.
        AgentCommand expired = rolloutInstall("expired", CREATED + 10);
        expired.setCompletedAt(CREATED + 50);
        rolloutDAO.stored = Collections.singletonList(expired);
        rolloutDAO.row = row("0.3.3", CAPS);

        assertFalse(requeuer.requeue(device, CREATED + 100));

        assertEquals("done", expired.getStatus());
        assertEquals("agent reports version 0.3.3", expired.getDetail());
        assertEquals(Long.valueOf(CREATED + 100), expired.getCompletedAt());
        assertTrue(inserted.isEmpty());
    }

    @Test
    public void theDetailNamesTheVersionTheDeviceReports() {
        // Updated past the target meanwhile (by a later rollout, or by hand): the detail says what it runs.
        AgentCommand delivered = rolloutInstall("delivered", CREATED + 10);
        rolloutDAO.stored = Collections.singletonList(delivered);
        rolloutDAO.row = row("0.3.4", CAPS);

        assertFalse(requeuer.requeue(device, CREATED + 100));

        assertEquals("done", delivered.getStatus());
        assertEquals("agent reports version 0.3.4", delivered.getDetail());
    }

    @Test
    public void anInstallThatExpiredBeforeReachingTheDeviceStaysExpired() {
        AgentCommand neverDelivered = undelivered(rolloutInstall("expired", CREATED + 20));
        rolloutDAO.stored = Collections.singletonList(neverDelivered);
        rolloutDAO.row = row("0.3.3", CAPS);

        assertFalse(requeuer.requeue(device, CREATED + 100));

        assertEquals("expired", neverDelivered.getStatus());
        assertEquals(null, neverDelivered.getDetail());
    }

    @Test
    public void anExpiredAttemptALaterOneReplacedStaysExpired() {
        // The first attempt's result was lost and it expired; the rollout queued a second, which updated the agent.
        AgentCommand first = rolloutInstall("expired", CREATED + 10);
        AgentCommand second = rolloutInstall("delivered", CREATED + 30);
        rolloutDAO.stored = Arrays.asList(first, second);
        rolloutDAO.row = row("0.3.3", CAPS);

        assertFalse(requeuer.requeue(device, CREATED + 100));

        assertEquals("expired", first.getStatus());
        assertEquals(null, first.getDetail());
        assertEquals("done", second.getStatus());
        assertEquals("agent reports version 0.3.3", second.getDetail());
    }

    @Test
    public void anInstallThatExpiredWithAReasonStaysExpired() {
        AgentCommand exhausted = rolloutInstall("expired", CREATED + 10);
        exhausted.setDetail("not received by the device (delivered 4 times)");
        rolloutDAO.stored = Collections.singletonList(exhausted);
        rolloutDAO.row = row("0.3.3", CAPS);

        assertFalse(requeuer.requeue(device, CREATED + 100));

        assertEquals("expired", exhausted.getStatus());
        assertEquals("not received by the device (delivered 4 times)", exhausted.getDetail());
    }

    @Test
    public void aDeviceNotYetUpdatedKeepsItsInstallOpen() {
        AgentCommand delivered = rolloutInstall("delivered", CREATED + 10);
        rolloutDAO.stored = Collections.singletonList(delivered);
        installs(delivered);

        assertFalse(requeuer.requeue(device, CREATED + 100));

        assertEquals("delivered", delivered.getStatus());
        assertFalse(rolloutDAO.calls.stream().anyMatch(c -> c.startsWith("complete:")));
        assertTrue(inserted.isEmpty());
    }

    @Test
    public void anIneligibleOrNonCanaryDeviceEndsNothing() {
        rolloutDAO.row = row("0.3.1", "{}");
        assertFalse(requeuer.requeue(device, CREATED + 100));
        rolloutDAO.row = row("0.3.3", CAPS);
        rolloutDAO.canary = false;
        assertFalse(requeuer.requeue(device, CREATED + 100));
        assertFalse(rolloutDAO.calls.stream().anyMatch(c -> c.startsWith("complete:")));
    }

    @Test
    public void noActiveRolloutCostsOneQuery() {
        rolloutDAO.active = null;
        assertFalse(requeuer.requeue(device, CREATED + 100));
        assertEquals(Collections.singletonList("active"), rolloutDAO.calls);
        assertEquals(Collections.emptyList(), inserted);
    }

    @Test
    public void deliveredExpiriesCountTowardTheCap() {
        // Installed each time, yet the device never reports the target version: stop after three.
        installs(install(PKG, "expired", CREATED + 30), install(PKG, "expired", CREATED + 20),
                install(PKG, "expired", CREATED + 10));
        assertFalse(requeuer.requeue(device, CREATED + 100));
        assertTrue(inserted.isEmpty());
    }

    @Test
    public void undeliveredExpiriesAreNotCapped() {
        // The device was offline each time: none of these was an attempt.
        installs(undelivered(install(PKG, "expired", CREATED + 30)), undelivered(install(PKG, "expired", CREATED + 20)),
                undelivered(install(PKG, "expired", CREATED + 10)), undelivered(install(PKG, "expired", CREATED + 5)));
        assertTrue(requeuer.requeue(device, CREATED + 100));
        assertEquals(1, inserted.size());
    }

    @Test
    public void aCommandQueuedConcurrentlyIsNotDuplicated() {
        // create/promote queued it between this check-in's read and its insert.
        installs();
        rolloutDAO.alreadyInFlight = true;
        assertFalse(requeuer.requeue(device, CREATED + 100));
        assertTrue(inserted.isEmpty());
    }
}
