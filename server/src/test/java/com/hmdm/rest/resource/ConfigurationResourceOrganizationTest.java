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

/** PUT /configurations with an organization field longer than Android shows is a 400, before anything is saved. */
public class ConfigurationResourceOrganizationTest {

    @Before
    public void setUp() {
        SecurityContext.init(Fakes.user(5, 1, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    private static Configuration config() {
        Configuration c = new Configuration();
        c.setId(3);
        c.setName("warehouse");
        c.setApplications(new ArrayList<>());
        return c;
    }

    private static String chars(int n) {
        return new String(new char[n]).replace('\0', 'a');
    }

    @Test
    public void aTooLongNameSupportMessageOrLockScreenTextIsABadRequestThatSaysWhy() {
        Configuration name = config();
        name.setOrganizationName(chars(101));
        assertEquals("organizationName must be at most 100 characters",
                Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(name)));
        Configuration message = config();
        message.setOrganizationSupportMessage(chars(201));
        assertEquals("organizationSupportMessage must be at most 200 characters",
                Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(message)));
        Configuration lock = config();
        lock.setOrganizationLockScreenInfo(chars(201));
        assertEquals("organizationLockScreenInfo must be at most 200 characters",
                Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(lock)));
    }

    @Test
    public void theLimitsThemselvesPassTheCheck() {
        Configuration c = config();
        c.setOrganizationName(chars(100));
        c.setOrganizationSupportMessage(chars(200));
        c.setOrganizationLockScreenInfo(chars(200));
        try {
            // No DAO is wired, so a value that passes fails further on, past the check.
            new ConfigurationResource().updateConfiguration(c);
        } catch (BadRequestException e) {
            fail("a field at its limit was refused");
        } catch (RuntimeException pastTheCheck) {
            // expected
        }
    }
}
