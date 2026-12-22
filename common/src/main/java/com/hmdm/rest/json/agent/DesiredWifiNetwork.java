/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.Getter;
import lombok.Setter;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A Wi-Fi network a configuration saves on its devices: an element of {@code configurations.wifiNetworks} and of
 * config.apply's {@code wifiNetworks} (protocol 1.13). The rules are the agent's (WifiNetworkWriter.problem): what
 * passes here, Android takes.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredWifiNetwork {
    public static final int MAX_NETWORKS = 50;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> SECURITY = new HashSet<String>(java.util.Arrays.asList("open", "wep", "wpa", "wpa3"));
    private static final Pattern PASSPHRASE = Pattern.compile("[ -~]{8,63}");
    private static final Pattern HEX_KEY = Pattern.compile("[0-9A-Fa-f]{64}");
    /** A 64- or 128-bit WEP key: 5 or 13 printable ASCII characters, or 10 or 26 hex digits. */
    private static final Pattern WEP_KEY = Pattern.compile("[ -~]{5}|[ -~]{13}|[0-9A-Fa-f]{10}|[0-9A-Fa-f]{26}");

    private String ssid;
    /** open, wep, wpa (WPA/WPA2 Personal) or wpa3 (WPA3 Personal, Android 11 or later). */
    private String security;
    /** None for an open network. */
    private String password;
    private boolean hidden;

    /** Why this network can't be saved on a device, or null when it can. */
    public String problem() {
        int bytes = ssid == null ? 0 : ssid.getBytes(StandardCharsets.UTF_8).length;
        if (bytes < 1 || bytes > 32) return "the network name must be 1 to 32 bytes";
        if (!SECURITY.contains(security)) return "security must be open, wep, wpa or wpa3";
        String pw = password == null ? "" : password;
        if ("open".equals(security)) return pw.isEmpty() ? null : "an open network takes no password";
        if ("wep".equals(security)) {
            return WEP_KEY.matcher(pw).matches() ? null
                    : "a WEP key must be 5 or 13 printable ASCII characters, or 10 or 26 hex digits";
        }
        if (PASSPHRASE.matcher(pw).matches() || ("wpa".equals(security) && HEX_KEY.matcher(pw).matches())) return null;
        return "wpa".equals(security) ? "a WPA password must be 8 to 63 printable ASCII characters, or 64 hex digits"
                : "a WPA3 password must be 8 to 63 printable ASCII characters";
    }

    /**
     * The networks in {@code json} (a configuration's wifiNetworks), checked: null for null.
     *
     * @throws IllegalArgumentException naming the first problem: a malformed or invalid network, a name used twice, or
     *                                  more than {@link #MAX_NETWORKS}
     */
    public static List<DesiredWifiNetwork> read(JsonNode json) {
        if (json == null || json.isNull()) return null;
        if (!json.isArray()) throw new IllegalArgumentException("wifiNetworks must be a list");
        if (json.size() > MAX_NETWORKS) throw new IllegalArgumentException("at most " + MAX_NETWORKS + " Wi-Fi networks");
        List<DesiredWifiNetwork> result = new ArrayList<DesiredWifiNetwork>();
        Set<String> names = new HashSet<String>();
        for (JsonNode element : json) {
            DesiredWifiNetwork n = of(element);
            String problem = n == null ? "a Wi-Fi network must be an object" : n.problem();
            if (problem == null && !names.add(n.ssid)) problem = "the network name " + n.ssid + " is used twice";
            if (problem != null) throw new IllegalArgumentException(problem);
            if (n.password != null && n.password.isEmpty()) n.password = null;
            result.add(n);
        }
        return result;
    }

    /**
     * A config.apply payload without its Wi-Fi networks' passwords, for the stored copy once the device has it, or
     * null when there is none to leave out (or the payload doesn't parse). The configuration keeps the passwords.
     */
    public static String withoutPasswords(String configApplyPayload) {
        if (configApplyPayload == null || !configApplyPayload.contains("\"password\"")) return null;
        try {
            JsonNode doc = MAPPER.readTree(configApplyPayload);
            boolean removed = false;
            for (JsonNode n : doc.path("wifiNetworks")) {
                if (n instanceof ObjectNode && ((ObjectNode) n).remove("password") != null) removed = true;
            }
            return removed ? MAPPER.writeValueAsString(doc) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static DesiredWifiNetwork of(JsonNode element) {
        if (element == null || !element.isObject()) return null;
        DesiredWifiNetwork n = new DesiredWifiNetwork();
        n.ssid = element.path("ssid").isTextual() ? element.get("ssid").asText() : null;
        n.security = element.path("security").isTextual() ? element.get("security").asText() : null;
        n.password = element.path("password").isTextual() ? element.get("password").asText() : null;
        n.hidden = element.path("hidden").asBoolean(false);
        return n;
    }
}
