/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import com.hmdm.persistence.ValidationException;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

public class InputValidationTest {

    private static final String HEX_64 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    private static void expectKey(String expectedKey, Runnable action) {
        try {
            action.run();
            fail("expected ValidationException(" + expectedKey + ")");
        } catch (ValidationException e) {
            assertEquals(expectedKey, e.getErrorKey());
        }
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    @Test
    public void requireNonBlankTrimsAndChecksCodePoints() {
        assertEquals("hello", InputValidation.requireNonBlank("  hello  ", 5, "k.empty", "k.long"));
        expectKey("k.empty", () -> InputValidation.requireNonBlank(null, 10, "k.empty", "k.long"));
        expectKey("k.empty", () -> InputValidation.requireNonBlank("   \t\n ", 10, "k.empty", "k.long"));
        expectKey("k.long", () -> InputValidation.requireNonBlank("123456", 5, "k.empty", "k.long"));
        // Supplementary code points count as 1 character each, matching PostgreSQL VARCHAR(n).
        String fiveEmoji = "\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00\uD83D\uDE00";
        assertEquals(fiveEmoji, InputValidation.requireNonBlank(fiveEmoji, 5, "k.empty", "k.long"));
        expectKey("k.long", () -> InputValidation.requireNonBlank(fiveEmoji + "a", 5, "k.empty", "k.long"));
    }

    @Test
    public void requireNonBlankSpacesTrimmedPreservesTabsAndNewlines() {
        assertEquals("Kiosk\t", InputValidation.requireNonBlankSpacesTrimmed("  Kiosk\t  ", 100, "k.empty", "k.long"));
        assertEquals("Kiosk \n", InputValidation.requireNonBlankSpacesTrimmed("Kiosk \n ", 100, "k.empty", "k.long"));
        expectKey("k.empty", () -> InputValidation.requireNonBlankSpacesTrimmed("   ", 100, "k.empty", "k.long"));
        expectKey("k.long", () -> InputValidation.requireNonBlankSpacesTrimmed(repeat('x', 101), 100, "k.empty", "k.long"));
    }

    @Test
    public void requireNoControlCharsRejectsControlCharactersAndBoundsLength() {
        assertEquals("1.2.3-rc1", InputValidation.requireNoControlChars(" 1.2.3-rc1 ", 50, "k.empty", "k.long", "k.inv"));
        expectKey("k.empty", () -> InputValidation.requireNoControlChars("", 50, "k.empty", "k.long", "k.inv"));
        expectKey("k.inv", () -> InputValidation.requireNoControlChars("1.0\n2.0", 50, "k.empty", "k.long", "k.inv"));
        expectKey("k.inv", () -> InputValidation.requireNoControlChars("1.0\u0000", 50, "k.empty", "k.long", "k.inv"));
        expectKey("k.inv", () -> InputValidation.requireNoControlChars("1.0\u007F", 50, "k.empty", "k.long", "k.inv"));
        expectKey("k.long", () -> InputValidation.requireNoControlChars(repeat('1', 51), 50, "k.empty", "k.long", "k.inv"));
    }

    @Test
    public void optionalBoundedAllowsNullAndEnforcesCap() {
        assertNull(InputValidation.optionalBounded(null, 10, "k.long"));
        assertEquals("abc", InputValidation.optionalBounded("abc", 3, "k.long"));
        expectKey("k.long", () -> InputValidation.optionalBounded("abcd", 3, "k.long"));
    }

    @Test
    public void httpUrlValidatorsAcceptHttpAndRejectDangerousSchemes() {
        assertEquals("https://cdn.example.com/a b.apk",
                InputValidation.requireHttpUrl("  https://cdn.example.com/a b.apk  ", 500, "k.url"));
        assertNull(InputValidation.optionalHttpUrl(null, 500, "k.url"));
        assertNull(InputValidation.optionalHttpUrl("   ", 500, "k.url"));
        assertEquals("http://example.com/app",
                InputValidation.optionalHttpUrl("http://example.com/app", 500, "k.url"));

        for (String bad : new String[]{
                null, "", "   ",
                "javascript:alert(1)",
                "file:///etc/passwd",
                "ftp://example.com/a.apk",
                "http://",
                "https://bad host.example.com/a.apk",
                "https://example.com/a\r\nb"
        }) {
            expectKey("k.url", () -> InputValidation.requireHttpUrl(bad, 500, "k.url"));
        }
        expectKey("k.url", () -> InputValidation.requireHttpUrl(
                "https://example.com/" + repeat('a', 500), 500, "k.url"));
    }

    @Test
    public void androidPackageValidationRespectsSystemFrameworkFlag() {
        assertEquals("com.mdmesh.agent", InputValidation.requireAndroidPackage(" com.mdmesh.agent ", 100, false, "k.pkg"));
        assertEquals("com.example.app_1.sub", InputValidation.requireAndroidPackage("com.example.app_1.sub", 100, false, "k.pkg"));
        assertEquals("android", InputValidation.requireAndroidPackage("android", 100, true, "k.pkg"));

        expectKey("k.pkg", () -> InputValidation.requireAndroidPackage("android", 100, false, "k.pkg"));
        for (String bad : new String[]{
                null, "", "single", "com.1bad.app", "com.example.app; --", "com..example", ".com.example",
                "com.example." + repeat('a', 100)
        }) {
            expectKey("k.pkg", () -> InputValidation.requireAndroidPackage(bad, 100, false, "k.pkg"));
        }
    }

    @Test
    public void optionalEmailAllowsBlankAndLocalhost() {
        assertNull(InputValidation.optionalEmail(null, 50, "k.email"));
        assertEquals("", InputValidation.optionalEmail("   ", 50, "k.email"));
        assertEquals("admin@localhost", InputValidation.optionalEmail(" admin@localhost ", 50, "k.email"));
        assertEquals("ops@LOCALHOST", InputValidation.optionalEmail("ops@LOCALHOST", 50, "k.email"));
        assertEquals("user+tag@example.co.uk", InputValidation.optionalEmail("user+tag@example.co.uk", 50, "k.email"));

        for (String bad : new String[]{
                "not-an-email",
                "a@b",
                "a@b.c",
                "a b@example.com",
                "a@example.com\n",
                repeat('a', 40) + "@example.com"
        }) {
            expectKey("k.email", () -> InputValidation.optionalEmail(bad, 50, "k.email"));
        }
    }

    @Test
    public void optionalSha256Requires64HexWhenNonBlank() {
        assertNull(InputValidation.optionalSha256(null, "k.sha"));
        assertNull(InputValidation.optionalSha256("   ", "k.sha"));
        assertEquals(HEX_64, InputValidation.optionalSha256(" " + HEX_64 + " ", "k.sha"));
        expectKey("k.sha", () -> InputValidation.optionalSha256(HEX_64.substring(0, 63), "k.sha"));
        expectKey("k.sha", () -> InputValidation.optionalSha256(HEX_64.substring(0, 63) + "z", "k.sha"));
    }

    @Test
    public void optionalPartsValidatesSplitBundleArray() {
        assertNull(InputValidation.optionalParts(null, "k.parts", "k.url", "k.sha"));
        assertNull(InputValidation.optionalParts("   ", "k.parts", "k.url", "k.sha"));

        String valid = "[{\"url\":\"https://mdm.example.com/files/base.apk\",\"sha256\":\"" + HEX_64 + "\",\"name\":\"base.apk\"},"
                + "{\"url\":\"https://mdm.example.com/files/split.apk\"}]";
        assertEquals(valid, InputValidation.optionalParts(" " + valid + " ", "k.parts", "k.url", "k.sha"));

        for (String badStructure : new String[]{
                "not json",
                "{}",
                "[]",
                "[123]",
                "[{\"url\":\"https://mdm.example.com/base.apk\",\"name\":42}]",
                "[{\"url\":\"https://mdm.example.com/base.apk\",\"name\":\"bad\\nname\"}]"
        }) {
            expectKey("k.parts", () -> InputValidation.optionalParts(badStructure, "k.parts", "k.url", "k.sha"));
        }

        for (String badUrl : new String[]{
                "[{\"sha256\":\"" + HEX_64 + "\"}]",
                "[{\"url\":\"javascript:alert(1)\",\"sha256\":\"" + HEX_64 + "\"}]",
                "[{\"url\":123}]"
        }) {
            expectKey("k.url", () -> InputValidation.optionalParts(badUrl, "k.parts", "k.url", "k.sha"));
        }

        for (String badSha : new String[]{
                "[{\"url\":\"https://mdm.example.com/base.apk\",\"sha256\":\"" + HEX_64.substring(0, 43) + "\"}]",
                "[{\"url\":\"https://mdm.example.com/base.apk\",\"sha256\":12345}]"
        }) {
            expectKey("k.sha", () -> InputValidation.optionalParts(badSha, "k.parts", "k.url", "k.sha"));
        }
    }

    @Test
    public void requirePositiveIntAcceptsStrictlyPositiveOnly() {
        assertEquals(1, InputValidation.requirePositiveInt(1, "k.pos"));
        assertEquals(42, InputValidation.requirePositiveInt(42, "k.pos"));
        expectKey("k.pos", () -> InputValidation.requirePositiveInt(null, "k.pos"));
        expectKey("k.pos", () -> InputValidation.requirePositiveInt(0, "k.pos"));
        expectKey("k.pos", () -> InputValidation.requirePositiveInt(-5, "k.pos"));
    }

    @Test
    public void wifiSecurityTypeAndHhMmEnforceAllowlists() {
        assertNull(InputValidation.optionalWifiSecurityType(null, "k.wifi"));
        assertNull(InputValidation.optionalWifiSecurityType(" ", "k.wifi"));
        for (String ok : new String[]{"NONE", "WPA", "WEP", "EAP"}) {
            assertEquals(ok, InputValidation.optionalWifiSecurityType(ok, "k.wifi"));
        }
        for (String bad : new String[]{"wpa", "WPA2", "OPEN", "WPA; DROP TABLE"}) {
            expectKey("k.wifi", () -> InputValidation.optionalWifiSecurityType(bad, "k.wifi"));
        }

        assertNull(InputValidation.optionalHhMm(null, "k.time"));
        assertNull(InputValidation.optionalHhMm("", "k.time"));
        assertEquals("00:00", InputValidation.optionalHhMm("00:00", "k.time"));
        assertEquals("23:59", InputValidation.optionalHhMm(" 23:59 ", "k.time"));
        for (String bad : new String[]{"24:00", "12:60", "9:00", "12:5", "noon"}) {
            expectKey("k.time", () -> InputValidation.optionalHhMm(bad, "k.time"));
        }
    }

    @Test
    public void normalizeQrParametersMatchesProvisioningRules() {
        assertNull(InputValidation.normalizeQrParameters(null, "k.qr"));
        assertNull(InputValidation.normalizeQrParameters("   \uFEFF\u00A0 ", "k.qr"));
        assertNull(InputValidation.normalizeQrParameters("{}", "k.qr"));
        assertNull(InputValidation.normalizeQrParameters("{ }", "k.qr"));

        assertEquals("{\"android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED\":true}",
                InputValidation.normalizeQrParameters(
                        "\"android.app.extra.PROVISIONING_LEAVE_ALL_SYSTEM_APPS_ENABLED\": true,", "k.qr"));
        assertEquals("{\"a\":1,\"b\":\"two\"}",
                InputValidation.normalizeQrParameters("{\"a\": 1, \"b\": \"two\",}", "k.qr"));

        for (String bad : new String[]{
                "not json",
                "[]",
                "[1, 2]",
                "\"just a string\"",
                "{\"a\":1} {\"b\":2}",
                "{\"n\":9007199254740992}",
                "{\"n\":1e20}",
                "{\"n\":1e400}",
                "{\"a\":\"" + repeat('x', InputValidation.MAX_QR_PARAMETERS) + "\"}"
        }) {
            expectKey("k.qr", () -> InputValidation.normalizeQrParameters(bad, "k.qr"));
        }
    }
}
