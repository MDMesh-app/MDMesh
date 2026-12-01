/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** The legacy QR takes a configuration's Extra QR parameters as one JSON object, or as members without the braces. */
public class QRCodeQrParametersTest {

    private static final String LOCALE = "android.app.extra.PROVISIONING_LOCALE";
    private static final String OFFLINE = "android.app.extra.PROVISIONING_ALLOW_OFFLINE";

    /** The QR's JSON object with these parameters in it, as generateQRCode builds it around them. */
    private static JSONObject qr(String qrParameters) {
        return new JSONObject("{\n\"first\":1,\n" + QRCodeResource.qrParametersMembers(qrParameters) + "\"last\": {}}\n");
    }

    @Test
    public void takesOneJsonObjectAsTheConsoleStoresIt() {
        JSONObject json = qr("{\n  \"" + LOCALE + "\": \"fr_FR\",\n  \"" + OFFLINE + "\": true\n}");
        assertEquals("fr_FR", json.getString(LOCALE));
        assertEquals(true, json.getBoolean(OFFLINE));
        assertEquals(4, json.length());
    }

    @Test
    public void takesMembersWithoutBracesWithOrWithoutATrailingComma() {
        assertEquals("fr_FR", qr("\"" + LOCALE + "\": \"fr_FR\"").getString(LOCALE));
        assertEquals("fr_FR", qr(" \"" + LOCALE + "\": \"fr_FR\",\n").getString(LOCALE));
    }

    @Test
    public void takesAnObjectTheConsoleReadsDespiteOddSpacesAroundIt() {
        assertEquals("fr_FR", qr("\uFEFF{\"" + LOCALE + "\": \"fr_FR\"}\u00A0\n").getString(LOCALE));
        assertEquals("fr_FR", qr("\u3000{\"" + LOCALE + "\": \"fr_FR\",\n}\u2003\u202F").getString(LOCALE));
        String spaces = new String(new char[50_000]).replace('\0', ' ');
        assertEquals("fr_FR", qr("{\"" + LOCALE + "\":" + spaces + "\"fr_FR\"}").getString(LOCALE));
    }

    @Test
    public void keepsWhatIsNotJsonInsideTheBraces() {
        // The console reads this as "not one JSON object" too: no reading of the same text gives two answers.
        assertEquals("\u00A0\"a\":1\u00A0,\n", QRCodeResource.qrParametersMembers("{\u00A0\"a\":1\u00A0}"));
    }

    @Test
    public void addsNothingWithoutParameters() {
        assertEquals("", QRCodeResource.qrParametersMembers(null));
        assertEquals("", QRCodeResource.qrParametersMembers("  "));
        assertEquals("", QRCodeResource.qrParametersMembers("{ }"));
        assertEquals(2, qr("{}").length());
    }
}
