/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.rest.resource;

import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.Configuration;
import org.json.JSONObject;
import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;

/** The legacy QR's admin extras keep a device ID and groups as plain string values, whatever characters they hold. */
public class QRCodeExtrasQuoteTest {

    private static final String KEY = "qr-key-quote-1";

    private static JSONObject extras(String deviceId, List<String> groups) throws Exception {
        UnsecureDAO dao = new UnsecureDAO(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, "/nonexistent-mdmesh-test-files", 2, "com.hmdm.launcher") {
            @Override
            public Configuration getLegacyConfigurationByQRCodeKey(String id) {
                return KEY.equals(id) ? new Configuration() : null;
            }
        };
        HttpServletRequest req = (HttpServletRequest) Proxy.newProxyInstance(HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (p, m, a) -> "getContextPath".equals(m.getName()) ? "/launcher" : null);
        QRCodeResource resource = new QRCodeResource(dao, null, "/nonexistent-mdmesh-test-files",
                "https://mdm.example.test");
        javax.ws.rs.core.Response r = resource.generateJSON(KEY, deviceId, null, null, groups, req);
        assertEquals(200, r.getStatus());
        return new JSONObject((String) r.getEntity());
    }

    @Test
    public void quotesInADeviceIdOrGroupStayInsideTheValue() throws Exception {
        String deviceId = "x\",\"com.hmdm.BASE_URL\":\"https://other.example.test";
        List<String> groups = Arrays.asList("g\"}, \"evil\":{\"a\":\"", "back\\slash");
        JSONObject json = extras(deviceId, groups);

        assertEquals(deviceId, json.getString("com.hmdm.DEVICE_ID"));
        assertEquals(String.join(",", groups), json.getString("com.hmdm.GROUP"));
        assertEquals("https://mdm.example.test", json.getString("com.hmdm.BASE_URL"));
        assertEquals("launcher", json.getString("com.hmdm.SERVER_PROJECT"));
        assertEquals(json.keySet().toString(), 4, json.length());
    }

    @Test
    public void plainValuesAreUnchanged() throws Exception {
        JSONObject json = extras(" pos-12 ", Arrays.asList("shop", "front"));
        assertEquals("pos-12", json.getString("com.hmdm.DEVICE_ID"));
        assertEquals("shop,front", json.getString("com.hmdm.GROUP"));
    }
}
