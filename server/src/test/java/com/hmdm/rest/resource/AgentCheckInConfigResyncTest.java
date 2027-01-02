package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.extension.DesiredConfigContributor;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.RolloutDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceState;
import com.hmdm.persistence.domain.ManagedAppPermission;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.agent.AgentCapabilities;
import com.hmdm.rest.json.agent.AgentCheckInRequest;
import com.hmdm.rest.json.agent.AgentCheckInResponse;
import com.hmdm.rest.json.agent.AgentCommandResult;
import com.hmdm.rest.json.agent.AgentDeviceState;
import com.hmdm.rest.resource.support.ApkHashResolver;
import com.hmdm.rest.resource.support.AppReconciler;
import com.hmdm.rest.resource.support.ConfigAppInstaller;
import com.hmdm.rest.resource.support.ConfigReconciler;
import com.hmdm.rest.resource.support.InstallHashes;
import com.hmdm.rest.resource.support.KioskLockoutAlert;
import com.hmdm.rest.resource.support.RolloutRequeuer;
import com.hmdm.testsupport.Fakes;
import com.hmdm.util.ConfigReconcileDecision;
import com.hmdm.util.CryptoUtil;
import com.hmdm.util.DesiredConfigBuilder;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

/**
 * The real check-in path ({@link AgentResource#checkin} -> {@link ConfigReconciler}) over fake DAOs that keep the
 * SQL semantics that matter here: the device_state upsert COALESCEs a missing applied revision and never touches
 * configAgentVersion. Covers the agent-update resync: a new agent version gets config.apply exactly once, so the
 * per-key results (e.g. an old agent's {@code policies.safeBoot = unsupported}) refresh.
 */
public class AgentCheckInConfigResyncTest {

    private static final List<DesiredConfigContributor> NO_CONTRIBUTORS = Collections.emptyList();
    private static final String NUMBER = "d1";
    private static final String SECRET = "sek";
    private static final String CAPS = "{\"device\":[\"configApply\"],\"policy\":[\"safeBoot\"],\"appManagement\":[\"runtimePermissions\"]}";

    private static final class FakeUnsecureDAO extends UnsecureDAO {
        Device device;
        Configuration configuration;
        List<Application> apps = new ArrayList<>();

        FakeUnsecureDAO() {
            super(null, null, null, null, null, null, null, null, null, null, null, null, null, null, "/tmp", 0, "x");
        }

        @Override public Device getDeviceByNumber(String number) { return NUMBER.equals(number) ? device : null; }
        /** Set to make reading the configuration fail like a lost database connection. */
        boolean configurationReadFails;
        int configurationReads;
        @Override public Configuration getConfigurationById(Integer id) {
            configurationReads++;
            if (configurationReadFails) throw new org.apache.ibatis.exceptions.PersistenceException("connection lost");
            return configuration;
        }
        /** Runs once before the next app read: a save committing between the reads of one document. */
        Runnable beforeAppsRead;
        /** A save that commits during {@link #inOneSnapshot}: its reads don't see it, later ones do. */
        private Runnable committedDuringSnapshot;
        private boolean inSnapshot;

        @Override public <T> T inOneSnapshot(java.util.function.Supplier<T> reads) {
            inSnapshot = true;
            try {
                return reads.get();
            } finally {
                inSnapshot = false;
                Runnable r = committedDuringSnapshot;
                committedDuringSnapshot = null;
                if (r != null) r.run();
            }
        }

        @Override public List<Application> getPlainConfigurationAppsOptimized(Integer configurationId) {
            Runnable r = beforeAppsRead;
            beforeAppsRead = null;
            if (r != null && inSnapshot) committedDuringSnapshot = r;
            else if (r != null) r.run();
            return apps;
        }
        @Override public List<ManagedAppPermission> getManagedAppPermissions(Integer configurationId) {
            return Collections.emptyList();
        }
        @Override public List<Application> getPlainConfigurationApplications(Integer customerId, Integer id) {
            return apps;
        }
        @Override public List<Integer> getConfigurationInstallVersionIds(Integer id) {
            List<Integer> ids = new ArrayList<>();
            for (Application a : apps) if (a.getUsedVersionId() != null) ids.add(a.getUsedVersionId());
            return ids;
        }
        @Override public com.hmdm.persistence.domain.ApplicationVersion findApplicationVersionById(Integer id) {
            return null;
        }
    }

    /** In-memory agentCommand + device_state with the production upsert/claim semantics. */
    private static final class FakeCommandDAO extends AgentCommandDAO {
        final List<AgentCommand> commands = new ArrayList<>();
        DeviceState state;
        String caps;

        /** device_state {kioskGeneration, kioskReturnGeneration (-1 = NULL)}, moved by the production DAO methods. */
        final long[] kiosk;
        /** agentCommand.deliveredKioskGeneration by command id, stamped by the generation advance. */
        final java.util.Map<Integer, Long> delivered;

        FakeCommandDAO() { this(new long[]{0L, -1L}, new java.util.HashMap<>()); }

        private FakeCommandDAO(long[] kiosk, java.util.Map<Integer, Long> delivered) {
            super(insertOnlyCommandMapper(), presentDevices(), kioskStateMapper(kiosk, delivered),
                    eventsDiscardedMapper());
            this.kiosk = kiosk;
            this.delivered = delivered;
        }

        /** The row is stored by {@link #insert}; the production insert runs on top for what it does besides. */
        private static com.hmdm.persistence.mapper.AgentCommandMapper insertOnlyCommandMapper() {
            return (com.hmdm.persistence.mapper.AgentCommandMapper) java.lang.reflect.Proxy.newProxyInstance(
                    com.hmdm.persistence.mapper.AgentCommandMapper.class.getClassLoader(),
                    new Class[]{com.hmdm.persistence.mapper.AgentCommandMapper.class}, (p, m, a) -> {
                        if (!"insert".equals(m.getName())) {
                            throw new AssertionError("unexpected AgentCommandMapper." + m.getName());
                        }
                        return null;
                    });
        }

        /** The device exists: the kiosk-generation and enqueue steps lock its row first. */
        private static com.hmdm.persistence.mapper.AgentDeviceMapper presentDevices() {
            return (com.hmdm.persistence.mapper.AgentDeviceMapper) java.lang.reflect.Proxy.newProxyInstance(
                    com.hmdm.persistence.mapper.AgentDeviceMapper.class.getClassLoader(),
                    new Class[]{com.hmdm.persistence.mapper.AgentDeviceMapper.class}, (p, m, a) -> {
                        if ("lockDeviceKeyShare".equals(m.getName()) || "lockDeviceShare".equals(m.getName())) return 1;
                        if ("getScheduleRevokedAt".equals(m.getName()) || "getCapabilitiesUpdatedAt".equals(m.getName())) {
                            return null;
                        }
                        throw new AssertionError("unexpected AgentDeviceMapper." + m.getName());
                    });
        }

        /** Event rows go nowhere; the production event batch runs on top, for its kiosk-return statement. */
        private static com.hmdm.persistence.mapper.DeviceEventMapper eventsDiscardedMapper() {
            return (com.hmdm.persistence.mapper.DeviceEventMapper) java.lang.reflect.Proxy.newProxyInstance(
                    com.hmdm.persistence.mapper.DeviceEventMapper.class.getClassLoader(),
                    new Class[]{com.hmdm.persistence.mapper.DeviceEventMapper.class}, (p, m, a) -> {
                        if (!"insertAll".equals(m.getName()) && !"insert".equals(m.getName())) {
                            throw new AssertionError("unexpected DeviceEventMapper." + m.getName());
                        }
                        return null;
                    });
        }

        /** The two kiosk-generation statements with their SQL semantics; the other state calls are overridden. */
        private static com.hmdm.persistence.mapper.DeviceStateMapper kioskStateMapper(final long[] kiosk,
                final java.util.Map<Integer, Long> delivered) {
            return (com.hmdm.persistence.mapper.DeviceStateMapper) java.lang.reflect.Proxy.newProxyInstance(
                    com.hmdm.persistence.mapper.DeviceStateMapper.class.getClassLoader(),
                    new Class[]{com.hmdm.persistence.mapper.DeviceStateMapper.class}, (p, m, a) -> {
                        if ("advanceKioskGeneration".equals(m.getName())) {
                            kiosk[0]++;          // kioskGeneration + 1
                            kiosk[1] = -1L;      // kioskReturnGeneration = NULL
                            delivered.put((Integer) a[2], kiosk[0]); // the command's deliveredKioskGeneration
                        } else if ("recordKioskReturn".equals(m.getName())) {
                            kiosk[1] = kiosk[0]; // kioskReturnGeneration = kioskGeneration
                        } else {
                            throw new AssertionError("unexpected DeviceStateMapper." + m.getName());
                        }
                        return null;
                    });
        }

        @Override public String getDeviceSecretHash(String n) { return CryptoUtil.getSHA256String(SECRET); }
        @Override public void touchLastUpdate(String n) { }
        @Override public void updateHardwareId(String n, String h) { }
        @Override public void updateDeviceCapabilities(String n, String json) { caps = json; }
        @Override public String getDeviceCapabilities(String n) { return caps; }
        @Override public void updateAndroidVersion(String n, String v) { }
        @Override public void insertEvent(String n, String type, Long ts, String detail) { }
        @Override public void expireStale(String n, long pendingTtl, long deliveredTtl, java.util.Set<String> t) { }
        @Override public void expireStale(String n, long pendingTtl, long deliveredTtl, java.util.Set<String> t, long now) { }
        @Override public int extendPendingForScheduleActivation(String n, long now) { return 0; }
        @Override public CheckInSnapshotResult applyCheckInSnapshot(String n, String capsJson, DeviceState row,
                long receivedAt, boolean quietValidCandidate, boolean quietInSecZero,
                Long quietFromCandidate, Long quietUntilCandidate, long pendingTtlMs, long deliveredTtlMs,
                Runnable beforeActivationExtension) {
            if (capsJson != null) updateDeviceCapabilities(n, capsJson);
            java.util.Set<String> tokens = com.hmdm.util.AgentCapabilityTokens.flatten(capsJson != null ? capsJson : caps);
            boolean capable = com.hmdm.util.AgentCapabilityTokens.isAllowed(
                    DesiredConfigBuilder.CONNECTIVITY_SCHEDULE_CAPABILITY, tokens);
            boolean quietAccepted = row != null && capable && quietValidCandidate;
            if (row != null) {
                row.setQuietFrom(quietAccepted ? quietFromCandidate : null);
                row.setQuietUntil(quietAccepted ? quietUntilCandidate : null);
                upsertState(row);
            }
            return new CheckInSnapshotResult(tokens, capable, true, false, quietAccepted && quietInSecZero, false, quietAccepted);
        }
        @Override public AgentCommand claimFreshConfigApply(Device fallbackDevice, AgentCommand candidate, long deliveredAt,
                java.util.function.BiFunction<Device, AgentCommand, FreshConfigDecision> validator) {
            Runnable hook = beforeClaim;
            beforeClaim = null;
            if (hook != null) hook.run();
            AgentCommand live = commands.get(candidate.getId() - 1);
            if (!"pending".equals(live.getStatus())) return null;
            FreshConfigDecision decision = validator.apply(fallbackDevice, copy(live));
            if (decision == null || decision.action == FreshConfigDecision.Action.HOLD) return null;
            if (decision.action == FreshConfigDecision.Action.RETIRE) {
                retirePending(fallbackDevice.getNumber(), live.getId(), deliveredAt, decision.retireDetail);
                return null;
            }
            return claimConfigApplyForDelivery(live, decision.payload, decision.agentVersion, deliveredAt);
        }
        @Override public AgentCommand claimManagedInstall(Device fallbackDevice, AgentCommand candidate, long deliveredAt,
                String staleDetail, java.util.function.BiFunction<Device, AgentCommand, ManagedInstallDeliveryDecision> validator) {
            AgentCommand live = commands.get(candidate.getId() - 1);
            if (!"pending".equals(live.getStatus())) return null;
            ManagedInstallDeliveryDecision decision = validator.apply(fallbackDevice, copy(live));
            if (decision == null || decision.action == ManagedInstallDeliveryDecision.Action.HOLD) return null;
            if (decision.action == ManagedInstallDeliveryDecision.Action.RETIRE) {
                retirePending(fallbackDevice.getNumber(), live.getId(), deliveredAt, staleDetail);
                return null;
            }
            if (decision.action == ManagedInstallDeliveryDecision.Action.REPLACE_AND_CLAIM) {
                retirePending(fallbackDevice.getNumber(), live.getId(), deliveredAt, staleDetail);
                insert(decision.replacement);
                return "pending".equals(decision.replacement.getStatus())
                        ? claimForDelivery(decision.replacement.getId(), deliveredAt) : null;
            }
            return claimForDelivery(live.getId(), deliveredAt);
        }

        @Override public void upsertState(DeviceState row) {
            if (state != null) {
                // COALESCE(EXCLUDED.appliedConfigRevision, device_state.appliedConfigRevision); configAgentVersion kept.
                if (row.getAppliedConfigRevision() == null) row.setAppliedConfigRevision(state.getAppliedConfigRevision());
                row.setConfigAgentVersion(state.getConfigAgentVersion());
            }
            state = row;
        }
        @Override public DeviceState getState(String n) { return state; }
        @Override public void updateConfigAgentVersion(String n, String version) {
            if (state != null) state.setConfigAgentVersion(version);
        }
        @Override public void recordDone(String n, Integer id) {
            // SET configAgentVersion = COALESCE(<the command's agentVersion>, agentVersion)
            // WHERE that IS NOT NULL AND <id is a config.apply>
            AgentCommand c = commands.get(id - 1);
            String version = c.getAgentVersion() != null ? c.getAgentVersion()
                    : state == null ? null : state.getAgentVersion();
            if (state != null && version != null && DesiredConfigBuilder.COMMAND_TYPE.equals(c.getType())) {
                state.setConfigAgentVersion(version);
            }
            // SET kioskReturnGeneration = kioskGeneration WHERE c.configured AND c.status = 'done'
            // AND kioskGeneration = c.deliveredKioskGeneration
            if (c.isConfigured() && "done".equals(c.getStatus()) && Long.valueOf(kiosk[0]).equals(delivered.get(id))) {
                kiosk[1] = kiosk[0];
            }
        }
        final List<String> wipes = new ArrayList<>();
        @Override public void markWiped(String n, long at) { wipes.add(n); }

        final List<com.hmdm.persistence.domain.DeviceLocation> locations = new ArrayList<>();
        @Override public void recordLocation(com.hmdm.persistence.domain.DeviceLocation l) { locations.add(l); }

        /** Set to make the next insert fail like the one-open-config.apply unique index does. */
        boolean nextInsertIsDuplicate;
        @Override public void insert(AgentCommand c) {
            if (nextInsertIsDuplicate) {
                nextInsertIsDuplicate = false;
                throw new org.apache.ibatis.exceptions.PersistenceException(new java.sql.SQLException(
                        "duplicate key value violates unique constraint \"agentcommand_one_open_config_apply\"", "23505"));
            }
            c.setId(commands.size() + 1);
            commands.add(c);
            super.insert(c);
        }
        /** Rows as a SELECT reads them: copies, so a later change to the stored row doesn't show in them. */
        @Override public List<AgentCommand> listPending(String n) {
            List<AgentCommand> out = new ArrayList<>();
            for (AgentCommand c : commands) if ("pending".equals(c.getStatus())) out.add(copy(c));
            return out;
        }
        private static AgentCommand copy(AgentCommand c) {
            AgentCommand k = new AgentCommand();
            k.setId(c.getId());
            k.setDeviceNumber(c.getDeviceNumber());
            k.setType(c.getType());
            k.setPayload(c.getPayload());
            k.setRequiresCapability(c.getRequiresCapability());
            k.setStatus(c.getStatus());
            k.setCreatedAt(c.getCreatedAt());
            k.setDeliveredAt(c.getDeliveredAt());
            k.setCompletedAt(c.getCompletedAt());
            k.setDetail(c.getDetail());
            k.setAgentVersion(c.getAgentVersion());
            k.setConfigured(c.isConfigured());
            return k;
        }
        /** Runs once, just before the next claim: what another request does between a check-in's read and claim. */
        Runnable beforeClaim;
        @Override public AgentCommand claimForDelivery(Integer id, Long at) {
            Runnable hook = beforeClaim;
            beforeClaim = null;
            if (hook != null) hook.run();
            AgentCommand c = commands.get(id - 1);
            if (!"pending".equals(c.getStatus())) return null;
            c.setStatus("delivered");
            c.setDeliveredAt(at);
            return copy(c);
        }
        @Override public AgentCommand claimConfigApplyForDelivery(AgentCommand command, String payload,
                                                                  String agentVersion, Long at) {
            Runnable hook = beforeClaim;
            beforeClaim = null;
            if (hook != null) hook.run();
            AgentCommand c = commands.get(command.getId() - 1);
            if (!"pending".equals(c.getStatus())) return null;
            c.setStatus("delivered");
            c.setDeliveredAt(at);
            c.setPayload(payload);
            c.setAgentVersion(agentVersion);
            kiosk[0]++;
            kiosk[1] = -1L;
            delivered.put(c.getId(), kiosk[0]);
            return copy(c);
        }
        @Override public boolean retirePending(String n, Integer id, Long completedAt, String detail) {
            AgentCommand c = commands.get(id - 1);
            if (!"pending".equals(c.getStatus())) return false;
            c.setStatus("expired");
            c.setCompletedAt(completedAt);
            c.setDetail(detail);
            return true;
        }
        @Override public int retirePendingOfType(String n, String type, Long completedAt, String detail) {
            int count = 0;
            for (AgentCommand c : commands) {
                if (type.equals(c.getType()) && "pending".equals(c.getStatus())) {
                    c.setStatus("expired");
                    c.setCompletedAt(completedAt);
                    c.setDetail(detail);
                    count++;
                }
            }
            return count;
        }
        @Override public AgentCommand findByDeviceAndId(String n, Integer id) {
            return id < 1 || id > commands.size() ? null : copy(commands.get(id - 1));
        }
        @Override public void markResultWithTime(String n, Integer id, String status, String detail, Long at) {
            AgentCommand c = commands.get(id - 1);
            // status NOT IN ('done','failed','unsupported'): a device result overwrites only an open or expired row
            if ("done".equals(c.getStatus()) || "failed".equals(c.getStatus()) || "unsupported".equals(c.getStatus())) {
                return;
            }
            c.setStatus(status);
            c.setDetail(detail);
            c.setCompletedAt(at);
        }
        @Override public boolean failPending(String n, Integer id, String reason, Long at) {
            AgentCommand c = commands.get(id - 1);
            if (!"pending".equals(c.getStatus())) return false;
            c.setStatus("failed");
            c.setDetail(reason);
            c.setCompletedAt(at);
            return true;
        }
        @Override public int abandonDelivered(String n, String type, long deliveredBefore, long now, String detail) {
            int ended = 0;
            for (AgentCommand c : commands) {
                if (type.equals(c.getType()) && "delivered".equals(c.getStatus()) && c.getDeliveredAt() != null
                        && c.getDeliveredAt() < deliveredBefore) {
                    c.setStatus("expired");
                    c.setDetail(detail);
                    c.setCompletedAt(now);
                    ended++;
                }
            }
            return ended;
        }
        @Override public List<AgentCommand> listLatestOfType(String n, String type, int limit) {
            List<AgentCommand> out = new ArrayList<>();
            for (int i = commands.size() - 1; i >= 0 && out.size() < limit; i--) {
                if (type.equals(commands.get(i).getType())) out.add(commands.get(i));
            }
            return out;
        }
        @Override public boolean refreshPending(String n, String type, String payload) {
            boolean changed = false;
            for (AgentCommand c : commands) {
                if (type.equals(c.getType()) && "pending".equals(c.getStatus()) && !payload.equals(c.getPayload())) {
                    c.setPayload(payload);
                    changed = true;
                }
            }
            return changed;
        }
        @Override public boolean refreshPendingConfig(String n, String payload, String agentVersion) {
            boolean changed = false;
            for (AgentCommand c : commands) {
                if (DesiredConfigBuilder.COMMAND_TYPE.equals(c.getType()) && "pending".equals(c.getStatus())
                        && (!java.util.Objects.equals(payload, c.getPayload())
                            || !java.util.Objects.equals(agentVersion, c.getAgentVersion()))) {
                    c.setPayload(payload);
                    c.setAgentVersion(agentVersion);
                    changed = true;
                }
            }
            return changed;
        }
        @Override public boolean hasOpenOfType(String n, String type) {
            for (AgentCommand c : commands) {
                if (type.equals(c.getType()) && ("pending".equals(c.getStatus()) || "delivered".equals(c.getStatus()))) {
                    return true;
                }
            }
            return false;
        }
        @Override public AgentCommand findLatestOfType(String n, String type) {
            AgentCommand latest = null;
            for (AgentCommand c : commands) if (type.equals(c.getType())) latest = c;
            return latest;
        }
        @Override public List<AgentCommand> listLatestAppCommands(String n, int limit) {
            List<AgentCommand> out = new ArrayList<>(commands);
            Collections.reverse(out);
            return out;
        }
        @Override public void updateAppsRevision(String n, String revision) {
            if (state != null) state.setAppsRevision(revision);
        }
    }

    private FakeCommandDAO commandDAO;
    private FakeUnsecureDAO unsecureDAO;
    private ConfigReconciler reconciler;
    private AgentResource resource;
    private String revision;
    /** Results the "agent" sends on its next check-in. */
    private final List<AgentCommandResult> outbox = new ArrayList<>();
    /** The capabilities the "agent" advertises. */
    private String agentCaps = CAPS;
    /** Whether the "agent" checks in outside its connectivity schedule's window (a safety contact, say). */
    private boolean quietHours;

    @Before
    public void setUp() {
        unsecureDAO = new FakeUnsecureDAO();
        Device device = new Device();
        device.setNumber(NUMBER);
        device.setCustomerId(1);
        device.setConfigurationId(3);
        unsecureDAO.device = device;
        Configuration cfg = new Configuration();
        cfg.setId(3);
        cfg.setDisableSafeBoot(true);
        cfg.setManagedAppPermissions(Collections.<ManagedAppPermission>emptyList());
        unsecureDAO.configuration = cfg;
        revision = DesiredConfigBuilder.build(cfg, Collections.<Application>emptyList(), NO_CONTRIBUTORS).getRevision();

        commandDAO = new FakeCommandDAO();
        reconciler = new ConfigReconciler(unsecureDAO, commandDAO, Fakes.noExtensionPoints());
        resource = checkInResource(new AppReconciler(null, null, null, null), new InstallHashes(null, unsecureDAO));
    }

    /** The check-in path over these fakes, with the real {@link #reconciler}. */
    private AgentResource checkInResource(AppReconciler apps, InstallHashes hashes) {
        RolloutRequeuer noRollout = new RolloutRequeuer(null) {
            @Override public boolean requeue(Device d, long now) { return false; }
        };
        return new AgentResource(unsecureDAO, null, commandDAO, reconciler, apps, noRollout, hashes,
                new KioskLockoutAlert(null, null, null), null);
    }

    /** One agent check-in; the agent acks every command it receives as done on the following check-in. */
    private List<com.hmdm.rest.json.agent.AgentCommand> checkIn(String agentVersion, String appliedRevision) throws Exception {
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(NUMBER);
        req.setCapabilities(new AgentCapabilities(new ObjectMapper().readTree(agentCaps)));
        AgentDeviceState s = new AgentDeviceState();
        s.setAgentVersion(agentVersion);
        s.setAppliedConfigRevision(appliedRevision);
        if (quietHours) {
            s.setQuietInSec(0L);
            s.setQuietForSec(3_600L);
        }
        req.setState(s);
        req.setResults(new ArrayList<>(outbox));
        outbox.clear();

        Response r = resource.checkin("Bearer " + SECRET, null, req);
        assertEquals(Response.ResponseStatus.OK, r.getStatus());
        List<com.hmdm.rest.json.agent.AgentCommand> got = ((AgentCheckInResponse) r.getData()).getCommands();
        for (com.hmdm.rest.json.agent.AgentCommand c : got) {
            AgentCommandResult done = new AgentCommandResult();
            done.setCommandId(c.getCommandId());
            done.setStatus("done");
            outbox.add(done);
        }
        return got;
    }

    private void queueInstall(String packageName) {
        AgentCommand c = new AgentCommand();
        c.setDeviceNumber(NUMBER);
        c.setType("app.install");
        c.setPayload("{\"url\":\"https://mdm.example.com/files/a.apk\",\"packageName\":\"" + packageName
                + "\",\"sha256\":\"" + String.join("", Collections.nCopies(32, "ab")) + "\"}");
        c.setStatus("pending");
        commandDAO.insert(c);
    }

    private static List<String> installed(List<com.hmdm.rest.json.agent.AgentCommand> sent) {
        List<String> packages = new ArrayList<>();
        for (com.hmdm.rest.json.agent.AgentCommand c : sent) {
            if ("app.install".equals(c.getType())) packages.add(c.getPayload().get("packageName").asText());
        }
        return packages;
    }

    @Test
    public void an_agent_update_is_sent_in_quiet_hours_and_other_installs_wait_for_the_window() throws Exception {
        agentCaps = CAPS.replace("\"configApply\"", "\"configApply\",\"connectivitySchedule\"");
        queueInstall("com.example.app");
        queueInstall("com.mdmesh.agent");

        quietHours = true;
        assertEquals(Collections.singletonList("com.mdmesh.agent"), installed(checkIn("0.7.0", revision)));
        assertEquals("held, not ended", "pending", commandDAO.commands.get(0).getStatus());

        quietHours = false;
        assertEquals(Collections.singletonList("com.example.app"), installed(checkIn("0.7.0", revision)));
    }

    private int configApplies() {
        int n = 0;
        for (AgentCommand c : commandDAO.commands) if (DesiredConfigBuilder.COMMAND_TYPE.equals(c.getType())) n++;
        return n;
    }

    @Test
    public void agent_version_change_resends_config_apply_exactly_once() throws Exception {
        // Converge on the old agent (it reports safeBoot unsupported, which still counts as applied).
        assertEquals(1, checkIn("0.3.2", null).size());
        assertEquals(0, checkIn("0.3.2", revision).size());
        assertEquals(0, checkIn("0.3.2", revision).size());

        // Self-update: same revision on the device, new agent version -> one fresh config.apply.
        List<com.hmdm.rest.json.agent.AgentCommand> resent = checkIn("0.3.3", revision);
        assertEquals(1, resent.size());
        assertEquals(DesiredConfigBuilder.COMMAND_TYPE, resent.get(0).getType());

        // Acked, and from then on nothing more: once per version change, not per check-in.
        assertEquals(0, checkIn("0.3.3", revision).size());
        assertEquals(0, checkIn("0.3.3", revision).size());
        assertEquals(2, configApplies());
        assertEquals("done", commandDAO.commands.get(1).getStatus());
    }

    @Test
    public void a_config_apply_acked_after_a_self_update_still_resyncs_the_new_agent() throws Exception {
        // Queued for and delivered to 0.3.2; the agent updates itself before its result reaches the server, so the
        // done arrives from 0.3.3. It records 0.3.2 (what applied it), and 0.3.3 gets its own config.apply.
        assertEquals(1, checkIn("0.3.2", null).size());
        assertEquals(1, checkIn("0.3.3", revision).size());
        assertEquals(0, checkIn("0.3.3", revision).size());
        assertEquals("0.3.3", commandDAO.getState(NUMBER).getConfigAgentVersion());
        assertEquals(0, checkIn("0.3.3", revision).size());
        assertEquals(2, configApplies());
    }

    /** Converge on 0.3.2, update to 0.3.3, receive the re-send; returns that re-sent command. */
    private AgentCommand updateAndReceiveResend() throws Exception {
        checkIn("0.3.2", null);
        checkIn("0.3.2", revision);
        assertEquals(1, checkIn("0.3.3", revision).size());
        return commandDAO.commands.get(commandDAO.commands.size() - 1);
    }

    private void moveBackBeyondBackoff(AgentCommand c) {
        c.setCompletedAt(System.currentTimeMillis() - 2 * ConfigReconcileDecision.RETRY_BACKOFF_MS);
    }

    @Test
    public void a_lost_resend_that_expires_does_not_consume_the_resync() throws Exception {
        AgentCommand resent = updateAndReceiveResend();
        outbox.clear(); // the response never reached the device; the server later expires the command
        resent.setStatus("expired");
        resent.setCompletedAt(System.currentTimeMillis());

        assertEquals("expiry keeps the normal backoff", 0, checkIn("0.3.3", revision).size());
        assertEquals("0.3.2", commandDAO.getState(NUMBER).getConfigAgentVersion());

        moveBackBeyondBackoff(resent);
        assertEquals("retried after the backoff", 1, checkIn("0.3.3", revision).size());
        checkIn("0.3.3", revision); // acked done
        assertEquals("0.3.3", commandDAO.getState(NUMBER).getConfigAgentVersion());
        assertEquals(0, checkIn("0.3.3", revision).size());
    }

    @Test
    public void a_failed_resend_is_retried_with_the_normal_backoff_not_every_check_in() throws Exception {
        AgentCommand resent = updateAndReceiveResend();
        outbox.get(0).setStatus("failed");

        assertEquals(0, checkIn("0.3.3", revision).size()); // carries the failure
        assertEquals(0, checkIn("0.3.3", revision).size());
        assertEquals("failed", resent.getStatus());
        assertEquals("a failure does not record the new version", "0.3.2",
                commandDAO.getState(NUMBER).getConfigAgentVersion());

        moveBackBeyondBackoff(resent);
        assertEquals(1, checkIn("0.3.3", revision).size());
    }

    @Test
    public void a_never_matching_revision_gets_config_apply_resent_after_the_backoff() throws Exception {
        // The agent undid part of the configuration on its own (Wi-Fi radio self-heal) and reports a well-formed
        // revision that matches no configuration, so the server re-sends and the result shows what happened.
        checkIn("0.3.4", null);
        checkIn("0.3.4", revision);
        AgentCommand applied = commandDAO.commands.get(0);
        String stale = new String(new char[64]).replace('\0', '0');

        moveBackBeyondBackoff(applied);
        assertEquals("a missing revision would not do: the stored one is kept", 0, checkIn("0.3.4", null).size());

        applied.setCompletedAt(System.currentTimeMillis());
        assertEquals("within the backoff of the last done apply", 0, checkIn("0.3.4", stale).size());
        assertEquals(stale, commandDAO.getState(NUMBER).getAppliedConfigRevision());

        moveBackBeyondBackoff(applied);
        List<com.hmdm.rest.json.agent.AgentCommand> resent = checkIn("0.3.4", stale);
        assertEquals(1, resent.size());
        assertEquals(DesiredConfigBuilder.COMMAND_TYPE, resent.get(0).getType());
        assertEquals(0, checkIn("0.3.4", revision).size());
        assertEquals(2, configApplies());
    }

    // --- Retry apply (the console) ------------------------------------------------------------------------------

    /** The first config.apply comes back failed; returns it. */
    private AgentCommand applyFails() throws Exception {
        assertEquals(1, checkIn("0.5.0", null).size());
        outbox.get(0).setStatus("failed");
        assertEquals(0, checkIn("0.5.0", null).size()); // carries the failure
        AgentCommand failed = commandDAO.commands.get(0);
        assertEquals("failed", failed.getStatus());
        return failed;
    }

    private ConfigReconciler.Retry retry() {
        return reconciler.retryNow(unsecureDAO.device, System.currentTimeMillis());
    }

    @Test
    public void retry_apply_sends_the_configuration_at_once_after_a_failure() throws Exception {
        applyFails();
        assertEquals("automatic: the hour's backoff", 0, checkIn("0.5.0", null).size());

        assertEquals(ConfigReconciler.Retry.QUEUED, retry());
        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", null);
        assertEquals("the next check-in (the wake) gets it", 1, got.size());
        assertEquals(DesiredConfigBuilder.COMMAND_TYPE, got.get(0).getType());
        checkIn("0.5.0", revision); // acked done
        assertEquals(0, checkIn("0.5.0", revision).size());
        assertEquals(2, configApplies());
    }

    @Test
    public void a_retry_that_fails_again_keeps_the_automatic_backoff() throws Exception {
        applyFails();
        assertEquals(ConfigReconciler.Retry.QUEUED, retry());
        assertEquals(1, checkIn("0.5.0", null).size());
        outbox.get(0).setStatus("failed");
        for (int i = 0; i < 3; i++) assertEquals(0, checkIn("0.5.0", null).size());
        assertEquals(2, configApplies());
    }

    @Test
    public void retrying_again_and_again_queues_one_at_a_time() throws Exception {
        applyFails();
        assertEquals(ConfigReconciler.Retry.QUEUED, retry());
        for (int i = 0; i < 5; i++) assertEquals(ConfigReconciler.Retry.ALREADY_QUEUED, retry());
        assertEquals(1, checkIn("0.5.0", null).size());
        assertEquals("delivered, the device may be applying it: still not another", ConfigReconciler.Retry.ALREADY_QUEUED,
                retry());
        assertEquals(2, configApplies());
    }

    @Test
    public void a_retry_racing_a_check_in_that_queued_first_queues_nothing_more() throws Exception {
        applyFails();
        commandDAO.nextInsertIsDuplicate = true; // the one-open-config.apply index refuses the second insert
        assertEquals(ConfigReconciler.Retry.ALREADY_QUEUED, retry());
        assertEquals(1, configApplies());
    }

    @Test
    public void a_retry_on_a_device_in_sync_queues_nothing() throws Exception {
        checkIn("0.5.0", null);
        checkIn("0.5.0", revision);
        assertEquals(ConfigReconciler.Retry.IN_SYNC, retry());
        assertEquals(1, configApplies());
    }

    @Test
    public void a_retry_for_an_agent_without_configurations_queues_nothing() {
        commandDAO.caps = "{\"device\":[\"lock\"]}";
        assertEquals(ConfigReconciler.Retry.UNSUPPORTED, retry());
        unsecureDAO.device.setConfigurationId(null);
        commandDAO.caps = CAPS;
        assertEquals(ConfigReconciler.Retry.NO_CONFIGURATION, retry());
        assertEquals(0, configApplies());
    }

    @Test
    public void same_agent_version_in_sync_sends_nothing() throws Exception {
        checkIn("0.3.3", null);
        checkIn("0.3.3", revision);
        for (int i = 0; i < 3; i++) assertEquals(0, checkIn("0.3.3", revision).size());
        assertEquals(1, configApplies());
    }

    @Test
    public void first_sighting_of_an_in_sync_device_only_records_a_baseline() throws Exception {
        // E.g. right after the server upgrade added the column: no fleet-wide re-send.
        commandDAO.state = new DeviceState();
        commandDAO.state.setDeviceNumber(NUMBER);
        commandDAO.state.setAppliedConfigRevision(revision);
        assertNull(commandDAO.state.getConfigAgentVersion());

        assertEquals(0, checkIn("0.3.2", revision).size());
        assertEquals("0.3.2", commandDAO.getState(NUMBER).getConfigAgentVersion());
        assertEquals(1, checkIn("0.3.3", revision).size());
    }

    @Test
    public void a_check_in_without_state_never_triggers_a_resync() throws Exception {
        checkIn("0.3.2", null);
        checkIn("0.3.2", revision);
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(NUMBER);
        req.setCapabilities(new AgentCapabilities(new ObjectMapper().readTree(CAPS)));
        Response r = resource.checkin("Bearer " + SECRET, null, req);
        assertEquals(0, ((AgentCheckInResponse) r.getData()).getCommands().size());
    }

    /** The agent's process ends while it runs what it was just handed: its result never comes. */
    private AgentCommand agentDiesWithItsCommand() {
        outbox.clear();
        AgentCommand c = commandDAO.commands.get(commandDAO.commands.size() - 1);
        c.setDeliveredAt(c.getDeliveredAt() - 1000L); // it checks in again a moment later
        return c;
    }

    private String changeConfiguration() {
        unsecureDAO.configuration.setDisableSafeBoot(false);
        return DesiredConfigBuilder.build(unsecureDAO.configuration, Collections.<Application>emptyList(), NO_CONTRIBUTORS).getRevision();
    }

    private String revisionOf(com.hmdm.rest.json.agent.AgentCommand c) {
        return c.getPayload().get("revision").asText();
    }

    @Test
    public void a_config_apply_the_agent_never_finished_does_not_hold_back_a_newer_configuration() throws Exception {
        assertEquals(1, checkIn("0.3.5", null).size());
        AgentCommand lost = agentDiesWithItsCommand();
        String newer = changeConfiguration();

        // The restarted agent checks in without a result: the old command is ended and the new revision goes out now,
        // not after the 6 h delivered lease.
        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.3.5", null);
        assertEquals(1, got.size());
        assertEquals(newer, revisionOf(got.get(0)));
        assertEquals("expired", lost.getStatus());
        assertEquals(ConfigReconcileDecision.ABANDONED_DETAIL, lost.getDetail());
        assertNull("nothing is marked applied for the device", commandDAO.getState(NUMBER).getAppliedConfigRevision());

        assertEquals("acked, and in sync from then on", 0, checkIn("0.3.5", newer).size());
        assertEquals(0, checkIn("0.3.5", newer).size());
        assertEquals(2, configApplies());
    }

    @Test
    public void a_restart_mid_apply_gets_the_same_revision_again_once_then_the_backoff() throws Exception {
        checkIn("0.3.5", null);
        agentDiesWithItsCommand();
        List<com.hmdm.rest.json.agent.AgentCommand> again = checkIn("0.3.5", null);
        assertEquals("sent again at once", 1, again.size());
        assertEquals(revision, revisionOf(again.get(0)));

        // It dies again (a document that kills the agent, say): no re-send on every check-in.
        AgentCommand second = agentDiesWithItsCommand();
        assertEquals(0, checkIn("0.3.5", null).size());
        assertEquals(0, checkIn("0.3.5", null).size());
        assertEquals(2, configApplies());

        moveBackBeyondBackoff(second);
        assertEquals("retried after the backoff", 1, checkIn("0.3.5", null).size());
    }

    @Test
    public void a_late_result_for_an_abandoned_command_is_recorded_and_changes_nothing_else() throws Exception {
        checkIn("0.3.5", null);
        AgentCommand lost = agentDiesWithItsCommand();
        String newer = changeConfiguration();
        assertEquals(1, checkIn("0.3.5", null).size());
        AgentCommand current = commandDAO.commands.get(1);
        assertEquals(newer, ConfigReconcileDecision.revisionOf(current));

        // The old command's result turns up after all (it had finished; the ack was held back), next to the new one's.
        AgentCommandResult late = new AgentCommandResult();
        late.setCommandId(String.valueOf(lost.getId()));
        late.setStatus("done");
        outbox.add(0, late);
        assertEquals(0, checkIn("0.3.5", newer).size());
        assertEquals("the device's own report wins over the server's guess", "done", lost.getStatus());
        assertEquals("done", current.getStatus());
        assertEquals("the applied revision is only ever what the agent reports", newer,
                commandDAO.getState(NUMBER).getAppliedConfigRevision());
        assertEquals(0, checkIn("0.3.5", newer).size());
        assertEquals(2, configApplies());
    }

    @Test
    public void a_result_from_before_a_database_restore_leaves_the_new_command_alone() throws Exception {
        checkIn("0.3.5", null);
        AgentCommand current = commandDAO.commands.get(0);
        // The device ran another command that had this row id before the restore, and reports it only now.
        outbox.get(0).setCommandId(current.getId() + "-" + (current.getCreatedAt() - 1));
        commandDAO.getState(NUMBER).setConfigAgentVersion("0.3.4");
        checkIn("0.3.5", null);
        assertNotEquals("done", current.getStatus());
        assertEquals("no configuration counted as applied", "0.3.4",
                commandDAO.getState(NUMBER).getConfigAgentVersion());
    }

    @Test
    public void a_late_failure_for_an_abandoned_command_does_not_trigger_anything() throws Exception {
        checkIn("0.3.5", null);
        AgentCommand lost = agentDiesWithItsCommand();
        assertEquals(1, checkIn("0.3.5", null).size()); // the quick re-send of the same revision
        AgentCommandResult late = new AgentCommandResult();
        late.setCommandId(String.valueOf(lost.getId()));
        late.setStatus("failed");
        outbox.add(0, late);
        assertEquals(0, checkIn("0.3.5", revision).size());
        assertEquals("failed", lost.getStatus());
        assertEquals(revision, commandDAO.getState(NUMBER).getAppliedConfigRevision());
        assertEquals(2, configApplies());
    }

    @Test
    public void a_check_in_that_reached_the_server_before_the_delivery_ends_nothing() throws Exception {
        // Two requests of one device overlapping on the server: the delivery happened after this one arrived, so this
        // check-in says nothing about whether the agent runs the command.
        checkIn("0.3.5", null);
        AgentCommand inFlight = commandDAO.commands.get(0);
        outbox.clear();
        inFlight.setDeliveredAt(System.currentTimeMillis() + 60_000L);
        changeConfiguration();
        assertEquals(0, checkIn("0.3.5", null).size());
        assertEquals("delivered", inFlight.getStatus());
        assertEquals(1, configApplies());
    }

    @Test
    public void an_in_sync_check_in_leaves_a_delivered_command_alone() throws Exception {
        checkIn("0.3.5", null);
        AgentCommand c = agentDiesWithItsCommand();
        // It had applied the document; only the result was lost. Nothing to do, and no extra work on the hot path.
        assertEquals(0, checkIn("0.3.5", revision).size());
        assertEquals("delivered", c.getStatus());
    }

    @Test
    public void a_config_apply_another_check_in_queued_first_is_not_an_error() throws Exception {
        commandDAO.nextInsertIsDuplicate = true;
        assertEquals(0, checkIn("0.3.5", null).size());
        assertEquals(0, configApplies());
        assertEquals("queued on the next check-in", 1, checkIn("0.3.5", null).size());
    }

    private static Application installed(String pkg) {
        Application a = new Application();
        a.setPkg(pkg);
        a.setAction(1);
        a.setShowIcon(true);
        return a;
    }

    @Test
    public void an_app_linked_to_a_kiosk_configuration_reaches_the_device_on_its_next_check_in() throws Exception {
        // What the wake after an Apps-page link edit leads to: the kiosk's allowed apps are part of the revision.
        unsecureDAO.configuration.setKioskMode(true);
        String kiosk = DesiredConfigBuilder.build(unsecureDAO.configuration, unsecureDAO.apps, NO_CONTRIBUTORS).getRevision();
        checkIn("0.3.5", null);
        assertEquals(0, checkIn("0.3.5", kiosk).size());

        unsecureDAO.apps.add(installed("com.example.shop"));
        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.3.5", kiosk);
        assertEquals(1, got.size());
        assertEquals("com.example.shop", got.get(0).getPayload().path("kiosk").path("allowedPackages").path(0).asText());
    }

    @Test
    public void app_links_are_not_part_of_a_configuration_without_kiosk() throws Exception {
        checkIn("0.3.5", null);
        unsecureDAO.apps.add(installed("com.example.shop"));
        assertEquals("app installs go out as app.install (check-in, Sync apps), not config.apply", 0,
                checkIn("0.3.5", revision).size());
    }

    @Test
    public void a_new_device_is_sent_its_configuration_before_its_apps() throws Exception {
        // The order proto/registry.md describes, with both real reconcilers: nothing applied, no app set stored.
        Application shop = installed("com.example.shop");
        shop.setVersionCode(1);
        shop.setUsedVersionId(10);
        shop.setUrl("http://mdm.lan/files/shop.apk");
        unsecureDAO.apps.add(shop);
        ApkHashResolver hashes = new ApkHashResolver("/nonexistent", "http://mdm.lan") {
            @Override public String sha256Hex(String url) { return "ab".repeat(32); }
        };
        RolloutDAO rollouts = new RolloutDAO(null) {
            @Override public boolean insertIfNotInFlight(AgentCommand c) {
                commandDAO.insert(c);
                return true;
            }
        };
        resource = checkInResource(new AppReconciler(unsecureDAO, commandDAO, rollouts,
                new ConfigAppInstaller(unsecureDAO, commandDAO, null, hashes)), new InstallHashes(hashes, unsecureDAO));
        agentCaps = "{\"device\":[\"configApply\"],\"appManagement\":[\"silentInstall\"]}";

        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", null);

        assertEquals(2, got.size());
        assertEquals(DesiredConfigBuilder.COMMAND_TYPE, got.get(0).getType());
        assertEquals("app.install", got.get(1).getType());
        assertEquals("com.example.shop", got.get(1).getPayload().path("packageName").asText());
    }

    /** A check-in from an agent that (whatever its mode) still reports a location fix in its telemetry. */
    private void checkInWithLocation(String caps) throws Exception {
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(NUMBER);
        req.setCapabilities(new AgentCapabilities(new ObjectMapper().readTree(caps)));
        AgentDeviceState s = new AgentDeviceState();
        s.setAgentVersion("0.3.3");
        req.setState(s);
        req.setTelemetry(new ObjectMapper().readTree(
                "{\"dynamic\":{\"batteryPct\":50,\"location\":{\"lat\":52.1,\"lon\":4.3,\"capturedAt\":1}}}"));
        assertEquals(Response.ResponseStatus.OK, resource.checkin("Bearer " + SECRET, null, req).getStatus());
    }

    @Test
    public void do_not_track_configuration_never_stores_a_location_even_from_an_old_agent() throws Exception {
        // 0.3.1-0.3.3 agents read "off" as passive and keep sending last-known fixes: the server drops them.
        unsecureDAO.configuration.setRequestUpdates(com.hmdm.persistence.domain.RequestUpdatesType.DONOTTRACK);
        checkInWithLocation(CAPS);
        assertEquals(0, commandDAO.locations.size());
        String telemetry = commandDAO.getState(NUMBER).getTelemetry();
        assertEquals("the rest of the telemetry is kept", true, telemetry.contains("\"batteryPct\":50"));
        assertEquals("no location in the stored telemetry", false, telemetry.contains("\"location\""));
    }

    @Test
    public void tracked_configurations_still_store_the_location() throws Exception {
        unsecureDAO.configuration.setRequestUpdates(com.hmdm.persistence.domain.RequestUpdatesType.WIFI);
        checkInWithLocation(CAPS);
        assertEquals(1, commandDAO.locations.size());
        assertEquals(true, commandDAO.getState(NUMBER).getTelemetry().contains("\"location\""));
    }

    @Test
    public void a_device_without_a_configuration_keeps_its_location() throws Exception {
        unsecureDAO.configuration = null;
        checkInWithLocation(CAPS);
        assertEquals(1, commandDAO.locations.size());
    }

    /** An admin action queued from the console, not yet delivered. */
    private AgentCommand queue(String type) {
        AgentCommand c = new AgentCommand();
        c.setDeviceNumber(NUMBER);
        c.setType(type);
        c.setStatus("pending");
        c.setCreatedAt(System.currentTimeMillis());
        commandDAO.insert(c);
        return c;
    }

    /** One check-in carrying a kioskReturn the agent buffered while it was offline. */
    private List<com.hmdm.rest.json.agent.AgentCommand> checkInWithKioskReturn() throws Exception {
        AgentCheckInRequest req = new AgentCheckInRequest();
        req.setDeviceId(NUMBER);
        req.setCapabilities(new AgentCapabilities(new ObjectMapper().readTree(CAPS)));
        AgentDeviceState s = new AgentDeviceState();
        s.setAgentVersion("0.5.0");
        s.setAppliedConfigRevision(revision);
        req.setState(s);
        com.hmdm.rest.json.agent.AgentTelemetryEvent e = new com.hmdm.rest.json.agent.AgentTelemetryEvent();
        e.setType("kioskReturn");
        e.setTs(1L); // an offline device's clock: never used for ordering
        req.setEvents(Collections.singletonList(e));
        Response r = resource.checkin("Bearer " + SECRET, null, req);
        assertEquals(Response.ResponseStatus.OK, r.getStatus());
        return ((AgentCheckInResponse) r.getData()).getCommands();
    }

    private boolean returnIsCurrent() {
        return commandDAO.kiosk[1] == commandDAO.kiosk[0];
    }

    @Test
    public void a_buffered_kiosk_return_does_not_cover_a_custom_kiosk_queued_while_the_device_was_offline() throws Exception {
        checkIn("0.5.0", null);
        checkIn("0.5.0", revision);
        // Offline, staff return to the configured kiosk on the device; meanwhile an admin queues a custom kiosk.
        queue("kiosk.enter");

        List<com.hmdm.rest.json.agent.AgentCommand> got = checkInWithKioskReturn();

        assertEquals(1, got.size());
        assertEquals("kiosk.enter", got.get(0).getType());
        assertEquals("the custom kiosk was handed over after the return: Return is offered again", false,
                returnIsCurrent());
    }

    @Test
    public void a_kiosk_return_after_a_delivered_custom_kiosk_is_current() throws Exception {
        checkIn("0.5.0", null);
        checkIn("0.5.0", revision);
        queue("kiosk.enter");
        assertEquals(1, checkIn("0.5.0", revision).size());
        assertEquals(false, returnIsCurrent());

        // The device ran the custom kiosk, then staff returned to the configured one on the device.
        assertEquals(0, checkInWithKioskReturn().size());
        assertEquals(true, returnIsCurrent());

        // A later kiosk exit invalidates it again; a command that does not change the kiosk does not.
        queue("ring");
        checkIn("0.5.0", revision);
        assertEquals(true, returnIsCurrent());
        queue("kiosk.exit");
        checkIn("0.5.0", revision);
        assertEquals(false, returnIsCurrent());
    }

    /** Turns kiosk mode on with exit PIN {@code pin}; returns the revision the device then reports once applied. */
    private String kioskConfiguration(String pin) {
        unsecureDAO.configuration.setKioskMode(true);
        unsecureDAO.configuration.setPassword(pin);
        return DesiredConfigBuilder.build(unsecureDAO.configuration, unsecureDAO.apps, NO_CONTRIBUTORS).getRevision();
    }

    /** The kiosk the device's configuration defines now, as config.apply carries it. */
    private com.fasterxml.jackson.databind.JsonNode configuredKiosk() throws Exception {
        return new ObjectMapper().readTree(
                DesiredConfigBuilder.toPayloadJson(reconciler.currentDocument(unsecureDAO.device).getKiosk()));
    }

    /** Return to configured kiosk as the console queues it: the kiosk of the configuration at that moment. */
    private AgentCommand queueConfiguredKiosk() throws Exception {
        AgentCommand c = queue("kiosk.enter");
        c.setConfigured(true);
        c.setPayload(configuredKiosk().toString());
        return c;
    }

    private com.hmdm.rest.json.agent.AgentCommand ofType(List<com.hmdm.rest.json.agent.AgentCommand> got, String type) {
        for (com.hmdm.rest.json.agent.AgentCommand c : got) if (type.equals(c.getType())) return c;
        throw new AssertionError("no " + type + " in " + got.size() + " command(s)");
    }

    @Test
    public void return_to_configured_kiosk_sends_the_kiosk_of_the_configuration_at_delivery() throws Exception {
        String x = kioskConfiguration("111111");
        checkIn("0.5.0", null);
        checkIn("0.5.0", x);
        queueConfiguredKiosk();                 // queued under X, while the device is offline
        kioskConfiguration("222222");           // then the configuration is saved as Y

        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", x);
        assertEquals(2, got.size());
        assertEquals("222222", ofType(got, "kiosk.enter").getPayload().path("password").asText());
        assertEquals("the same kiosk as config.apply, which may reach the device first",
                ofType(got, DesiredConfigBuilder.COMMAND_TYPE).getPayload().get("kiosk"),
                ofType(got, "kiosk.enter").getPayload());
    }

    @Test
    public void a_config_apply_queued_before_the_return_carries_the_same_kiosk() throws Exception {
        String x = kioskConfiguration("111111");
        checkIn("0.5.0", null);
        checkIn("0.5.0", x);
        outbox.clear();
        kioskConfiguration("222222");
        assertEquals(ConfigReconciler.Retry.QUEUED, reconciler.retryNow(unsecureDAO.device, System.currentTimeMillis()));
        queueConfiguredKiosk();

        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", x);
        assertEquals(DesiredConfigBuilder.COMMAND_TYPE, got.get(0).getType());
        assertEquals(got.get(0).getPayload().get("kiosk"), ofType(got, "kiosk.enter").getPayload());
    }

    @Test
    public void return_to_configured_kiosk_fails_with_the_reason_when_the_configuration_has_none() throws Exception {
        checkIn("0.5.0", null);
        checkIn("0.5.0", revision);
        AgentCommand enter = queue("kiosk.enter");
        enter.setConfigured(true);              // queued while kiosk was on; the configuration has it off now
        long generation = commandDAO.kiosk[0];

        assertEquals(0, checkIn("0.5.0", revision).size());
        assertEquals("failed", enter.getStatus());
        assertEquals(ConfigReconciler.NO_CONFIGURED_KIOSK, enter.getDetail());
        assertEquals("never delivered", generation, commandDAO.kiosk[0]);
    }

    @Test
    public void return_to_configured_kiosk_on_a_device_without_a_configuration_fails_as_the_queue_refuses_it()
            throws Exception {
        String x = kioskConfiguration("111111");
        checkIn("0.5.0", null);
        checkIn("0.5.0", x);
        AgentCommand enter = queueConfiguredKiosk();
        unsecureDAO.device.setConfigurationId(null);

        assertEquals(0, checkIn("0.5.0", x).size());
        assertEquals("failed", enter.getStatus());
        assertEquals("the same refusal AgentDeviceAccessTest pins for the queue",
                ConfigReconciler.NO_CONFIGURATION, enter.getDetail());
    }

    @Test
    public void the_configured_kiosk_is_built_only_when_a_return_is_pending() throws Exception {
        String x = kioskConfiguration("111111");
        checkIn("0.5.0", null);
        checkIn("0.5.0", x);
        queue("ring");
        unsecureDAO.configurationReads = 0;
        checkIn("0.5.0", x);
        int withoutReturn = unsecureDAO.configurationReads;

        queueConfiguredKiosk();
        unsecureDAO.configurationReads = 0;
        assertEquals(1, checkIn("0.5.0", x).size());
        assertEquals(withoutReturn + 1, unsecureDAO.configurationReads);
    }

    @Test
    public void return_to_configured_kiosk_is_delivered_when_a_plugin_cannot_build_the_configuration() throws Exception {
        String x = kioskConfiguration("111111");
        checkIn("0.5.0", null);
        checkIn("0.5.0", x);
        AgentCommand enter = queueConfiguredKiosk();
        com.fasterxml.jackson.databind.JsonNode kiosk = configuredKiosk();
        DesiredConfigContributor broken = new DesiredConfigContributor() {
            @Override public String pluginId() { return "fixture-broken"; }
            @Override public java.util.Map<String, Boolean> policies(Configuration c, List<Application> a) {
                throw new RuntimeException("plugin bug");
            }
        };
        reconciler = new ConfigReconciler(unsecureDAO, commandDAO, Fakes.extensionPoints(
                Collections.<com.hmdm.extension.ConfigurationExtensionValidator>emptySet(), Collections.singleton(broken)));
        resource = checkInResource(new AppReconciler(null, null, null, null), new InstallHashes(null, unsecureDAO));

        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", x);
        assertEquals("the kiosk doesn't depend on plugins", kiosk, ofType(got, "kiosk.enter").getPayload());
        assertEquals("delivered", enter.getStatus());
    }

    @Test
    public void a_database_error_building_the_kiosk_holds_the_return_and_delivers_the_rest() throws Exception {
        String x = kioskConfiguration("111111");
        checkIn("0.5.0", null);
        checkIn("0.5.0", x);
        outbox.clear();
        queue("ring");
        AgentCommand enter = queueConfiguredKiosk();
        queue("device.wipe");
        unsecureDAO.configurationReadFails = true;

        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", x);
        assertEquals(2, got.size());
        assertEquals("ring", got.get(0).getType());
        assertEquals("device.wipe", got.get(1).getType());
        assertEquals(Collections.singletonList(NUMBER), commandDAO.wipes);
        assertEquals("held for the next check-in", "pending", enter.getStatus());

        unsecureDAO.configurationReadFails = false;
        outbox.clear();
        assertEquals("kiosk.enter", checkIn("0.5.0", x).get(0).getType());
    }

    @Test
    public void a_done_return_to_configured_kiosk_marks_the_device_returned() throws Exception {
        String x = kioskConfiguration("111111");
        checkIn("0.5.0", null);
        checkIn("0.5.0", x);
        AgentCommand enter = queueConfiguredKiosk();
        assertEquals(1, checkIn("0.5.0", x).size());
        assertEquals("delivered, not yet done", false, returnIsCurrent());
        checkIn("0.5.0", x);
        assertEquals("done", enter.getStatus());
        assertEquals(true, returnIsCurrent());

        // A done the agent sends again (its check-in failed after the server stored it) still marks it, once.
        AgentCommandResult again = new AgentCommandResult();
        again.setCommandId(String.valueOf(enter.getId()));
        again.setStatus("done");
        outbox.add(again);
        checkIn("0.5.0", x);
        assertEquals(true, returnIsCurrent());
        assertEquals(Long.valueOf(commandDAO.kiosk[0]), commandDAO.delivered.get(enter.getId()));
    }

    @Test
    public void only_the_last_kiosk_command_delivered_decides_the_mark() throws Exception {
        String x = kioskConfiguration("111111");
        checkIn("0.5.0", null);
        checkIn("0.5.0", x);

        queue("kiosk.exit");
        queueConfiguredKiosk();
        assertEquals(2, checkIn("0.5.0", x).size());
        checkIn("0.5.0", x);
        assertEquals("exit, then the return: in the configured kiosk", true, returnIsCurrent());

        queueConfiguredKiosk();
        queue("kiosk.exit");
        assertEquals(2, checkIn("0.5.0", x).size());
        checkIn("0.5.0", x);
        assertEquals("the return, then exit: out of kiosk", false, returnIsCurrent());

        queue("kiosk.enter");
        assertEquals(1, checkIn("0.5.0", x).size());
        checkIn("0.5.0", x);
        assertEquals("a custom kiosk is not the configured one", false, returnIsCurrent());
    }

    @Test
    public void a_configuration_saved_during_a_check_in_never_sends_a_mixed_document() throws Exception {
        // A kiosk on app A (version 10), applied.
        Configuration before = unsecureDAO.configuration;
        before.setKioskMode(true);
        before.setMainAppId(10);
        Application a = installed("com.example.a");
        a.setUsedVersionId(10);
        unsecureDAO.apps.add(a);
        String oldRevision = DesiredConfigBuilder.build(before, unsecureDAO.apps, NO_CONTRIBUTORS).getRevision();
        checkIn("0.5.0", null);
        assertEquals(0, checkIn("0.5.0", oldRevision).size());

        // The admin switches the kiosk to app B in one save (one transaction: ConfigurationDAO.updateConfiguration).
        // The device checks in (the periodic check-in, or another device of the fleet) while that save commits:
        // the commit lands between the reconciler's configuration read and its app read.
        Configuration after = new Configuration();
        after.setId(3);
        after.setDisableSafeBoot(true);
        after.setManagedAppPermissions(Collections.<ManagedAppPermission>emptyList());
        after.setKioskMode(true);
        after.setMainAppId(20);
        Application b = installed("com.example.b");
        b.setUsedVersionId(20);
        List<Application> appsAfter = new ArrayList<>(Collections.singletonList(b));
        String newRevision = DesiredConfigBuilder.build(after, appsAfter, NO_CONTRIBUTORS).getRevision();
        unsecureDAO.beforeAppsRead = () -> {
            unsecureDAO.configuration = after;
            unsecureDAO.apps = appsAfter;
        };

        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", oldRevision);
        assertEquals("read as it was before the save, which the device has: nothing to send, never a mix of both"
                + (got.isEmpty() ? "" : ": kiosk " + got.get(0).getPayload().path("kiosk")), 0, got.size());
        got = checkIn("0.5.0", oldRevision);
        assertEquals(1, got.size());
        assertEquals("the next check-in sends the saved configuration whole", newRevision, revisionOf(got.get(0)));
    }

    @Test
    public void a_queued_config_apply_carries_the_configuration_as_it_is_when_delivered() throws Exception {
        checkIn("0.5.0", null);
        assertEquals(0, checkIn("0.5.0", revision).size()); // applied, in sync

        // The device is offline. The admin changes the configuration, sees the device out of sync and presses Retry
        // apply: a config.apply is queued, pending until the device checks in.
        changeConfiguration();
        assertEquals(ConfigReconciler.Retry.QUEUED, retry());

        // Still offline, the admin changes the configuration again (or moves the device to another configuration).
        unsecureDAO.configuration.setCamera(false);
        String latest = DesiredConfigBuilder.build(unsecureDAO.configuration, Collections.<Application>emptyList(),
                NO_CONTRIBUTORS).getRevision();

        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", revision);
        assertEquals(1, got.size());
        assertEquals("the device is sent the configuration it has now, not the one from when Retry was pressed",
                latest, revisionOf(got.get(0)));
    }

    @Test
    public void a_delivered_config_apply_is_left_as_the_device_got_it() throws Exception {
        checkIn("0.5.0", null);
        checkIn("0.5.0", revision);
        String sent = changeConfiguration();
        assertEquals(1, checkIn("0.5.0", revision).size()); // delivered: the device may be applying it now

        unsecureDAO.configuration.setCamera(false);
        assertEquals(ConfigReconciler.Retry.ALREADY_QUEUED, retry());
        assertEquals(sent, ConfigReconcileDecision.revisionOf(commandDAO.commands.get(1)));
    }

    @Test
    public void a_config_apply_brought_up_to_date_between_the_read_and_the_claim_is_sent_as_claimed() throws Exception {
        checkIn("0.5.0", null);
        assertEquals(0, checkIn("0.5.0", revision).size()); // applied, in sync
        String queued = changeConfiguration();
        assertEquals(ConfigReconciler.Retry.QUEUED, retry()); // offline: a config.apply is pending

        // The admin changes the configuration again and presses Retry apply while the device's check-in is between
        // reading its pending commands and claiming them.
        commandDAO.beforeClaim = () -> {
            unsecureDAO.configuration.setCamera(false);
            assertEquals(ConfigReconciler.Retry.ALREADY_QUEUED, retry());
        };
        List<com.hmdm.rest.json.agent.AgentCommand> got = checkIn("0.5.0", revision);
        String latest = DesiredConfigBuilder.build(unsecureDAO.configuration, Collections.<Application>emptyList(),
                NO_CONTRIBUTORS).getRevision();
        assertNotEquals(queued, latest);
        assertEquals(1, got.size());
        assertEquals("the device gets the payload the claim took, the one the command history shows",
                latest, revisionOf(got.get(0)));
        AgentCommand row = commandDAO.commands.get(commandDAO.commands.size() - 1);
        assertEquals(latest, ConfigReconcileDecision.revisionOf(row));
        assertEquals("applied, the device is in sync", 0, checkIn("0.5.0", latest).size());
    }

    @Test
    public void retry_apply_on_a_configuration_a_plugin_breaks_says_it_cannot_be_built() throws Exception {
        // A server plugin's contributor fails on this configuration (a plugin bug, or bad data it reads).
        DesiredConfigContributor broken = new DesiredConfigContributor() {
            @Override public String pluginId() { return "fixture-broken"; }
            @Override public java.util.Map<String, Boolean> policies(Configuration c, List<Application> apps) {
                throw new IllegalArgumentException("plugin bug");
            }
        };
        reconciler = new ConfigReconciler(unsecureDAO, commandDAO, Fakes.extensionPoints(
                Collections.<com.hmdm.extension.ConfigurationExtensionValidator>emptySet(),
                Collections.singleton(broken)));
        resource = checkInResource(new AppReconciler(null, null, null, null), new InstallHashes(null, unsecureDAO));

        // Every check-in of every device on it: nothing queued, nothing in the answer, one WARN a minute in the log.
        assertEquals(0, checkIn("0.5.0", null).size());
        assertEquals(0, configApplies());

        // The admin sees "Out of sync" and presses Retry apply: told why nothing was sent, not an HTTP 500.
        assertEquals(ConfigReconciler.Retry.BUILD_FAILED, retry());
        assertEquals("buildFailed", AgentAdminResource.retryResultName(ConfigReconciler.Retry.BUILD_FAILED));
        assertEquals(0, configApplies());
    }
}
