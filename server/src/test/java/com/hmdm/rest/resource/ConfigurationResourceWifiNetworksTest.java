package com.hmdm.rest.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.rest.json.Response;
import org.junit.Test;

import javax.ws.rs.BadRequestException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

/** A configuration save checks its Wi-Fi networks and stores them as the server read them. */
public class ConfigurationResourceWifiNetworksTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static Configuration saving(String networks) throws Exception {
        Configuration c = new Configuration();
        if (networks != null) c.setWifiNetworks((ArrayNode) JSON.readTree(networks));
        return c;
    }

    @Test
    public void storesTheNetworksAsRead() throws Exception {
        Configuration c = saving("[{\"ssid\":\"Guest\",\"security\":\"open\",\"password\":\"\",\"note\":\"x\"},"
                + "{\"ssid\":\"Depot\",\"security\":\"wpa\",\"password\":\"depot-passphrase\",\"hidden\":true}]");
        ConfigurationResource.validateWifiNetworks(c);
        assertEquals("[{\"ssid\":\"Guest\",\"security\":\"open\",\"hidden\":false},"
                + "{\"ssid\":\"Depot\",\"security\":\"wpa\",\"password\":\"depot-passphrase\",\"hidden\":true}]",
                JSON.writeValueAsString(c.getWifiNetworks()));
    }

    @Test
    public void aSaveWithoutNetworksKeepsThemStored() throws Exception {
        Configuration c = saving(null);
        ConfigurationResource.validateWifiNetworks(c);
        assertNull(c.getWifiNetworks()); // the update's COALESCE keeps the stored ones
    }

    @Test
    public void refusesANetworkAndroidWouldRefuse() throws Exception {
        try {
            ConfigurationResource.validateWifiNetworks(saving("[{\"ssid\":\"Depot\",\"security\":\"wpa\",\"password\":\"short\"}]"));
            fail("taken");
        } catch (BadRequestException e) {
            // In the usual ERROR envelope, so the console shows why.
            Response body = (Response) e.getResponse().getEntity();
            assertEquals("ERROR wifiNetworks: a WPA password must be 8 to 63 printable ASCII characters, or 64 hex digits",
                    body.getStatus() + " " + body.getMessage());
        }
    }
}
