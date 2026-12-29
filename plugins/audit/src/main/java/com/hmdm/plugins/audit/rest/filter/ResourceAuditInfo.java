/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modified by the MDMesh contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.plugins.audit.rest.filter;

import javax.servlet.FilterChain;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * <p>An enumeration over the resources which are targets for audit tracking.</p>
 *
 * @author isv
 */
public enum ResourceAuditInfo {
    LOGIN("POST", "/rest/public/auth/login", true, "plugin.audit.action.user.login", true, true),
    JWT_LOGIN("POST", "/rest/public/jwt/login", true, "plugin.audit.action.jwt.login", true, false),
    UPDATE_DEVICE("PUT", "/rest/private/devices", true, "plugin.audit.action.update.device", AuditBody.DEVICE, true),
    REMOVE_DEVICE("DELETE", "/rest/private/devices", false, "plugin.audit.action.remove.device", true, true),
    // The console deletes devices, one or many, through this: the body names the device IDs.
    REMOVE_DEVICES("POST", "/rest/private/devices/deleteBulk", true, "plugin.audit.action.remove.device", AuditBody.DEVICE, true),
    // Device bulk regroup, app settings/notify, and description updates: metadata-only (no request body captured).
    // Jersey binds @PathParam("id") Integer via Integer.valueOf, which accepts optional sign and Unicode digits.
    GROUP_DEVICES("POST", "/rest/private/devices/groupBulk", true, "plugin.audit.action.device.bulk.group", PayloadMode.METADATA_ONLY, true),
    NOTIFY_DEVICE_APP_SETTINGS("POST", Pattern.compile("/rest/private/devices/[+-]?\\p{javaDigit}+/applicationSettings/notify/?"), "plugin.audit.action.device.app.settings.notify", PayloadMode.METADATA_ONLY, true),
    UPDATE_DEVICE_APP_SETTINGS("POST", Pattern.compile("/rest/private/devices/[+-]?\\p{javaDigit}+/applicationSettings/?"), "plugin.audit.action.device.app.settings", PayloadMode.METADATA_ONLY, true),
    UPDATE_DEVICE_DESCRIPTION("POST", Pattern.compile("/rest/private/devices/[+-]?\\p{javaDigit}+/description/?"), "plugin.audit.action.device.description", PayloadMode.METADATA_ONLY, true),
    UPDATE_CONFIG("PUT", "/rest/private/configurations", true, "plugin.audit.action.update.configuration", AuditBody.CONFIGURATION, true),
    COPY_CONFIG("PUT", "/rest/private/configurations/copy", true, "plugin.audit.action.copy.configuration", AuditBody.CONFIGURATION, true),
    REMOVE_CONFIG("DELETE", "/rest/private/configurations", false, "plugin.audit.action.remove.configuration", true, true),
    UPDATE_APP("PUT", "/rest/private/applications/android", true, "plugin.audit.action.update.application", true, true),
    UPDATE_WEBAPP("PUT", "/rest/private/applications/web", true, "plugin.audit.action.update.webapp", true, true),
    // Before REMOVE_APP, whose prefix also matches a version's URI: the first rule that matches is the one recorded.
    REMOVE_APP_VERSION("DELETE", "/rest/private/applications/versions", false, "plugin.audit.action.remove.version", true, true),
    REMOVE_APP("DELETE", "/rest/private/applications", false, "plugin.audit.action.remove.application", true, true),
    UPDATE_APP_VERSION("PUT", "/rest/private/applications/versions", true, "plugin.audit.action.update.version", true, true),
    REMOVE_FILE("POST", "/rest/private/web-ui-files/remove", true, "plugin.audit.action.remove.file", true, true),
    UPDATE_APP_CONFIG("POST", "/rest/private/applications/configurations", true, "plugin.audit.action.update.app.config", true, true),
    UPDATE_VERSION_CONFIG("POST", "/rest/private/applications/version/configurations", true, "plugin.audit.action.version.config", true, true),
    UPDATE_DESIGN("POST", "/rest/private/settings/design", true, "plugin.audit.action.update.design", true, true),
    UPDATE_USERROLES("POST", "/rest/private/settings/userRoles", false, "plugin.audit.action.update.user.roles", true, true),
    UPDATE_LANGUAGE("POST", "/rest/private/settings/lang", true, "plugin.audit.action.update.language", true, true),
    UPDATE_PLUGINS("POST", "/rest/plugin/main/private/disabled", true, "plugin.audit.action.update.plugins", true, true),
    UPDATE_USER("PUT", "/rest/private/users", true, "plugin.audit.action.update.user", true, true),
    UPDATE_USER_DETAILS("PUT", "/rest/private/users/details", true, "plugin.audit.action.update.user.details", true, true),
    SUPERADMIN_PASSWORD("PUT", "/rest/private/users/superadmin/password", true, "plugin.audit.action.password.superadmin", true, true),
    UPDATE_CUSTOMER("PUT", "/rest/private/customers", true, "plugin.audit.action.update.customer", true, true),
    REMOVE_CUSTOMER("DELETE", "/rest/private/customers", false, "plugin.audit.action.remove.customer", true, true),
    REMOVE_USER("DELETE", "/rest/private/users", false, "plugin.audit.action.remove.user", true, true),
    // The record names the admin who signed in as the account (ResourceAuditor.IMPERSONATIONS); the URI names the account.
    IMPERSONATE_USER("POST", Pattern.compile("/rest/private/users/impersonate/[^/]+/?"), "plugin.audit.action.impersonate.user", true, false, true),
    IMPERSONATE_CUSTOMER("POST", Pattern.compile("/rest/private/customers/impersonate/[^/]+/?"), "plugin.audit.action.impersonate.customer", true, false, true),
    // No body: it holds the reset token and the new password. The resource names the account (UserCredentials.REQUEST_LOGIN).
    PASSWORD_RESET_BY_LINK("POST", "/rest/public/passwordReset/reset", true, "plugin.audit.action.password.reset.link", false, true),
    UPDATE_ROLE("PUT", "/rest/private/roles", true, "plugin.audit.action.update.role", true, true),
    REMOVE_ROLE("DELETE", "/rest/private/roles", false, "plugin.audit.action.remove.role", true, true),
    UPDATE_GROUP("PUT", "/rest/private/groups", true, "plugin.audit.action.update.group", true, true),
    REMOVE_GROUP("DELETE", "/rest/private/groups", false, "plugin.audit.action.remove.group", true, true),
    PASSWORD_CHANGED("PUT", "/rest/private/users/current", true, "plugin.audit.action.password.changed", true, true),
    DEVICE_COMMAND("POST", Pattern.compile("/rest/private/agent/v1/devices/[^/]+/commands/?"), "plugin.audit.action.device.command", true, true, true),
    CANCEL_DEVICE_COMMAND("POST", Pattern.compile("/rest/private/agent/v1/devices/[^/]+/commands/\\d+/cancel/?"), "plugin.audit.action.device.command.cancel", true, false, true),
    BULK_DEVICE_COMMAND("POST", Pattern.compile("/rest/private/agent/v1/bulk/commands/?"), "plugin.audit.action.device.bulk.command", true, true, true),
    SYNC_DEVICE_APPS("POST", Pattern.compile("/rest/private/agent/v1/devices/[^/]+/syncApps/?"), "plugin.audit.action.device.sync.apps", true, false, true),
    RETRY_DEVICE_CONFIG("POST", Pattern.compile("/rest/private/agent/v1/devices/[^/]+/retryConfig/?"), "plugin.audit.action.device.retry.config", true, false, true),
    SYNC_DEVICE("POST", Pattern.compile("/rest/private/agent/v1/devices/[^/]+/sync/?"), "plugin.audit.action.device.sync", PayloadMode.METADATA_ONLY, true),
    BULK_SYNC_DEVICES("POST", "/rest/private/agent/v1/bulk/sync", true, "plugin.audit.action.device.bulk.sync", PayloadMode.METADATA_ONLY, true),
    // The request (configuration, devices, validity) is saved; the response, which holds the code, never is.
    MINT_ENROLL_TOKEN("POST", "/rest/private/agent/v1/token", true, "plugin.audit.action.enroll.token.mint", true, true),
    REVOKE_ENROLL_TOKENS("POST", "/rest/private/agent/v1/token/revoke-all", true, "plugin.audit.action.enroll.token.revoke.all", false, true),
    // An agent rollout installs a new agent on devices. Starting one keeps the request: the agent (version, package,
    // version code, SHA-256) and the canary devices. Promoting and stopping it keep the URI, which names the rollout.
    START_AGENT_ROLLOUT("POST", "/rest/private/agent/v1/rollout", true, "plugin.audit.action.agent.rollout.start", true, true),
    PROMOTE_AGENT_ROLLOUT("POST", Pattern.compile("/rest/private/agent/v1/rollout/[^/]+/promote/?"), "plugin.audit.action.agent.rollout.promote", true, false, true),
    CANCEL_AGENT_ROLLOUT("POST", Pattern.compile("/rest/private/agent/v1/rollout/[^/]+/cancel/?"), "plugin.audit.action.agent.rollout.cancel", true, false, true);

    /**
     * <p>Method for the REST resource to track audit log for.</p>
     */
    private final String method;

    /**
     * <p>An URI for the REST resource to track audit log for.</p>
     */
    private final String uri;

    /**
     * <p>A flag indicating if exact match for the resource URI is required in order to have the incoming request get
     * audited.</p>
     */
    private final boolean uriExactMatch;

    /**
     * <p>A pattern the whole resource URI must match, for URIs with a path parameter in the middle (a device ID).
     * When set, it replaces {@link #uri} and {@link #uriExactMatch}.</p>
     */
    private final Pattern uriPattern;

    /**
     * <p>A key in message resource bundle referring to description of action mapped to audited request.</p>
     */
    private final String auditLogAction;

    /**
     * <p>How much of the HTTP request an audit rule stores in {@code payload}.</p>
     */
    enum PayloadMode {
        /** Neither request metadata nor request body is stored ({@code payload} stays {@code null}). */
        NONE,
        /** Only request metadata (method, URI, User-Agent) is stored; the request body is never read or stored. */
        METADATA_ONLY,
        /** Request metadata and the masked request body ({@link AuditBody}) are stored. */
        BODY
    }

    /**
     * <p>How much of the incoming request is stored in the audit record's {@code payload} field.</p>
     */
    private final PayloadMode payloadMode;

    /** <p>How the request body is stored when {@link #payloadMode} is {@link PayloadMode#BODY}: every body is masked one way or another.</p> */
    private final AuditBody body;

    /**
     * <p>A flag indicating if response is in Headwind MDM standard format and should be checked for errors.</p>
     */
    private final boolean checkResponse;

    /**
     * <p>Constructs new <code>ResourceAuditInfo</code> instance. This implementation does nothing.</p>
     */
    ResourceAuditInfo(String method, String uri, boolean uriExactMatch, String auditLogAction, boolean payload, boolean checkResponse) {
        this.method = method;
        this.uri = uri;
        this.uriExactMatch = uriExactMatch;
        this.uriPattern = null;
        this.auditLogAction = auditLogAction;
        this.payloadMode = payload ? PayloadMode.BODY : PayloadMode.NONE;
        this.body = payload ? AuditBody.MASKED : null;
        this.checkResponse = checkResponse;
    }

    /**
     * <p>Constructs new <code>ResourceAuditInfo</code> instance with an explicit {@link PayloadMode} (typically
     * {@link PayloadMode#METADATA_ONLY}, which never reads or stores the request body).</p>
     */
    ResourceAuditInfo(String method, String uri, boolean uriExactMatch, String auditLogAction, PayloadMode payloadMode,
                      boolean checkResponse) {
        this.method = method;
        this.uri = uri;
        this.uriExactMatch = uriExactMatch;
        this.uriPattern = null;
        this.auditLogAction = auditLogAction;
        this.payloadMode = payloadMode;
        this.body = payloadMode == PayloadMode.BODY ? AuditBody.MASKED : null;
        this.checkResponse = checkResponse;
    }

    /**
     * <p>Constructs new <code>ResourceAuditInfo</code> instance whose request body is stored the given way.</p>
     */
    ResourceAuditInfo(String method, String uri, boolean uriExactMatch, String auditLogAction, AuditBody body,
                      boolean checkResponse) {
        this.method = method;
        this.uri = uri;
        this.uriExactMatch = uriExactMatch;
        this.uriPattern = null;
        this.auditLogAction = auditLogAction;
        this.payloadMode = PayloadMode.BODY;
        this.body = body;
        this.checkResponse = checkResponse;
    }

    /**
     * <p>Constructs new <code>ResourceAuditInfo</code> instance matching the request URI against a pattern.</p>
     */
    ResourceAuditInfo(String method, Pattern uriPattern, String auditLogAction, boolean payload,
                      boolean maskCommandPayload, boolean checkResponse) {
        this.method = method;
        this.uri = null;
        this.uriExactMatch = false;
        this.uriPattern = uriPattern;
        this.auditLogAction = auditLogAction;
        this.payloadMode = payload ? PayloadMode.BODY : PayloadMode.NONE;
        this.body = payload ? (maskCommandPayload ? AuditBody.COMMAND : AuditBody.MASKED) : null;
        this.checkResponse = checkResponse;
    }

    /**
     * <p>Constructs new <code>ResourceAuditInfo</code> instance matching a URI pattern with an explicit
     * {@link PayloadMode} (typically {@link PayloadMode#METADATA_ONLY}).</p>
     */
    ResourceAuditInfo(String method, Pattern uriPattern, String auditLogAction, PayloadMode payloadMode,
                      boolean checkResponse) {
        this.method = method;
        this.uri = null;
        this.uriExactMatch = false;
        this.uriPattern = uriPattern;
        this.auditLogAction = auditLogAction;
        this.payloadMode = payloadMode;
        this.body = payloadMode == PayloadMode.BODY ? AuditBody.MASKED : null;
        this.checkResponse = checkResponse;
    }

    /**
     * <p>Gets the auditor for the specified request/response chain.</p>
     *
     * @param request an incoming request to be processed.
     * @param response a response to be sent to client.
     * @param chain a filter chain.
     * @return an auditor for the specified request/response chain.
     */
    public ResourceAuditor getResourceAuditor(ServletRequest request, ServletResponse response, FilterChain chain,
                                              String proxyIps, String ipHeader) throws IOException {
        return getResourceAuditor(request, response, chain, proxyIps, ipHeader, ResourceAuditor.proxyList(proxyIps),
                false);
    }

    /**
     * <p>Gets the auditor for the specified request/response chain.</p>
     *
     * @param trustedProxies         {@code proxy.addresses}, split ({@link ResourceAuditor#proxyList}).
     * @param privatePeersAreProxies {@code proxy.private.networks}: any private-network peer is the install's proxy.
     */
    public ResourceAuditor getResourceAuditor(ServletRequest request, ServletResponse response, FilterChain chain,
                                              String proxyIps, String ipHeader, List<String> trustedProxies,
                                              boolean privatePeersAreProxies) throws IOException {
        return new ResourceAuditor(auditLogAction, request, response, chain, storesMetadata(),
                storesBody() ? body : null,
                isPublicSignIn() ? AuditBody.PUBLIC_BODY_CAP : 0, checkResponse,
                proxyIps, ipHeader, trustedProxies, privatePeersAreProxies);
    }

    /** The key of the action this rule records. */
    public String getAuditLogAction() {
        return auditLogAction;
    }

    /** A rule anyone can reach without signing in that keeps a masked body: the sign-in routes. */
    boolean isPublicSignIn() {
        return storesBody() && body == AuditBody.MASKED && uri != null && uri.startsWith("/rest/public/");
    }

    /** How the request body is stored, when {@link #storesBody}. */
    AuditBody body() {
        return body;
    }

    /** Whether the record reads and stores the masked request body. */
    boolean storesBody() {
        return payloadMode == PayloadMode.BODY;
    }

    /** Whether the record stores request metadata (method, URI, User-Agent) in {@code payload}. */
    boolean storesMetadata() {
        return payloadMode != PayloadMode.NONE;
    }

    /** Whether the record stores only request metadata (method, URI, User-Agent) without reading the request body. */
    boolean isMetadataOnly() {
        return payloadMode == PayloadMode.METADATA_ONLY;
    }

    /**
     * <p>Checks if specified request URI matches this audit rule.</p>
     *
     * @param requestUri an URI for the current request being processed by application.
     * @return <code>true</code> if there is a match; <code>false</code> otherwise.
     */
    private boolean matches(String requestMethod, String requestUri) {
        if (!this.method.equalsIgnoreCase(requestMethod)) {
            return false;
        }
        if (this.uriPattern != null) {
            return this.uriPattern.matcher(requestUri).matches();
        }
        if (this.uriExactMatch) {
            return this.uri.equals(requestUri);
        } else {
            return requestUri.startsWith(this.uri);
        }
    }

    /**
     * <p>Checks if this audit rule matches the specified HTTP method and raw request URI (normalized with
     * {@link #routedPath}), independent of earlier rules in declaration order.</p>
     *
     * @param requestMethod HTTP method of the incoming request.
     * @param requestUri raw request URI below the context path.
     * @return {@code true} if this rule matches; {@code false} otherwise.
     */
    public boolean matchesRequest(String requestMethod, String requestUri) {
        return matches(requestMethod, routedPath(requestUri));
    }

    /**
     * <p>Finds the details for audit process (if any) to be performed against specified request URI.</p>
     *
     * @param requestUri an URI for the current request being processed by application.
     * @return the details for audit process to apply to processed request.
     */
    public static Optional<ResourceAuditInfo> findAuditInfo(String requestMethod, String requestUri) {
        final String path = routedPath(requestUri);
        return Stream.of(ResourceAuditInfo.values())
                .filter(info -> info.matches(requestMethod, path))
                .findFirst();
    }

    /**
     * <p>The raw request path (below the context path) reduced to the one spelling the rules are written in, so that
     * every spelling Jersey routes to an audited method matches its rule: path parameters ({@code ;x=y}) dropped,
     * percent-escapes decoded (UTF-8, a {@code +} stays a {@code +}), and a trailing {@code /} dropped (Jersey routes
     * {@code /rest/public/auth/login/} to the login method). Jersey itself doesn't route a percent-escaped literal,
     * and AmbiguousPathFilter refuses path parameters, encoded separators and dot segments before any filter runs;
     * this reads them the way the resource would anyway, so a rule never depends on those staying true. Matching
     * more spellings than Jersey routes only records an extra (failed) attempt.</p>
     *
     * @param requestUri the raw request URI below the context path, without the query string.
     * @return the path the audit rules are matched against.
     */
    static String routedPath(String requestUri) {
        if (requestUri == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(requestUri.length());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        boolean inParameter = false;
        for (int i = 0; i < requestUri.length(); i++) {
            char c = requestUri.charAt(i);
            if (c == '/') {
                inParameter = false;
            } else if (c == ';') {
                inParameter = true;
            }
            if (inParameter) {
                continue;
            }
            if (c == '%' && i + 2 < requestUri.length()) {
                int hi = Character.digit(requestUri.charAt(i + 1), 16);
                int lo = Character.digit(requestUri.charAt(i + 2), 16);
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi << 4) + lo);
                    i += 2;
                    continue;
                }
            }
            flush(bytes, out);
            out.append(c);
        }
        flush(bytes, out);
        while (out.length() > 1 && out.charAt(out.length() - 1) == '/') {
            out.setLength(out.length() - 1);
        }
        return out.toString();
    }

    private static void flush(ByteArrayOutputStream bytes, StringBuilder out) {
        if (bytes.size() > 0) {
            out.append(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            bytes.reset();
        }
    }
}
