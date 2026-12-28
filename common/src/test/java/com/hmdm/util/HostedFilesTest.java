/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.util;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HostedFilesTest {

    @Test
    public void acceptsWellFormedHttpAndHttpsUrlsIncludingSpacesInPathOrQuery() {
        assertTrue(HostedFiles.isHttpUrl("http://example.com"));
        assertTrue(HostedFiles.isHttpUrl("https://example.com:8443/files/app.apk?v=1#top"));
        assertTrue(HostedFiles.isHttpUrl("HTTPS://cdn.example.com/a b.png"));
        assertTrue(HostedFiles.isHttpUrl("  http://[2001:db8::1]:8080/a b?q=c d  "));
    }

    @Test
    public void rejectsMissingHostNonHttpSchemesControlCharsAndAuthorityWhitespace() {
        for (String bad : new String[]{
                null,
                "",
                "   ",
                "http://",
                "https:///path",
                "http://:8080/path",
                "javascript:alert(1)",
                "data:text/html,<script>",
                "file:///etc/passwd",
                "ftp://example.com/file.apk",
                "https://exa mple.com/app.apk",
                "https://example.com\t/app.apk",
                "https://example.com/app.apk\r\nX-Injected: 1",
                "https://example.com/app\u0000.apk",
                "https://example.com/app\u007F.apk"
        }) {
            assertFalse("expected false for: " + bad, HostedFiles.isHttpUrl(bad));
        }
    }
}
