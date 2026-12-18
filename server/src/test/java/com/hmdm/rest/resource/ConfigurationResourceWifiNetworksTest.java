package com.hmdm.rest.resource;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.WifiNetwork;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/** PUT /configurations: wifiNetworks are checked before anything is saved, and a refusal never repeats a password. */
public class ConfigurationResourceWifiNetworksTest {

    @Before
    public void setUp() {
        SecurityContext.init(Fakes.user(5, 1, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static WifiNetwork network(String ssid, String security, String password) {
        WifiNetwork n = new WifiNetwork();
        n.setSsid(ssid);
        n.setSecurity(security);
        n.setPassword(password);
        return n;
    }

    private static String pad(String unit, int times) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < times; i++) sb.append(unit);
        return sb.toString();
    }

    private static Configuration with(WifiNetwork... networks) {
        Configuration c = new Configuration();
        c.setId(3);
        c.setName("warehouse");
        c.setWifiNetworksManaged(true);
        c.setWifiNetworks(networks == null ? null : new ArrayList<>(Arrays.asList(networks)));
        return c;
    }

    private static void refused(String messageStart, WifiNetwork... networks) {
        String message = Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(with(networks)));
        assertTrue(message, message.startsWith(messageStart));
        for (WifiNetwork n : networks) if (n != null && n.getPassword() != null) assertFalse(message.contains(n.getPassword()));
    }

    @Test
    public void aSaveWithoutTheListKeepsWhatIsStored() {
        Configuration c = with((WifiNetwork[]) null);
        ConfigurationResource.validateWifiNetworks(c);
        assertNull(c.getWifiNetworks());
    }

    @Test
    public void validNetworksPassAndAnOpenOneKeepsNoPassword() {
        Configuration c = with(network("Warehouse-5G", "wpa2", "correct-horse"), network("Guest", "open", "left-over"),
                network("Sae", "wpa3", "12345678"));
        ConfigurationResource.validateWifiNetworks(c);
        assertNull(c.getWifiNetworks().get(1).getPassword());
    }

    @Test
    public void aMalformedNetworkIsABadRequest() {
        refused("a Wi-Fi network needs a name", network("", "open", null));
        refused("a Wi-Fi network needs a name", network(null, "open", null));
        refused("a Wi-Fi network needs a name", network(pad("a", ConfigurationResource.MAX_SSID_BYTES + 1), "open", null));
        refused("a Wi-Fi network needs a name", network(pad("\u00e5", 17), "open", null));
        refused("a Wi-Fi network needs a name", network("Same", "open", null), network("Same", "open", null));
        refused("the security of a Wi-Fi network", network("Net", "wep", "secret-pass"));
        refused("the security of a Wi-Fi network", network("Net", null, null));
        refused("the password of the Wi-Fi network Net", network("Net", "wpa2", "short"));
        refused("the password of the Wi-Fi network Net", network("Net", "wpa3", null));
        refused("the password of the Wi-Fi network Net", network("Net", "wpa2", pad("x", 64)));
    }

    @Test
    public void aCopyKeepsTheNetworks() {
        Configuration copy = with(network("Warehouse-5G", "wpa2", "correct-horse")).newCopy();
        assertTrue(copy.getWifiNetworksManaged());
        assertTrue(copy.getWifiNetworks().size() == 1);
    }
}
