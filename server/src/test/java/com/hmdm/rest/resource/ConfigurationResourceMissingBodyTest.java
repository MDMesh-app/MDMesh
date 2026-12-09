package com.hmdm.rest.resource;

import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** PUT /configurations without a body is a 400, not a null-pointer 500. */
public class ConfigurationResourceMissingBodyTest {

    @Before
    public void setUp() {
        SecurityContext.init(Fakes.user(5, 1, "configurations"));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void aMissingBodyIsABadRequestThatSaysSo() {
        assertEquals("a configuration is required",
                Fakes.badRequestMessage(() -> new ConfigurationResource().updateConfiguration(null)));
    }
}
