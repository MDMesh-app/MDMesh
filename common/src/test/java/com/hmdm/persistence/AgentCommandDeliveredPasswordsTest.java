package com.hmdm.persistence;

import com.hmdm.persistence.domain.AgentCommand;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.hmdm.persistence.AgentCommandKioskGenerationTest.command;
import static com.hmdm.persistence.AgentCommandKioskGenerationTest.dao;
import static org.junit.Assert.assertEquals;

/** A delivered config.apply's stored copy leaves out its Wi-Fi passwords, in the claim's own commit. */
public class AgentCommandDeliveredPasswordsTest {
    private static final String WITH_PASSWORD =
            "{\"revision\":\"r1\",\"wifiNetworks\":[{\"ssid\":\"Office\",\"security\":\"wpa\",\"password\":\"correct horse\"}]}";

    @Test
    public void theClaimStoresAConfigApplyWithoutItsWifiPasswordsAndReturnsThemForTheDevice() {
        List<String> calls = new ArrayList<>();
        AgentCommand claimed = dao(calls, new ArrayList<>(), true, WITH_PASSWORD)
                .claimForDelivery(command("config.apply"), 1L);
        assertEquals(WITH_PASSWORD, claimed.getPayload());
        assertEquals(Arrays.asList("state.advance:d",
                "command.replacePayload:{\"revision\":\"r1\",\"wifiNetworks\":[{\"ssid\":\"Office\",\"security\":\"wpa\"}]}"),
                calls);
    }

    @Test
    public void aConfigApplyWithoutWifiPasswordsOrAnotherCommandIsStoredAsItIs() {
        List<String> calls = new ArrayList<>();
        dao(calls, new ArrayList<>(), true, "{\"revision\":\"r1\"}").claimForDelivery(command("config.apply"), 1L);
        dao(calls, new ArrayList<>(), true, WITH_PASSWORD).claimForDelivery(command("device.lock"), 1L);
        assertEquals(Collections.singletonList("state.advance:d"), calls);
    }

    @Test
    public void aCommandAnotherCheckInClaimedIsLeftAlone() {
        List<String> calls = new ArrayList<>();
        dao(calls, new ArrayList<>(), false, WITH_PASSWORD).claimForDelivery(command("config.apply"), 1L);
        assertEquals(Collections.emptyList(), calls);
    }
}
