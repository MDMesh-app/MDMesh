/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.util.KioskWebUrl;
import org.junit.Test;

import javax.ws.rs.BadRequestException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

/** PUT /configurations: the kiosk website is stored trimmed, and an address the agent can't use is refused with 400. */
public class ConfigurationResourceKioskWebUrlTest {

    private static Configuration withWebsite(String url) {
        Configuration c = new Configuration();
        c.setId(3);
        c.setName("warehouse");
        c.setKioskWebUrl(url);
        return c;
    }

    @Test
    public void anHttpAddressIsRefusedWithTheRuleAsTheMessage() {
        try {
            ConfigurationResource.validateKioskWebUrl(withWebsite("http://example.com/"));
            fail("an http website was saved");
        } catch (BadRequestException e) {
            assertEquals(400, e.getResponse().getStatus());
            com.hmdm.rest.json.Response body = (com.hmdm.rest.json.Response) e.getResponse().getEntity();
            assertEquals(KioskWebUrl.FORMAT_MESSAGE, body.getMessage());
        }
    }

    @Test
    public void aWebsiteIsStoredTrimmedAndABlankOneAsNone() {
        Configuration c = withWebsite("  https://example.com/start  ");
        ConfigurationResource.validateKioskWebUrl(c);
        assertEquals("https://example.com/start", c.getKioskWebUrl());

        Configuration blank = withWebsite("  ");
        ConfigurationResource.validateKioskWebUrl(blank);
        assertNull(blank.getKioskWebUrl());
    }
}
