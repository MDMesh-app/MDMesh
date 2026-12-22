package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** A configuration's Wi-Fi networks pass only what the agent (WifiNetworkWriter.problem) and Android take. */
public class DesiredWifiNetworkTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static List<DesiredWifiNetwork> read(String json) throws Exception {
        return DesiredWifiNetwork.read(JSON.readTree(json));
    }

    private static String refusal(String json) throws Exception {
        try {
            read(json);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        fail(json + " was taken");
        return null;
    }

    private static String network(String ssid, String security, String password) {
        return "{\"ssid\":\"" + ssid + "\",\"security\":\"" + security + "\""
                + (password == null ? "" : ",\"password\":\"" + password + "\"") + "}";
    }

    @Test
    public void takesWhatTheAgentTakes() throws Exception {
        String hex = new String(new char[32]).replace("\0", "aB");
        List<DesiredWifiNetwork> n = read("[" + network("Office", "wpa", "12345678") + ","
                + network("Hex", "wpa", hex) + "," + network("Guest", "open", "") + ","
                + network("Safe", "wpa3", "x x x x ~") + "," + network("éééééééé"
                + "éééééééé", "open", null) + "," + network("Old", "wep", "abcde") + ","
                + network("OldHex", "wep", "0123456789abcdef0123456789") + "]");
        assertEquals(7, n.size());
        assertNull(n.get(2).getPassword()); // an open network's empty password is none
        assertFalse(n.get(0).isHidden());
        assertTrue(read("[{\"ssid\":\"H\",\"security\":\"open\",\"hidden\":true,\"extra\":1}]").get(0).isHidden());
        assertNull(DesiredWifiNetwork.read(null));
        assertTrue(read("[]").isEmpty());
    }

    @Test
    public void refusesWithTheFirstProblem() throws Exception {
        String hex = new String(new char[32]).replace("\0", "aB");
        assertEquals("the network name must be 1 to 32 bytes", refusal("[" + network("", "open", null) + "]"));
        assertEquals("the network name must be 1 to 32 bytes", refusal("[" + network(
                new String(new char[17]).replace("\0", "é"), "open", null) + "]"));
        assertEquals("security must be open, wep, wpa or wpa3", refusal("[" + network("A", "eap", "12345678") + "]"));
        assertTrue(refusal("[" + network("A", "wep", "12345678") + "]").startsWith("a WEP key"));
        assertTrue(refusal("[" + network("A", "wep", null) + "]").startsWith("a WEP key"));
        assertEquals("an open network takes no password", refusal("[" + network("A", "open", "secret12") + "]"));
        assertTrue(refusal("[" + network("A", "wpa", "short") + "]").startsWith("a WPA password"));
        assertTrue(refusal("[" + network("A", "wpa", "pässword") + "]").startsWith("a WPA password"));
        assertTrue(refusal("[" + network("A", "wpa3", hex) + "]").startsWith("a WPA3 password"));
        assertEquals("the network name A is used twice",
                refusal("[" + network("A", "open", null) + "," + network("A", "wpa", "12345678") + "]"));
        assertEquals("a Wi-Fi network must be an object", refusal("[\"A\"]"));
        assertEquals("wifiNetworks must be a list", refusal("{}"));
        StringBuilder many = new StringBuilder("[");
        for (int i = 0; i <= DesiredWifiNetwork.MAX_NETWORKS; i++) many.append(i == 0 ? "" : ",").append(network("N" + i, "open", null));
        assertEquals("at most 50 Wi-Fi networks", refusal(many.append("]").toString()));
    }

    @Test
    public void aDeliveredConfigApplyKeepsEverythingButTheWifiPasswords() {
        String payload = "{\"revision\":\"r7\",\"kiosk\":{\"password\":\"1234\"},\"wifiNetworks\":["
                + network("Office", "wpa", "correct horse") + "," + network("Guest", "open", null) + "]}";
        assertEquals("{\"revision\":\"r7\",\"kiosk\":{\"password\":\"1234\"},\"wifiNetworks\":["
                + "{\"ssid\":\"Office\",\"security\":\"wpa\"},{\"ssid\":\"Guest\",\"security\":\"open\"}]}",
                DesiredWifiNetwork.withoutPasswords(payload));
        // Nothing to leave out: the stored copy stays as it is.
        assertNull(DesiredWifiNetwork.withoutPasswords("{\"revision\":\"r7\",\"wifiNetworks\":[" + network("Guest", "open", null) + "]}"));
        assertNull(DesiredWifiNetwork.withoutPasswords("{\"revision\":\"r7\",\"kiosk\":{\"password\":\"1234\"}}"));
        assertNull(DesiredWifiNetwork.withoutPasswords("{\"password\": not json"));
        assertNull(DesiredWifiNetwork.withoutPasswords(null));
    }
}
