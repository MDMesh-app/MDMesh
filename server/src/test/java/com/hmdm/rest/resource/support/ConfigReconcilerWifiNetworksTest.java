package com.hmdm.rest.resource.support;

import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.ManagedAppPermission;
import com.hmdm.persistence.domain.WifiNetwork;
import com.hmdm.persistence.mapper.CommonMapper;
import com.hmdm.rest.json.agent.DesiredConfig;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import com.hmdm.util.DesiredConfigBuilder;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** The wifiNetworks section: absent unless the configuration manages it, and sent only to an agent that applies it. */
public class ConfigReconcilerWifiNetworksTest {
    private static final class FakeUnsecureDAO extends UnsecureDAO {
        final Configuration configuration;
        final List<WifiNetwork> networks;

        FakeUnsecureDAO(Configuration configuration, List<WifiNetwork> networks) {
            super(null, null, null, new FakeMapper<>(CommonMapper.class).mapper, null, null, null, null, null, null,
                    null, null, null, null, "/tmp", 0, "com.mdmesh.agent");
            this.configuration = configuration;
            this.networks = networks;
        }

        @Override public Configuration getConfigurationById(Integer id) { return configuration; }
        @Override public List<Application> getPlainConfigurationAppsOptimized(Integer id) { return Collections.emptyList(); }
        @Override public List<ManagedAppPermission> getManagedAppPermissions(Integer id) { return null; }
        @Override public List<WifiNetwork> getWifiNetworks(Integer id) { return networks; }
    }

    private static WifiNetwork network(String ssid, String security, String password, boolean hidden) {
        WifiNetwork n = new WifiNetwork();
        n.setSsid(ssid); n.setSecurity(security); n.setPassword(password); n.setHidden(hidden);
        return n;
    }

    private static ConfigReconciler reconciler(Boolean managed, WifiNetwork... networks) {
        Configuration configuration = new Configuration();
        configuration.setId(7);
        configuration.setCustomerId(1);
        configuration.setWifiNetworksManaged(managed);
        return new ConfigReconciler(new FakeUnsecureDAO(configuration, Arrays.asList(networks)), null,
                Fakes.noExtensionPoints());
    }

    private static Device device() {
        Device device = new Device(); device.setConfigurationId(7);
        return device;
    }

    private static final Set<String> OLD_AGENT = Collections.singleton(DesiredConfigBuilder.CAPABILITY);
    private static final Set<String> NEW_AGENT = new HashSet<String>(Arrays.asList(
            DesiredConfigBuilder.CAPABILITY, DesiredConfigBuilder.WIFI_NETWORKS_CAPABILITY));

    @Test
    public void notManagedLeavesTheSectionAndTheRevisionAsTheyWere() {
        DesiredConfig doc = reconciler(null, network("Net", "wpa2", "correct-horse", false)).currentDocument(device(), NEW_AGENT);
        assertNull(doc.getWifiNetworks());
        assertEquals(doc.getRevision(), reconciler(false).currentDocument(device(), NEW_AGENT).getRevision());
        assertFalse(DesiredConfigBuilder.canonicalJson(doc).contains("wifiNetworks"));
    }

    @Test
    public void managedSendsTheNetworksBySsidAndAnOpenOneHasNoPassword() {
        DesiredConfig doc = reconciler(true, network("Zone", "wpa3", "correct-horse", true),
                network("Guest", "open", "left-over", false)).currentDocument(device(), NEW_AGENT);
        assertEquals("Guest", doc.getWifiNetworks().get(0).getSsid());
        assertNull(doc.getWifiNetworks().get(0).getPassword());
        assertNull(doc.getWifiNetworks().get(0).getHidden());
        assertEquals("wpa3", doc.getWifiNetworks().get(1).getSecurity());
        assertEquals(Boolean.TRUE, doc.getWifiNetworks().get(1).getHidden());
    }

    @Test
    public void managedWithoutNetworksSendsAnEmptyList() {
        DesiredConfig doc = reconciler(true).currentDocument(device(), NEW_AGENT);
        assertTrue(doc.getWifiNetworks().isEmpty());
    }

    @Test
    public void anOlderAgentGetsTheDocumentWithoutTheNetworks() {
        ConfigReconciler reconciler = reconciler(true, network("Net", "wpa2", "correct-horse", false));
        DesiredConfig old = reconciler.currentDocument(device(), OLD_AGENT);
        assertNull(old.getWifiNetworks());
        assertNotEquals(old.getRevision(), reconciler.currentDocument(device(), NEW_AGENT).getRevision());
        // It never applied them, so it never shows in sync.
        assertEquals(reconciler.currentDocument(device(), NEW_AGENT).getRevision(),
                reconciler.currentRevision(device(), OLD_AGENT));
    }

    @Test
    public void anOlderAgentIsInSyncWithAnEmptyList() {
        ConfigReconciler reconciler = reconciler(true);
        String sent = reconciler.currentDocument(device(), OLD_AGENT).getRevision();
        assertEquals(sent, reconciler.currentRevision(device(), OLD_AGENT));
    }
}
