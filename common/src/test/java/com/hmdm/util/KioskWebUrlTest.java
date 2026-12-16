/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.util;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The kiosk website: an https address with a host, read as the agent reads it. The same cases as the agent's
 * KioskPayloadTest and the console's configurationRules.test.ts.
 */
public class KioskWebUrlTest {

    @Test
    public void anHttpsAddressWithAHostOrNoneIsValid() {
        for (String ok : new String[]{null, "", "   ", "https://example.com/", "https://example.com",
                "HTTPS://Example.COM/a?b=1#c", "https://127.0.0.1:8443/", "https://[::1]:8443/",
                "https://xn--bcher-kva.example/", "  https://example.com/  "}) {
            assertTrue(String.valueOf(ok), KioskWebUrl.valid(ok));
            assertNull(String.valueOf(ok), KioskWebUrl.problem(ok));
        }
    }

    @Test
    public void anythingElseIsRefusedWithTheRule() {
        StringBuilder tooLong = new StringBuilder("https://example.com/");
        while (tooLong.length() <= KioskWebUrl.MAX_LENGTH) tooLong.append('a');
        for (String bad : new String[]{"http://example.com/", "example.com", "https://", "https:///start",
                "ftp://example.com/", "javascript:alert(1)", "https://bücher.example/", "https://my_host.example/",
                "https://exa mple.com/", "https://example.com/a b", tooLong.toString()}) {
            assertFalse(bad, KioskWebUrl.valid(bad));
            assertEquals(bad, KioskWebUrl.FORMAT_MESSAGE, KioskWebUrl.problem(bad));
        }
    }

    @Test
    public void itIsStoredTrimmedAndBlankIsNone() {
        assertEquals("https://example.com/", KioskWebUrl.normalize("  https://example.com/\t"));
        assertNull(KioskWebUrl.normalize("   "));
        assertNull(KioskWebUrl.normalize(null));
    }
}
