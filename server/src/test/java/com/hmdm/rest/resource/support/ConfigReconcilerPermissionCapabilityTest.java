package com.hmdm.rest.resource.support;

import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceState;
import com.hmdm.persistence.domain.ManagedAppPermission;
import com.hmdm.persistence.mapper.CommonMapper;
import com.hmdm.rest.json.agent.DesiredConfig;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import com.hmdm.util.DesiredConfigBuilder;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.Test;

import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Ensures an agent without app runtime permissions or configuration Wi-Fi networks cannot acknowledge a document
 * section it never received.
 */
public class ConfigReconcilerPermissionCapabilityTest {
    private static final class FakeUnsecureDAO extends UnsecureDAO {
        final Configuration configuration;
        final List<Application> apps;
        final List<ManagedAppPermission> permissions;

        FakeUnsecureDAO(Configuration configuration, List<Application> apps, List<ManagedAppPermission> permissions) {
            super(null, null, null, new FakeMapper<>(CommonMapper.class).mapper, null, null, null, null, null, null,
                    null, null, null, null, "/tmp", 0, "com.mdmesh.agent");
            this.configuration = configuration;
            this.apps = apps;
            this.permissions = permissions;
        }

        @Override public Configuration getConfigurationById(Integer id) { return configuration; }
        @Override public List<Application> getPlainConfigurationAppsOptimized(Integer id) { return apps; }
        @Override public List<ManagedAppPermission> getManagedAppPermissions(Integer id) { return permissions; }
    }

    private static ConfigReconciler reconciler(List<ManagedAppPermission> rules) {
        return reconciler(rules, null, null);
    }

    private static ConfigReconciler reconciler(List<ManagedAppPermission> rules, AgentCommandDAO commands) {
        return reconciler(rules, commands, null);
    }

    /** @param wifiNetworks the configuration's stored wifiNetworks JSON (null = none read) */
    private static ConfigReconciler reconciler(List<ManagedAppPermission> rules, String wifiNetworks) {
        return reconciler(rules, null, wifiNetworks);
    }

    private static ConfigReconciler reconciler(List<ManagedAppPermission> rules, AgentCommandDAO commands,
                                               String wifiNetworks) {
        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        try {
            if (wifiNetworks != null) configuration.setWifiNetworks((ArrayNode) new ObjectMapper().readTree(wifiNetworks));
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
        Application app = new Application();
        app.setId(4); app.setPkg("org.example.camera"); app.setAction(DesiredConfigBuilder.ACTION_INSTALL);
        return new ConfigReconciler(new FakeUnsecureDAO(configuration, Collections.singletonList(app), rules),
                commands, Fakes.noExtensionPoints());
    }

    /** A device that reported {@code capabilities} and {@code applied}, with no config.apply open. */
    private static AgentCommandDAO deviceThatApplied(String capabilities, String applied) {
        return new AgentCommandDAO(null, null, null, null) {
            @Override public String getDeviceCapabilities(String n) { return capabilities; }
            @Override public DeviceState getState(String n) {
                DeviceState state = new DeviceState();
                state.setAppliedConfigRevision(applied);
                return state;
            }
            @Override public boolean refreshPending(String n, String type, String payload) { return false; }
            @Override public boolean hasOpenOfType(String n, String type) { return false; }
        };
    }

    private static ManagedAppPermission denyCamera() {
        ManagedAppPermission rule = new ManagedAppPermission();
        rule.setApplicationId(4); rule.setPermission("android.permission.CAMERA"); rule.setState("deny");
        return rule;
    }

    private static Device device() {
        Device device = new Device(); device.setConfigurationId(7);
        return device;
    }

    private static final Set<String> OLD_AGENT = Collections.singleton(DesiredConfigBuilder.CAPABILITY);
    private static final Set<String> NEW_AGENT = new java.util.HashSet<String>(java.util.Arrays.asList(
            DesiredConfigBuilder.CAPABILITY, DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY));

    /** A server update must not show every older agent out of sync: a configuration without rules asks nothing new. */
    @Test
    public void anOlderAgentIsInSyncWithAConfigurationWithoutRules() {
        ConfigReconciler reconciler = reconciler(Collections.<ManagedAppPermission>emptyList());
        String sentToOldAgent = reconciler.currentDocument(device(), OLD_AGENT).getRevision();
        assertEquals(sentToOldAgent, reconciler.currentRevision(device(), OLD_AGENT));
        String sentToNewAgent = reconciler.currentDocument(device(), NEW_AGENT).getRevision();
        assertEquals(sentToNewAgent, reconciler.currentRevision(device(), NEW_AGENT));
        // The new agent gets the explicit empty section (it releases earlier rules), under its own revision.
        assertNotEquals(sentToOldAgent, sentToNewAgent);
    }

    /** An older agent can't enforce the rules: it applies the rest, and never shows in sync. */
    @Test
    public void anOlderAgentIsNeverInSyncWithAConfigurationWithRules() {
        ManagedAppPermission rule = new ManagedAppPermission();
        rule.setApplicationId(4); rule.setPermission("android.permission.CAMERA"); rule.setState("deny");
        ConfigReconciler reconciler = reconciler(Collections.singletonList(rule));
        String sentToOldAgent = reconciler.currentDocument(device(), OLD_AGENT).getRevision();
        assertNotEquals(sentToOldAgent, reconciler.currentRevision(device(), OLD_AGENT));
        assertEquals(reconciler.currentDocument(device(), NEW_AGENT).getRevision(),
                reconciler.currentRevision(device(), NEW_AGENT));
    }

    /**
     * An older agent that applied all but the rules is told so, by its status and by Retry apply: not "it applies at its
     * next check-in", which never comes, nor "already applied" while the status says out of sync.
     */
    @Test
    public void anOlderAgentThatAppliedAllButTheRulesIsToldSo() {
        List<ManagedAppPermission> rules = Collections.singletonList(denyCamera());
        ConfigReconciler probe = reconciler(rules);
        String applied = probe.currentDocument(device(), OLD_AGENT).getRevision();
        DesiredConfig full = probe.statusDocument(device());
        assertTrue(ConfigReconciler.appPermissionsUnsupported(full, OLD_AGENT, applied));
        assertFalse("an agent that can apply them", ConfigReconciler.appPermissionsUnsupported(full, NEW_AGENT, applied));
        assertFalse("one on an older revision is out of sync for that",
                ConfigReconciler.appPermissionsUnsupported(full, OLD_AGENT, "older"));
        assertFalse("a configuration without rules", ConfigReconciler.appPermissionsUnsupported(
                reconciler(Collections.<ManagedAppPermission>emptyList()).statusDocument(device()), OLD_AGENT, applied));
        assertEquals("the document is left as it was", 1, full.getAppPermissions().size());

        ConfigReconciler reconciler = reconciler(rules, deviceThatApplied("{\"device\":[\"configApply\"]}", applied));
        assertEquals(ConfigReconciler.Retry.APP_PERMISSIONS_UNSUPPORTED, reconciler.retryNow(device(), 1000L));
    }

    @Test
    public void omitsPermissionRulesAndUsesDifferentRevisionForAnOlderAgent() {
        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        Application app = new Application();
        app.setId(4); app.setPkg("org.example.camera"); app.setAction(DesiredConfigBuilder.ACTION_INSTALL);
        ManagedAppPermission rule = new ManagedAppPermission();
        rule.setApplicationId(4); rule.setPermission("android.permission.CAMERA"); rule.setState("deny");
        Device device = new Device(); device.setConfigurationId(7);
        ConfigReconciler reconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.singletonList(rule)),
                null, Fakes.noExtensionPoints());

        DesiredConfig capable = reconciler.currentDocument(device,
                Collections.singleton(DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY));
        DesiredConfig older = reconciler.currentDocument(device, Collections.<String>emptySet());

        assertEquals(1, capable.getAppPermissions().size());
        assertNull(older.getAppPermissions());
        assertNotEquals(capable.getRevision(), older.getRevision());
    }

    private static final Set<String> WIFI_AGENT = new java.util.HashSet<String>(java.util.Arrays.asList(
            DesiredConfigBuilder.CAPABILITY, DesiredConfigBuilder.WIFI_NETWORKS_CAPABILITY));
    private static final List<ManagedAppPermission> NO_RULES = Collections.emptyList();

    /** Without networks, an agent that can't save them is in sync; one that can gets the empty section. */
    @Test
    public void anAgentWithoutWifiNetworksIsInSyncWithAConfigurationWithout() {
        ConfigReconciler reconciler = reconciler(NO_RULES, "[]");
        DesiredConfig old = reconciler.currentDocument(device(), OLD_AGENT);
        DesiredConfig wifi = reconciler.currentDocument(device(), WIFI_AGENT);
        assertNull(old.getWifiNetworks());
        assertTrue(wifi.getWifiNetworks().isEmpty());
        assertEquals(old.getRevision(), reconciler.currentRevision(device(), OLD_AGENT));
        assertEquals(wifi.getRevision(), reconciler.currentRevision(device(), WIFI_AGENT));
        assertNotEquals(old.getRevision(), wifi.getRevision());
        // A server update changes nothing for an agent without the capability.
        assertEquals(reconciler(NO_RULES).currentDocument(device(), OLD_AGENT).getRevision(), old.getRevision());
    }

    /** An agent that can't save the networks applies the rest, and never shows in sync. */
    @Test
    public void anAgentWithoutWifiNetworksIsNeverInSyncWithAConfigurationWithSome() {
        ConfigReconciler reconciler = reconciler(NO_RULES,
                "[{\"ssid\":\"Depot\",\"security\":\"wpa\",\"password\":\"depot-passphrase\",\"hidden\":true}]");
        DesiredConfig wifi = reconciler.currentDocument(device(), WIFI_AGENT);
        assertEquals("Depot", wifi.getWifiNetworks().get(0).getSsid());
        assertEquals("depot-passphrase", wifi.getWifiNetworks().get(0).getPassword());
        assertTrue(wifi.getWifiNetworks().get(0).isHidden());
        assertEquals(wifi.getRevision(), reconciler.currentRevision(device(), WIFI_AGENT));
        String sentToOldAgent = reconciler.currentDocument(device(), OLD_AGENT).getRevision();
        assertNotEquals(sentToOldAgent, reconciler.currentRevision(device(), OLD_AGENT));
    }
}
