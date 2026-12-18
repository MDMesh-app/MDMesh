package com.hmdm.rest.resource;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.ws.rs.BadRequestException;
import java.util.ArrayList;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/** PUT /configurations with a time zone nothing can set, or a switched-on screen timeout out of range, is a 400. */
public class ConfigurationResourceSystemTest {

    @Before
    public void setUp() {
        SecurityContext.init(Fakes.user(5, 1, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static Configuration config(String zone, Boolean manageTimeout, Integer timeout) {
        Configuration c = new Configuration();
        c.setId(3);
        c.setName("warehouse");
        c.setApplications(new ArrayList<>());
        c.setTimeZone(zone);
        c.setManageTimeout(manageTimeout);
        c.setTimeout(timeout);
        return c;
    }

    @Test
    public void anUnknownTimeZoneIsABadRequestThatSaysWhy() {
        assertEquals("timeZone must be auto or a time zone id such as Europe/Oslo",
                Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(
                        config("Mars/Olympus", null, null))));
    }

    @Test
    public void aManagedTimeoutOutOfRangeIsABadRequestThatSaysWhy() {
        assertEquals("timeout must be from 1 to 86400 seconds while manageTimeout is on",
                Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(
                        config(null, true, 0))));
        assertEquals("timeout must be from 1 to 86400 seconds while manageTimeout is on",
                Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(
                        config(null, true, null))));
    }

    @Test
    public void validValuesAndAnUnmanagedTimeoutPassTheCheck() {
        Object[][] cases = {
                {"auto", true, 600}, {"Europe/Oslo", false, 0}, {null, null, null}, {"", false, 60}, {"  ", null, 60},
        };
        for (Object[] c : cases) {
            try {
                // No DAO is wired, so a configuration that passes fails further on, past the check.
                new ConfigurationResource().updateConfiguration(config((String) c[0], (Boolean) c[1], (Integer) c[2]));
            } catch (BadRequestException e) {
                fail("refused: " + java.util.Arrays.toString(c));
            } catch (RuntimeException pastTheCheck) {
                // expected
            }
        }
    }
}
