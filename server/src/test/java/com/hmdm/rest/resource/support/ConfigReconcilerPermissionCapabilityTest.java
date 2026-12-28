package com.hmdm.rest.resource.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import com.hmdm.util.ConfigSections;
import com.hmdm.util.ConfigSyncState;
import com.hmdm.util.DesiredConfigBuilder;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** Ensures a pre-runtime-permissions agent cannot acknowledge a document section it never received. */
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
        return reconciler(rules, null);
    }

    private static ConfigReconciler reconciler(List<ManagedAppPermission> rules, AgentCommandDAO commands) {
        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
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
        assertEquals(Collections.singletonList("appPermissions"),
                ConfigReconciler.unsupportedSections(full, OLD_AGENT, applied));
        assertFalse("an agent that can apply them", ConfigReconciler.appPermissionsUnsupported(full, NEW_AGENT, applied));
        assertEquals(Collections.<String>emptyList(),
                ConfigReconciler.unsupportedSections(full, NEW_AGENT, applied));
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

    @Test
    public void retryNowReturnsSectionsUnsupportedForSingleOtherSectionAndMixedSections() {
        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        configuration.setConnectivityMode(DesiredConfigBuilder.CONNECTIVITY_ALWAYS_ON);
        Application app = new Application();
        app.setId(4);
        app.setPkg("org.example.camera");
        app.setAction(DesiredConfigBuilder.ACTION_INSTALL);
        List<ManagedAppPermission> rules = Collections.singletonList(denyCamera());

        ConfigSections.Section<?> gatedConnectivity = new ConfigSections.Section<>(
                "connectivity", "device.connectivityPolicy",
                DesiredConfig::getConnectivity, DesiredConfig::setConnectivity);
        ConfigSections.Section<?> gatedAppPermissions = new ConfigSections.Section<>(
                "appPermissions", DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY,
                DesiredConfig::getAppPermissions, DesiredConfig::setAppPermissions);

        ConfigReconciler probe = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), rules),
                null, Fakes.noExtensionPoints());
        DesiredConfig full = probe.statusDocument(device());

        // Single non-appPermissions section withheld (agent supports appPermissions, lacks connectivity capability)
        List<ConfigSections.Section<?>> singleOther = Collections.<ConfigSections.Section<?>>singletonList(gatedConnectivity);
        String appliedWithoutConnectivity = ConfigSections.revisionWithout(full, singleOther);
        ConfigReconciler singleReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), rules),
                deviceThatApplied("{\"device\":[\"configApply\"],\"appManagement\":[\"runtimePermissions\"]}",
                        appliedWithoutConnectivity),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.SECTIONS_UNSUPPORTED,
                singleReconciler.retryNow(device(), 1000L, Arrays.<ConfigSections.Section<?>>asList(
                        gatedConnectivity, gatedAppPermissions)));

        // Mixed [connectivity, appPermissions] both withheld
        List<ConfigSections.Section<?>> mixed = Arrays.<ConfigSections.Section<?>>asList(
                gatedConnectivity, gatedAppPermissions);
        String appliedWithoutBoth = ConfigSections.revisionWithout(full, mixed);
        ConfigReconciler mixedReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), rules),
                deviceThatApplied("{\"device\":[\"configApply\"]}", appliedWithoutBoth),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.SECTIONS_UNSUPPORTED,
                mixedReconciler.retryNow(device(), 1000L, mixed));
    }

    @Test
    public void systemUpdateWithheldThroughAllSectionsReportsUnsupportedAndSectionsUnsupportedRetry() {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode policies = mapper.createObjectNode();
        policies.putObject("systemUpdate")
                .put("policy", "windowed")
                .put("windowStart", 120)
                .put("windowEnd", 300);

        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        configuration.setPolicies(policies);
        Application app = new Application();
        app.setId(4);
        app.setPkg("org.example.camera");
        app.setAction(DesiredConfigBuilder.ACTION_INSTALL);

        ConfigReconciler probe = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                null, Fakes.noExtensionPoints());

        DesiredConfig full = probe.statusDocument(device());
        assertEquals("windowed", full.getSystemUpdate().getPolicy());

        DesiredConfig sentToOld = probe.currentDocument(device(), OLD_AGENT);
        assertNull("agents lacking policy.systemUpdatePolicy must not receive systemUpdate", sentToOld.getSystemUpdate());
        assertNotEquals(full.getRevision(), sentToOld.getRevision());

        String appliedWithoutSystemUpdate = sentToOld.getRevision();
        List<String> unsupported = ConfigReconciler.unsupportedSections(full, OLD_AGENT, appliedWithoutSystemUpdate);
        assertEquals(Collections.singletonList("systemUpdate"), unsupported);

        String currentStatusRev = probe.currentRevision(device(), OLD_AGENT);
        assertEquals(full.getRevision(), currentStatusRev);
        assertEquals(
                ConfigSyncState.State.SECTIONS_UNSUPPORTED,
                ConfigSyncState.classify(
                        7, false, true, unsupported, currentStatusRev,
                        appliedWithoutSystemUpdate, "done", null, false));

        ConfigReconciler oldReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied("{\"device\":[\"configApply\"]}", appliedWithoutSystemUpdate),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.SECTIONS_UNSUPPORTED, oldReconciler.retryNow(device(), 1000L));

        Set<String> capableTokens = new java.util.HashSet<String>(Arrays.asList(
                DesiredConfigBuilder.CAPABILITY,
                DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY,
                DesiredConfigBuilder.SYSTEM_UPDATE_CAPABILITY));
        DesiredConfig sentToCapable = probe.currentDocument(device(), capableTokens);
        assertEquals("windowed", sentToCapable.getSystemUpdate().getPolicy());
        assertEquals(full.getRevision(), sentToCapable.getRevision());
        assertEquals(Collections.<String>emptyList(),
                ConfigReconciler.unsupportedSections(full, capableTokens, full.getRevision()));

        ConfigReconciler capableReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied(
                        "{\"device\":[\"configApply\"],\"appManagement\":[\"runtimePermissions\"],\"policy\":[\"systemUpdatePolicy\"]}",
                        full.getRevision()),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.IN_SYNC, capableReconciler.retryNow(device(), 1000L));
    }

    @Test
    public void organizationWithheldWhenDeviceOrganizationCapabilityAbsentReportsUnsupported() {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode policies = mapper.createObjectNode();
        policies.putObject("organization")
                .put("name", "Acme Corp")
                .put("lockScreenInfo", "Property of Acme");

        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        configuration.setPolicies(policies);
        Application app = new Application();
        app.setId(4);
        app.setPkg("org.example.camera");
        app.setAction(DesiredConfigBuilder.ACTION_INSTALL);

        ConfigReconciler probe = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                null, Fakes.noExtensionPoints());

        DesiredConfig full = probe.statusDocument(device());
        assertEquals("Acme Corp", full.getOrganization().getName());
        assertEquals("Property of Acme", full.getOrganization().getLockScreenInfo());

        DesiredConfig sentToOld = probe.currentDocument(device(), OLD_AGENT);
        assertNull("agents lacking device.organization must not receive organization", sentToOld.getOrganization());
        assertNotEquals(full.getRevision(), sentToOld.getRevision());

        String appliedWithoutOrganization = sentToOld.getRevision();
        List<String> unsupported = ConfigReconciler.unsupportedSections(full, OLD_AGENT, appliedWithoutOrganization);
        assertEquals(Collections.singletonList("organization"), unsupported);

        String currentStatusRev = probe.currentRevision(device(), OLD_AGENT);
        assertEquals(full.getRevision(), currentStatusRev);
        assertEquals(
                ConfigSyncState.State.SECTIONS_UNSUPPORTED,
                ConfigSyncState.classify(
                        7, false, true, unsupported, currentStatusRev,
                        appliedWithoutOrganization, "done", null, false));

        ConfigReconciler oldReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied("{\"device\":[\"configApply\"]}", appliedWithoutOrganization),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.SECTIONS_UNSUPPORTED, oldReconciler.retryNow(device(), 1000L));

        Set<String> capableTokens = new java.util.HashSet<String>(Arrays.asList(
                DesiredConfigBuilder.CAPABILITY,
                DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY,
                DesiredConfigBuilder.ORGANIZATION_CAPABILITY));
        DesiredConfig sentToCapable = probe.currentDocument(device(), capableTokens);
        assertEquals("Acme Corp", sentToCapable.getOrganization().getName());
        assertEquals(full.getRevision(), sentToCapable.getRevision());
        assertEquals(Collections.<String>emptyList(),
                ConfigReconciler.unsupportedSections(full, capableTokens, full.getRevision()));

        ConfigReconciler capableReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied(
                        "{\"device\":[\"configApply\",\"organization\"],\"appManagement\":[\"runtimePermissions\"]}",
                        full.getRevision()),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.IN_SYNC, capableReconciler.retryNow(device(), 1000L));
    }

    @Test
    public void systemSettingsWithheldWhenCapabilityAbsentReportsUnsupportedAndSectionsUnsupportedRetry() {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode policies = mapper.createObjectNode();
        policies.putObject("system")
                .put("screenTimeout", 120)
                .put("keepScreenOn", true);

        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        configuration.setPolicies(policies);
        Application app = new Application();
        app.setId(4);
        app.setPkg("org.example.camera");
        app.setAction(DesiredConfigBuilder.ACTION_INSTALL);

        ConfigReconciler probe = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                null, Fakes.noExtensionPoints());

        DesiredConfig full = probe.statusDocument(device());
        assertEquals(Integer.valueOf(120), full.getSystem().getScreenTimeout());
        assertEquals(Boolean.TRUE, full.getSystem().getKeepScreenOn());

        DesiredConfig sentToOld = probe.currentDocument(device(), OLD_AGENT);
        assertNull("agents lacking policy.systemSettings must not receive system", sentToOld.getSystem());
        assertNotEquals(full.getRevision(), sentToOld.getRevision());

        String appliedWithoutSystem = sentToOld.getRevision();
        List<String> unsupported = ConfigReconciler.unsupportedSections(full, OLD_AGENT, appliedWithoutSystem);
        assertEquals(Collections.singletonList("system"), unsupported);

        String currentStatusRev = probe.currentRevision(device(), OLD_AGENT);
        assertEquals(full.getRevision(), currentStatusRev);
        assertEquals(
                ConfigSyncState.State.SECTIONS_UNSUPPORTED,
                ConfigSyncState.classify(
                        7, false, true, unsupported, currentStatusRev,
                        appliedWithoutSystem, "done", null, false));

        ConfigReconciler oldReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied("{\"device\":[\"configApply\"]}", appliedWithoutSystem),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.SECTIONS_UNSUPPORTED, oldReconciler.retryNow(device(), 1000L));

        Set<String> capableTokens = new java.util.HashSet<String>(Arrays.asList(
                DesiredConfigBuilder.CAPABILITY,
                DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY,
                DesiredConfigBuilder.SYSTEM_SETTINGS_CAPABILITY));
        DesiredConfig sentToCapable = probe.currentDocument(device(), capableTokens);
        assertEquals(Integer.valueOf(120), sentToCapable.getSystem().getScreenTimeout());
        assertEquals(full.getRevision(), sentToCapable.getRevision());
        assertEquals(Collections.<String>emptyList(),
                ConfigReconciler.unsupportedSections(full, capableTokens, full.getRevision()));

        ConfigReconciler capableReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied(
                        "{\"device\":[\"configApply\"],\"appManagement\":[\"runtimePermissions\"],\"policy\":[\"systemSettings\"]}",
                        full.getRevision()),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.IN_SYNC, capableReconciler.retryNow(device(), 1000L));
    }

    @Test
    public void passwordPolicyWithheldThroughAllSectionsReportsUnsupportedAndSectionsUnsupportedRetry() {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode policies = mapper.createObjectNode();
        policies.putObject("passwordPolicy")
                .put("complexity", "medium")
                .put("maxTimeToLockSec", 120);

        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        configuration.setPolicies(policies);
        Application app = new Application();
        app.setId(4);
        app.setPkg("org.example.camera");
        app.setAction(DesiredConfigBuilder.ACTION_INSTALL);

        ConfigReconciler probe = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                null, Fakes.noExtensionPoints());

        DesiredConfig full = probe.statusDocument(device());
        assertEquals("medium", full.getPasswordPolicy().getComplexity());

        DesiredConfig sentToOld = probe.currentDocument(device(), OLD_AGENT);
        assertNull("agents lacking policy.password must not receive passwordPolicy", sentToOld.getPasswordPolicy());
        assertNotEquals(full.getRevision(), sentToOld.getRevision());

        String appliedWithoutPassword = sentToOld.getRevision();
        List<String> unsupported = ConfigReconciler.unsupportedSections(full, OLD_AGENT, appliedWithoutPassword);
        assertEquals(Collections.singletonList("passwordPolicy"), unsupported);

        String currentStatusRev = probe.currentRevision(device(), OLD_AGENT);
        assertEquals(full.getRevision(), currentStatusRev);
        assertEquals(
                ConfigSyncState.State.SECTIONS_UNSUPPORTED,
                ConfigSyncState.classify(
                        7, false, true, unsupported, currentStatusRev,
                        appliedWithoutPassword, "done", null, false));

        ConfigReconciler oldReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied("{\"device\":[\"configApply\"]}", appliedWithoutPassword),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.SECTIONS_UNSUPPORTED, oldReconciler.retryNow(device(), 1000L));

        Set<String> capableTokens = new java.util.HashSet<String>(Arrays.asList(
                DesiredConfigBuilder.CAPABILITY,
                DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY,
                DesiredConfigBuilder.PASSWORD_POLICY_CAPABILITY));
        DesiredConfig sentToCapable = probe.currentDocument(device(), capableTokens);
        assertEquals("medium", sentToCapable.getPasswordPolicy().getComplexity());
        assertEquals(full.getRevision(), sentToCapable.getRevision());
        assertEquals(Collections.<String>emptyList(),
                ConfigReconciler.unsupportedSections(full, capableTokens, full.getRevision()));

        ConfigReconciler capableReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied(
                        "{\"device\":[\"configApply\"],\"appManagement\":[\"runtimePermissions\"],\"policy\":[\"password\"]}",
                        full.getRevision()),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.IN_SYNC, capableReconciler.retryNow(device(), 1000L));
    }

    @Test
    public void privateDnsWithheldThroughAllSectionsReportsUnsupportedAndSectionsUnsupportedRetry() {
        ObjectMapper mapper = new ObjectMapper();
        ObjectNode policies = mapper.createObjectNode();
        policies.putObject("privateDns")
                .put("mode", "hostname")
                .put("host", "dns.quad9.net")
                .put("lock", true);

        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        configuration.setPolicies(policies);
        Application app = new Application();
        app.setId(4);
        app.setPkg("org.example.camera");
        app.setAction(DesiredConfigBuilder.ACTION_INSTALL);

        ConfigReconciler probe = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                null, Fakes.noExtensionPoints());

        DesiredConfig full = probe.statusDocument(device());
        assertEquals("hostname", full.getPrivateDns().getMode());
        assertEquals("dns.quad9.net", full.getPrivateDns().getHost());

        DesiredConfig sentToOld = probe.currentDocument(device(), OLD_AGENT);
        assertNull("agents lacking network.privateDns must not receive privateDns", sentToOld.getPrivateDns());
        assertNotEquals(full.getRevision(), sentToOld.getRevision());

        String appliedWithoutPrivateDns = sentToOld.getRevision();
        List<String> unsupported = ConfigReconciler.unsupportedSections(full, OLD_AGENT, appliedWithoutPrivateDns);
        assertEquals(Collections.singletonList("privateDns"), unsupported);

        String currentStatusRev = probe.currentRevision(device(), OLD_AGENT);
        assertEquals(full.getRevision(), currentStatusRev);
        assertEquals(
                ConfigSyncState.State.SECTIONS_UNSUPPORTED,
                ConfigSyncState.classify(
                        7, false, true, unsupported, currentStatusRev,
                        appliedWithoutPrivateDns, "done", null, false));

        ConfigReconciler oldReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied("{\"device\":[\"configApply\"]}", appliedWithoutPrivateDns),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.SECTIONS_UNSUPPORTED, oldReconciler.retryNow(device(), 1000L));

        Set<String> capableTokens = new java.util.HashSet<String>(Arrays.asList(
                DesiredConfigBuilder.CAPABILITY,
                DesiredConfigBuilder.APP_PERMISSIONS_CAPABILITY,
                DesiredConfigBuilder.PRIVATE_DNS_CAPABILITY));
        DesiredConfig sentToCapable = probe.currentDocument(device(), capableTokens);
        assertEquals("hostname", sentToCapable.getPrivateDns().getMode());
        assertEquals(full.getRevision(), sentToCapable.getRevision());
        assertEquals(Collections.<String>emptyList(),
                ConfigReconciler.unsupportedSections(full, capableTokens, full.getRevision()));

        ConfigReconciler capableReconciler = new ConfigReconciler(
                new FakeUnsecureDAO(configuration, Collections.singletonList(app), Collections.<ManagedAppPermission>emptyList()),
                deviceThatApplied(
                        "{\"device\":[\"configApply\"],\"appManagement\":[\"runtimePermissions\"],\"network\":[\"privateDns\"]}",
                        full.getRevision()),
                Fakes.noExtensionPoints());
        assertEquals(ConfigReconciler.Retry.IN_SYNC, capableReconciler.retryNow(device(), 1000L));
    }
}
