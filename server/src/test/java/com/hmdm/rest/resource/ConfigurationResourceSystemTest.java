package com.hmdm.rest.resource;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.ws.rs.BadRequestException;
import java.util.ArrayList;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * PUT /configurations with a systemTimeZone nothing can set, or a systemScreenTimeout out of range, is a 400. The
 * legacy launcher's timeZone, manageTimeout and timeout are not checked: an upgraded configuration saves as it is.
 */
public class ConfigurationResourceSystemTest {

    @Before
    public void setUp() {
        SecurityContext.init(Fakes.user(5, 1, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static Configuration config(String zone, Integer timeout) {
        Configuration c = new Configuration();
        c.setId(3);
        c.setName("warehouse");
        c.setApplications(new ArrayList<>());
        c.setSystemTimeZone(zone);
        c.setSystemScreenTimeout(timeout);
        return c;
    }

    /** Refused with a 400 before anything is saved: no DAO is wired, so one that passes fails further on. */
    private static boolean passes(Configuration c) {
        try {
            new ConfigurationResource().updateConfiguration(c);
        } catch (BadRequestException e) {
            return false;
        } catch (RuntimeException pastTheCheck) {
            // expected
        }
        return true;
    }

    @Test
    public void anUnknownTimeZoneIsABadRequestThatSaysWhy() {
        assertEquals("systemTimeZone must be auto or a time zone id such as Europe/Oslo",
                Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(
                        config("Mars/Olympus", null))));
    }

    @Test
    public void aScreenTimeoutOutOfRangeIsABadRequestThatSaysWhy() {
        for (int seconds : new int[] {0, -1, 86401}) {
            assertEquals("systemScreenTimeout must be from 1 to 86400 seconds, or null",
                    Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(
                            config(null, seconds))));
        }
    }

    @Test
    public void validValuesAndNotManagedPassTheCheck() {
        Object[][] cases = {{"auto", 600}, {"Europe/Oslo", 1}, {null, 86400}, {null, null}, {"", null}, {"  ", 60}};
        for (Object[] c : cases) {
            assertTrue("refused: " + Arrays.toString(c), passes(config((String) c[0], (Integer) c[1])));
        }
    }

    @Test
    public void aTimeZoneIsSavedWithoutPaddingAndABlankOneAsNotManaged() {
        Configuration padded = config("  Europe/Oslo" + new String(new char[70]).replace('\0', ' '), null);
        assertTrue(passes(padded));
        assertEquals("Europe/Oslo", padded.getSystemTimeZone());
        Configuration blank = config(new String(new char[70]).replace('\0', ' '), null);
        assertTrue(passes(blank));
        assertNull(blank.getSystemTimeZone());
    }

    @Test
    public void legacyLauncherValuesAreNotChecked() {
        // Whatever the legacy launcher stored, an upgraded configuration still saves.
        Configuration c = config(null, null);
        c.setTimeZone("Mars/Olympus");
        c.setManageTimeout(true);
        c.setTimeout(0);
        assertTrue(passes(c));
    }
}
