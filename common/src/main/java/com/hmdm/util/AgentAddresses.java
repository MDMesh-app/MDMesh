/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import com.google.common.net.InetAddresses;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * <p>The addresses devices may use to reach this server (the {@code AGENT_ADDRESSES} setting): {@code BASE_URL}'s
 * origin first, then the listed ones, at most {@link #MAX} in all. Each is an origin, {@code scheme://host[:port]},
 * written as the agent writes it ({@code ServerUrls} in agent-android), so both sides compare the same text. The
 * shared cases are in {@code proto/vectors/server-addresses.json}.</p>
 *
 * <p>Host names are ASCII only: an international name is written in its {@code xn--} form.</p>
 */
public final class AgentAddresses {

    /** The most addresses an install may have, {@code BASE_URL}'s included. */
    public static final int MAX = 3;

    private final List<String> origins;

    private AgentAddresses(List<String> origins) {
        this.origins = Collections.unmodifiableList(origins);
    }

    /**
     * The install's addresses from the {@code AGENT_ADDRESSES} setting (comma-separated; blanks around an entry and
     * empty entries are ignored) and {@code BASE_URL}. A {@code BASE_URL} that isn't an address is left out with a
     * warning, so it alone never stops the server.
     *
     * @throws IllegalArgumentException when a listed entry isn't an http(s) address, or there are more than
     *                                  {@link #MAX} addresses in all; the server then refuses to start
     */
    public static AgentAddresses parse(String setting, String baseUrl) {
        Set<String> all = new LinkedHashSet<>();
        String base = origin(baseUrl);
        if (base != null) {
            all.add(base);
        } else {
            LoggerFactory.getLogger(AgentAddresses.class).warn("base.url is not an http(s) address; devices can't "
                    + "be given it as an agent address");
        }
        for (String entry : (setting == null ? "" : setting).split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) continue;
            String origin = origin(trimmed);
            if (origin == null) {
                boolean ascii = trimmed.chars().allMatch(c -> c < 0x80);
                throw new IllegalArgumentException("AGENT_ADDRESSES: \"" + trimmed + "\" is not an http(s) address"
                        + (ascii ? "" : " (write international names in their xn-- form)"));
            }
            all.add(origin);
        }
        if (all.size() > MAX) {
            throw new IllegalArgumentException("AGENT_ADDRESSES: " + all.size() + " addresses in all, "
                    + "at most " + MAX + " are allowed");
        }
        return new AgentAddresses(new ArrayList<>(all));
    }

    /** The addresses, {@code BASE_URL}'s first. */
    public List<String> list() {
        return origins;
    }

    /** Whether {@code origin} is one of the addresses, exactly as written (it isn't normalised first). */
    public boolean contains(String origin) {
        return origins.contains(origin);
    }

    /**
     * The origin of {@code raw}, {@code scheme://host[:port]} with the default port left out, or null when it isn't an
     * http(s) address with an ASCII host. No scheme means https. The scheme and host are lower-cased; an IP address
     * is written in its canonical form, an IPv6 one in brackets.
     */
    public static String origin(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.isEmpty()) return null;
        URI uri;
        try {
            uri = new URI(s.contains("://") ? s : "https://" + s);
        } catch (URISyntaxException e) {
            return null;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        int defaultPort = scheme.equals("https") ? 443 : scheme.equals("http") ? 80 : -1;
        String host = uri.getHost();
        // An IPv6 zone id (%) means nothing in an address a device dials, and Guava would resolve it below.
        boolean plain = host != null && host.chars().allMatch(c -> c > ' ' && c < 0x7f && c != '%');
        if (defaultPort < 0 || !plain) return null;
        // java.net.URI takes any number as a port; the agent (OkHttp) takes 1-65535.
        if (uri.getPort() == 0 || uri.getPort() > 65535) return null;
        if (InetAddresses.isUriInetAddress(host)) {
            host = InetAddresses.toAddrString(InetAddresses.forUriString(host));
            if (host.contains(":")) host = "[" + host + "]";
        } else {
            host = host.toLowerCase(Locale.ROOT);
        }
        int port = uri.getPort();
        return port < 0 || port == defaultPort ? scheme + "://" + host : scheme + "://" + host + ":" + port;
    }
}
