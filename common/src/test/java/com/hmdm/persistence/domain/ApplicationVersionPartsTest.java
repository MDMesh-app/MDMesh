package com.hmdm.persistence.domain;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ApplicationVersionPartsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    public void copiesPartsFromApplication() {
        Application a = new Application();
        a.setParts("[{\"url\":\"http://x/base.apk\",\"sha256\":\"aa\"}]");
        assertEquals(a.getParts(), new ApplicationVersion(a).getParts());
    }
    @Test
    public void nullPartsStaysNull() {
        assertNull(new ApplicationVersion(new Application()).getParts());
    }
    /** An admin-supplied hex SHA-256 for an external URL is stored in the apkHash form QR provisioning uses. */
    @Test
    public void storesASuppliedSha256AsApkHash() {
        Application a = new Application();
        a.setSha256("BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD");
        assertEquals("ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0=", new ApplicationVersion(a).getApkHash());
        a.setSha256("not-a-hash");
        assertNull(new ApplicationVersion(a).getApkHash());
        assertNull(new ApplicationVersion(new Application()).getApkHash());
    }

    @Test
    public void tracksWhetherPartsWasExplicitlyProvidedInJson() throws Exception {
        ApplicationVersion omitted = JSON.readValue("{\"id\":1,\"version\":\"1.0\"}", ApplicationVersion.class);
        assertFalse(omitted.isPartsSet());
        assertNull(omitted.getParts());

        ApplicationVersion explicitNull = JSON.readValue(
                "{\"id\":1,\"version\":\"1.0\",\"parts\":null}", ApplicationVersion.class);
        assertTrue(explicitNull.isPartsSet());
        assertNull(explicitNull.getParts());

        ApplicationVersion explicitEmpty = JSON.readValue(
                "{\"id\":1,\"version\":\"1.0\",\"parts\":\"\"}", ApplicationVersion.class);
        assertTrue(explicitEmpty.isPartsSet());
        assertEquals("", explicitEmpty.getParts());

        ApplicationVersion explicitArray = JSON.readValue(
                "{\"id\":1,\"version\":\"1.0\",\"parts\":\"[{\\\"url\\\":\\\"https://x/a.apk\\\"}]\"}",
                ApplicationVersion.class);
        assertTrue(explicitArray.isPartsSet());
        assertFalse(JSON.writeValueAsString(explicitArray).contains("partsSet"));
    }
}
