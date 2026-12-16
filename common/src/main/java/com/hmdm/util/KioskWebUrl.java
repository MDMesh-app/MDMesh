/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */
package com.hmdm.util;

import java.net.URI;
import java.net.URISyntaxException;

/**
 * <p>The website a kiosk shows ({@code kiosk.webUrl}, protocol 1.13): an https address with a host. The agent reads
 * it with the same {@link URI} rule and runs the kiosk's apps for an address it can't read, so the server refuses
 * one here rather than send a kiosk that quietly isn't the website. That rule also refuses a host in Unicode (send
 * its {@code xn--} form) or with an underscore.</p>
 *
 * <p>https only: the agent's web view loads no plain http, and a kiosk device signed in to a site should not send
 * that session in the clear.</p>
 */
public final class KioskWebUrl {

    public static final int MAX_LENGTH = 2048;

    /** Why a save was refused, as the console shows it. */
    public static final String FORMAT_MESSAGE = "The kiosk website must be an https address with a host name, such as "
            + "https://example.com/, at most " + MAX_LENGTH + " characters.";

    private KioskWebUrl() {
    }

    /** The address as stored and sent: without spaces at either end, and null when there is none. */
    public static String normalize(String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    /** No address (an app kiosk), or an https address with a host, within {@value #MAX_LENGTH} characters. */
    public static boolean valid(String url) {
        String u = normalize(url);
        if (u == null) return true;
        if (u.length() > MAX_LENGTH) return false;
        try {
            URI uri = new URI(u);
            return "https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && !uri.getHost().isEmpty();
        } catch (URISyntaxException e) {
            return false;
        }
    }

    /** Why a configuration may not be saved with {@code url}, or null when it may. */
    public static String problem(String url) {
        return valid(url) ? null : FORMAT_MESSAGE;
    }
}
