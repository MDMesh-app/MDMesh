package com.mdmesh.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebKioskRulesTest {

    private val site = "https://example.com/start"

    @Test fun `the site's own pages, in any case and with its port, are on the site`() {
        assertTrue(WebKioskRules.sameSite(site, "https", "example.com", -1))
        assertTrue(WebKioskRules.sameSite(site, "HTTPS", "Example.COM", 443))
        assertTrue(WebKioskRules.sameSite("https://example.com:8443/", "https", "example.com", 8443))
    }

    @Test fun `another host, port or scheme is not`() {
        assertFalse(WebKioskRules.sameSite(site, "https", "example.org", -1))
        assertFalse(WebKioskRules.sameSite(site, "https", "login.example.com", -1))
        assertFalse(WebKioskRules.sameSite(site, "http", "example.com", -1))
        assertFalse(WebKioskRules.sameSite(site, "https", "example.com", 8443))
        assertFalse(WebKioskRules.sameSite("https://example.com:8443/", "https", "example.com", -1))
        assertFalse(WebKioskRules.sameSite(site, "intent", null, -1))
        assertFalse(WebKioskRules.sameSite(site, "https", "", -1))
    }
}
