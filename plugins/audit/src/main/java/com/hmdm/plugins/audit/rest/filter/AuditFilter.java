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

import com.google.inject.Inject;
import com.google.inject.Singleton;
import com.hmdm.plugin.service.PluginStatusCache;
import com.hmdm.plugins.audit.AuditPluginConfigurationImpl;
import com.hmdm.plugins.audit.persistence.AuditDAO;
import com.hmdm.plugins.audit.persistence.domain.AuditLogRecord;
import com.hmdm.security.LoginThrottle;
import com.hmdm.util.BackgroundTaskRunnerService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Named;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Optional;

/**
 * <p>Intercepts incoming requests and logs the audit records for users activities.</p>
 *
 * @author isv
 */
@Singleton
public class AuditFilter implements Filter {

    /**
     * <p>A logger to be used for logging the audit log records.</p>
     */
    private static final Logger auditLogger = LoggerFactory.getLogger("AuditLogger");

    /**
     * <p>A logger used for logging other events encountered while filtering the requests.</p>
     */
    private static final Logger logger = LoggerFactory.getLogger(AuditFilter.class);

    /**
     * <p>A DAO to be used for inserting audit log records into database.</p>
     */
    private final AuditDAO auditDAO;

    /**
     * <p>A runner for the audit log record insertion tasks.</p>
     */
    private final BackgroundTaskRunnerService backgroundTaskRunnerService;

    /**
     * <p>The current status of installed plugins.</p>
     */
    private PluginStatusCache pluginStatusCache;

    /**
     * <p>IP addresses of reverse proxies, comma-separated</p>
     */
    private final String proxyIps;

    /**
     * <p>IP addresses of reverse proxies, comma-separated</p>
     */
    private final String ipHeader;

    /** {@code proxy.addresses}, split once. */
    private final List<String> trustedProxies;

    /**
     * <p>{@code proxy.private.networks}: any private-network peer is the install's own proxy (Docker sets it), as for
     * the sign-in limit.</p>
     */
    private final boolean privatePeersAreProxies;

    /**
     * <p>Constructs new <code>AuditFilter</code> instance. This implementation does nothing.</p>
     */
    @Inject
    public AuditFilter(AuditDAO auditDAO, BackgroundTaskRunnerService backgroundTaskRunnerService,
                       PluginStatusCache pluginStatusCache,
                       @Named("proxy.addresses") String proxyIps,
                       @Named("proxy.ip.header") String ipHeader,
                       @Named(LoginThrottle.PRIVATE_PEERS_ARE_PROXIES) boolean privatePeersAreProxies) {
        this.auditDAO = auditDAO;
        this.backgroundTaskRunnerService = backgroundTaskRunnerService;
        this.pluginStatusCache = pluginStatusCache;
        this.proxyIps = proxyIps;
        this.trustedProxies = ResourceAuditor.proxyList(proxyIps);
        this.privatePeersAreProxies = privatePeersAreProxies;
        if (!"".equals(ipHeader)) {
            this.ipHeader = ipHeader;
        } else {
            // Defaults to Nginx IP header
            this.ipHeader = "X-Real-IP";
        }
    }

    /**
     * <p>Does nothing.</p>
     */
    @Override
    public void init(FilterConfig filterConfig) {
    }

    /**
     * <p>Intercepts the specified request/response chain and records the audit data if auditing for specified request
     * is supported.</p>
     */
    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest httpRequest = (HttpServletRequest) request;
        final String requestURI = httpRequest.getRequestURI();
        final String context = httpRequest.getContextPath();

        if (pluginStatusCache.isPluginDisabled(AuditPluginConfigurationImpl.PLUGIN_ID) ||
            httpRequest.getMethod().equalsIgnoreCase("GET")) {
            // GET requests are not recorded
            chain.doFilter(request, response);
            return;
        }

        final String relativeURI = requestURI.substring(context.length());
        final Optional<ResourceAuditInfo> auditInfo = ResourceAuditInfo.findAuditInfo(httpRequest.getMethod(), relativeURI);
        if (!auditInfo.isPresent()) {
            chain.doFilter(request, response);
            return;
        }

        if (logger.isTraceEnabled()) {
            logger.trace("Will audit request {}", relativeURI);
        }

        ResourceAuditor resourceAuditor = auditInfo.get().getResourceAuditor(request, response, chain, proxyIps, ipHeader,
                trustedProxies, privatePeersAreProxies);
        Throwable downstreamFailure = null;
        try {
            resourceAuditor.doProcess();
        } catch (Throwable t) {
            downstreamFailure = t;
            throw t;
        } finally {
            recordAudit(resourceAuditor, downstreamFailure);
        }
    }

    private void recordAudit(ResourceAuditor resourceAuditor, Throwable downstreamFailure) {
        try {
            AuditLogRecord logRecord = resourceAuditor.getAuditLogRecord();
            if (logRecord != null) {
                auditLogger.info(logRecord.toLogString());
                this.backgroundTaskRunnerService.submitTask(new Task(logRecord));
            }
        } catch (Throwable auditFailure) {
            if (downstreamFailure != null) {
                if (auditFailure != downstreamFailure) {
                    downstreamFailure.addSuppressed(auditFailure);
                }
                logAuditError("Unexpected error when recording audit log after downstream failure", auditFailure);
            } else if (auditFailure instanceof Error) {
                throw (Error) auditFailure;
            } else {
                logAuditError("Unexpected error when recording audit log", auditFailure);
            }
        }
    }

    private static void logAuditError(String message, Throwable auditFailure) {
        try {
            logger.error(message, auditFailure);
        } catch (Throwable ignored) {
            // Never let a logging failure mask the downstream exception
        }
    }

    /**
     * <p>Does nothing.</p>
     */
    @Override
    public void destroy() {

    }

    /**
     * <p>A task to be used for inserting the audit log record into database in the background.</p>
     */
    private class Task implements Runnable {

        /**
         * <p>An audit log record to be inserted.</p>
         */
        private final AuditLogRecord logRecord;

        private Task(AuditLogRecord logRecord) {
            this.logRecord = logRecord;
        }

        /**
         * <pInserts the audit log record into database.</p>
         */
        @Override
        public void run() {
            try {
                auditDAO.insertAuditLogRecord(logRecord);
            } catch (Exception e) {
                logger.error("Unexpected error when inserting audit log record into database", e);
            }
        }
    }
}
