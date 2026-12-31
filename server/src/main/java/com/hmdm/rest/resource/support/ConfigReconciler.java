package com.hmdm.rest.resource.support;

import com.hmdm.persistence.DeviceGoneException;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.SqlErrors;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.Device;
import com.hmdm.rest.json.agent.DesiredConfig;
import com.hmdm.util.AgentCapabilityTokens;
import com.hmdm.util.ConfigReconcileDecision;
import com.hmdm.util.ConfigSections;
import com.hmdm.util.DesiredConfigBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Desired-state reconciliation for the command-driven agent. Called from every check-in: if the device's
 * reported applied revision differs from its configuration's current revision, queue ONE {@code config.apply}.
 * The document is rebuilt from the Configuration row each time (no stored revision to drift), using the
 * optimized app query (two plain selects per capable check-in — no temp table).
 *
 * <p>It is also re-sent when the device runs a different agent version than the one the last completed
 * config.apply was queued for (a newer agent may support policy keys the old one reported {@code unsupported}),
 * and keeps being re-sent until one queued for the new version comes back done (a failed or expired attempt
 * keeps the normal backoff).</p>
 *
 * <p>A config.apply handed out before a check-in that carries no result for it is ended as abandoned, so it never
 * holds back the configuration: the agent runs commands inside its check-in and reports them on the next one, so it
 * restarted mid-apply or never got the response. At most one config.apply is open per device (a partial unique
 * index); a check-in that loses the race to queue it just leaves it to the one that won.</p>
 */
@Singleton
public class ConfigReconciler {
    private static final Logger logger = LoggerFactory.getLogger(ConfigReconciler.class);

    private final UnsecureDAO unsecureDAO;
    private final AgentCommandDAO commandDAO;
    private final ExtensionPoints extensionPoints;
    private final KioskBackgroundImageUrls backgroundImageUrls;

    /**
     * @param extensionPoints     the server plugins' policy keys, from the plugins on for each configuration's
     *                            customer (none without plugins)
     * @param backgroundImageUrls builds the kiosk background image URL from the current base URL as the document is
     *                            built; null sends the URL stored with the configuration
     */
    @Inject
    public ConfigReconciler(UnsecureDAO unsecureDAO, AgentCommandDAO commandDAO, ExtensionPoints extensionPoints,
                            KioskBackgroundImageUrls backgroundImageUrls) {
        this.unsecureDAO = unsecureDAO;
        this.commandDAO = commandDAO;
        this.extensionPoints = extensionPoints;
        this.backgroundImageUrls = backgroundImageUrls;
    }

    /** Sends the stored kiosk background image URL as is (tests that don't involve the image). */
    public ConfigReconciler(UnsecureDAO unsecureDAO, AgentCommandDAO commandDAO, ExtensionPoints extensionPoints) {
        this(unsecureDAO, commandDAO, extensionPoints, null);
    }

    /** The desired-state document for the device's configuration, or null when it has none. */
    public DesiredConfig currentDocument(Device device) {
        Snapshot s = read(device);
        if (s == null) return null;
        return DesiredConfigBuilder.build(s.cfg, s.apps, extensionPoints.contributors(s.cfg.getCustomerId()));
    }

    /** A configuration with its app permission rules, and its apps. */
    private static final class Snapshot {
        final Configuration cfg;
        final List<Application> apps;

        Snapshot(Configuration cfg, List<Application> apps) {
            this.cfg = cfg;
            this.apps = apps;
        }
    }

    /**
     * The device's configuration and its apps, null when it has none. Read in one snapshot: a save that commits
     * meanwhile is in all of it or none, never the old configuration with the new apps.
     */
    private Snapshot read(Device device) {
        return unsecureDAO.inOneSnapshot(() -> {
            Configuration cfg = configurationOf(device);
            if (cfg == null) return null;
            // Null means a legacy server did not understand the section; an empty list deliberately means release
            // every explicit app-permission override the agent applied previously.
            cfg.setManagedAppPermissions(unsecureDAO.getManagedAppPermissions(cfg.getId()));
            return new Snapshot(cfg, unsecureDAO.getPlainConfigurationAppsOptimized(cfg.getId()));
        });
    }

    /**
     * Builds the capability-filtered document directly on the caller's existing transaction (no {@code inOneSnapshot}
     * {@code SET TRANSACTION ISOLATION LEVEL}, which PostgreSQL forbids after locking queries have already run).
     */
    private DesiredConfig currentDocumentDirect(Device device, Set<String> deviceTokens) {
        Configuration cfg = configurationOf(device);
        if (cfg == null) return null;
        cfg.setManagedAppPermissions(unsecureDAO.getManagedAppPermissions(cfg.getId()));
        List<Application> apps = unsecureDAO.getPlainConfigurationAppsOptimized(cfg.getId());
        DesiredConfig full = DesiredConfigBuilder.build(cfg, apps, extensionPoints.contributors(cfg.getCustomerId()));
        return forAgent(full, deviceTokens);
    }

    private Configuration configurationOf(Device device) {
        if (device == null || device.getConfigurationId() == null) return null;
        Configuration cfg = unsecureDAO.getConfigurationById(device.getConfigurationId());
        // Built now, not when the image was picked: a later base.url change (HTTP -> HTTPS, a new domain) reaches the
        // devices as a new revision instead of a URL the agent refuses.
        if (cfg != null && backgroundImageUrls != null) cfg.setBackgroundImageUrl(backgroundImageUrls.current(cfg));
        return cfg;
    }

    /**
     * Return to configured kiosk: the kiosk config.apply sends, built alone (plugins don't touch it). Refused only
     * when there is none to give; any other error (the database) is thrown as it is.
     */
    public String configuredKiosk(Device device) throws ConfiguredKioskUnavailable {
        Snapshot s = read(device);
        if (s == null) throw new ConfiguredKioskUnavailable(NO_CONFIGURATION);
        if (!s.cfg.isKioskMode()) throw new ConfiguredKioskUnavailable(NO_CONFIGURED_KIOSK);
        return DesiredConfigBuilder.toPayloadJson(DesiredConfigBuilder.kiosk(s.cfg, s.apps));
    }

    public static final String NO_CONFIGURATION =
            "The device has no configuration, so there is no configured kiosk to return to.";
    public static final String NO_CONFIGURED_KIOSK =
            "The device's configuration doesn't use kiosk mode, so there is no configured kiosk to return to.";

    /** Why a configured kiosk or PIN can't be sent: the error the console shows, a message key or a sentence. */
    public static final class ConfiguredKioskUnavailable extends Exception {
        public ConfiguredKioskUnavailable(String error) { super(error); }
    }

    /**
     * The document as this device receives it. Sections whose capability the agent doesn't advertise
     * ({@link ConfigSections#withheld}) are left out, under the revision of what it gets: it can't apply them, and
     * must not be sent the same document again and again for reporting a revision it never had.
     */
    DesiredConfig currentDocument(Device device, Set<String> deviceTokens) {
        return forAgent(currentDocument(device), deviceTokens);
    }

    /** {@code doc} as an agent with {@code deviceTokens} receives it ({@link #currentDocument(Device, Set)}). */
    private static DesiredConfig forAgent(DesiredConfig doc, Set<String> deviceTokens) {
        if (doc == null) return null;
        return forAgent(doc, ConfigSections.withheld(doc, deviceTokens));
    }

    private static DesiredConfig forAgent(DesiredConfig doc, List<ConfigSections.Section<?>> withheld) {
        if (doc == null) return null;
        if (!withheld.isEmpty()) {
            for (ConfigSections.Section<?> s : withheld) s.clear(doc);
            doc.setRevision(DesiredConfigBuilder.revision(doc));
        }
        return doc;
    }

    /**
     * The non-empty sections of {@code doc} that were withheld from this agent because it lacks their capability,
     * when {@code appliedRevision} equals the revision of the document it gets without all withheld sections. Empty
     * when nothing is missing or the device hasn't applied the rest of the configuration yet.
     *
     * @param doc the configuration's document ({@link #statusDocument}), left as it was; null gives empty list
     */
    public static List<String> unsupportedSections(DesiredConfig doc, Set<String> deviceTokens,
                                                   String appliedRevision) {
        if (doc == null || appliedRevision == null) return Collections.emptyList();
        return unsupportedSections(doc, appliedRevision, ConfigSections.withheld(doc, deviceTokens));
    }

    static List<String> unsupportedSections(DesiredConfig doc, String appliedRevision,
                                            List<ConfigSections.Section<?>> withheld) {
        if (doc == null || appliedRevision == null || withheld.isEmpty()) return Collections.emptyList();
        List<String> nonEmpty = new ArrayList<String>();
        for (ConfigSections.Section<?> s : withheld) {
            if (!s.isEmpty(doc)) nonEmpty.add(s.name());
        }
        if (nonEmpty.isEmpty()) return Collections.emptyList();
        return appliedRevision.equals(ConfigSections.revisionWithout(doc, withheld))
                ? Collections.unmodifiableList(nonEmpty)
                : Collections.emptyList();
    }

    /**
     * Whether the device applied all of {@code doc} but its app permission rules, which its agent can't apply.
     *
     * @param doc the configuration's document ({@link #statusDocument}), left as it was; null gives false
     */
    public static boolean appPermissionsUnsupported(DesiredConfig doc, Set<String> deviceTokens,
                                                    String appliedRevision) {
        return unsupportedSections(doc, deviceTokens, appliedRevision).contains("appPermissions");
    }

    /**
     * The revision the console compares with the one the device applied, for its sync status. An agent that can apply
     * every section must have applied the whole document. One that can't is in sync with the document it gets when
     * every withheld section is empty (nothing is missing), and never when any withheld section has content: its
     * device doesn't enforce it, so it must not show as in sync.
     *
     * @param doc the configuration's document ({@link #statusDocument}), left as it was; null gives null
     */
    public static String statusRevision(DesiredConfig doc, Set<String> deviceTokens) {
        if (doc == null) return null;
        List<ConfigSections.Section<?>> withheld = ConfigSections.withheld(doc, deviceTokens);
        if (withheld.isEmpty()) return doc.getRevision();
        for (ConfigSections.Section<?> s : withheld) if (!s.isEmpty(doc)) return doc.getRevision();
        return ConfigSections.revisionWithout(doc, withheld);
    }

    /**
     * The configuration's full document, for the console's sync status; null when the device has no configuration, or
     * when a server plugin's contributor fails on it (logged as reconcile does), so one broken plugin doesn't take down
     * the status of every configuration.
     */
    public DesiredConfig statusDocument(Device device) {
        try {
            return currentDocument(device);
        } catch (IllegalStateException e) {
            logBuildFailed(device, e);
            return null;
        }
    }

    /** Why the device's configuration can't be built: WARN at most once a minute per configuration, DEBUG otherwise. */
    private void logBuildFailed(Device device, IllegalStateException e) {
        Integer cfgId = device.getConfigurationId();
        if (shouldWarn(cfgId == null ? Integer.valueOf(-1) : cfgId, System.currentTimeMillis())) {
            logger.warn("no current revision for configuration {}", cfgId, e);
        } else {
            logger.debug("no current revision for configuration {}", cfgId, e);
        }
    }

    /** The full document's revision ({@link #statusDocument}): what an agent that applies every section reports. */
    public String currentRevision(Device device) {
        DesiredConfig doc = statusDocument(device);
        return doc == null ? null : doc.getRevision();
    }

    /** {@link #statusRevision} of the device's configuration ({@link #statusDocument}). */
    public String currentRevision(Device device, Set<String> deviceTokens) {
        return statusRevision(statusDocument(device), deviceTokens);
    }

    /**
     * @param agentVersion       the version the device reports in this check-in (null when unknown)
     * @param configAgentVersion the version that last completed config.apply (null = no baseline yet)
     * @param receivedAt         when this check-in reached the server, before its results were recorded: a
     *                           config.apply delivered earlier and still open is not running on the device
     * @return true when a config.apply was enqueued
     * @throws com.hmdm.persistence.DeviceGoneException the device was deleted meanwhile; nothing else is thrown
     */
    public boolean reconcile(Device device, Set<String> deviceTokens, String appliedRevision,
                             String agentVersion, String configAgentVersion, long now, long receivedAt) {
        try {
            // Cost short-circuit only: an old agent without the capability pays nothing (no config/app
            // query at all). ConfigReconcileDecision.decide still re-checks this same gate below.
            if (!AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CAPABILITY, deviceTokens)) return false;
            DesiredConfig doc = currentDocument(device, deviceTokens);
            if (doc == null) return false;
            String number = device.getNumber();
            if (configAgentVersion == null && agentVersion != null) {
                // First sighting: record a baseline only, so a server upgrade does not re-send to the whole fleet.
                commandDAO.updateConfigAgentVersion(number, agentVersion);
            }
            boolean agentChanged = ConfigReconcileDecision.agentChanged(agentVersion, configAgentVersion);
            // Steady state: skip the command-queue lookups (decide() would return NONE anyway).
            if (doc.getRevision().equals(appliedRevision) && !agentChanged) return false;
            // Checked only on drift (or an agent change): an in-sync device has nothing waiting on it.
            if (commandDAO.abandonDelivered(number, DesiredConfigBuilder.COMMAND_TYPE, receivedAt, now,
                    ConfigReconcileDecision.ABANDONED_DETAIL) > 0) {
                logger.info("config.apply for {} ended: the agent checked in again without its result", number);
            }
            refreshQueued(number, doc, agentVersion);
            boolean open = commandDAO.hasOpenOfType(number, DesiredConfigBuilder.COMMAND_TYPE);
            List<AgentCommand> recent = open ? Collections.<AgentCommand>emptyList()
                    : commandDAO.listLatestOfType(number, DesiredConfigBuilder.COMMAND_TYPE, 2);
            AgentCommand latest = recent.isEmpty() ? null : recent.get(0);
            AgentCommand previous = recent.size() < 2 ? null : recent.get(1);
            if (ConfigReconcileDecision.decide(deviceTokens, doc.getRevision(), appliedRevision, open, latest, previous,
                    now, agentChanged) != ConfigReconcileDecision.Action.ENQUEUE) {
                return false;
            }
            if (!enqueue(number, doc, agentVersion, now)) return false;
            logger.info("config.apply queued for {} (revision {} -> {}, agent {})", number, appliedRevision,
                    doc.getRevision(), agentChanged ? configAgentVersion + " -> " + agentVersion : agentVersion);
            return true;
        } catch (DeviceGoneException e) {
            throw e; // the device was deleted meanwhile: its caller answers as for an unknown device
        } catch (Exception e) {
            // A broken configuration fails on EVERY check-in of every device on it: WARN at most once
            // per minute per configuration id, DEBUG otherwise.
            Integer cfgId = device == null ? null : device.getConfigurationId();
            String number = device == null ? "?" : device.getNumber();
            if (shouldWarn(cfgId == null ? Integer.valueOf(-1) : cfgId, System.currentTimeMillis())) {
                logger.warn("config reconcile skipped for {} (configuration {})", number, cfgId, e);
            } else {
                logger.debug("config reconcile skipped for {} (configuration {})", number, cfgId, e);
            }
            return false;
        }
    }

    /** What {@link #retryNow} did. */
    public enum Retry {
        /** A config.apply is queued: the device gets it at its next check-in (the caller wakes it). */
        QUEUED,
        /** One is already on its way to the device; nothing new was queued. */
        ALREADY_QUEUED,
        /** The device already applied the current configuration. */
        IN_SYNC,
        /**
         * The device applied all of the configuration but its app permission rules, which its agent can't apply
         * ({@link #appPermissionsUnsupported}): sending it again changes nothing.
         */
        APP_PERMISSIONS_UNSUPPORTED,
        /**
         * The device applied all of the configuration except section(s) its agent can't apply
         * ({@link #unsupportedSections}): sending it again changes nothing.
         */
        SECTIONS_UNSUPPORTED,
        /** The device's agent can't apply configurations. */
        UNSUPPORTED,
        /** The device has no configuration. */
        NO_CONFIGURATION,
        /** The configuration can't be built (a server plugin fails on it, say): logged, nothing queued. */
        BUILD_FAILED
    }

    /**
     * The console's Retry apply: queue the configuration now, without the hour's backoff that follows a failed attempt
     * ({@link ConfigReconcileDecision#decideRetry}), so the device gets it as soon as it is woken. Uses what the device
     * last reported (its capabilities and applied revision). A config.apply already delivered is left alone: the device
     * may be applying it now. One still queued is brought up to the current configuration.
     */
    public Retry retryNow(Device device, long now) {
        return retryNow(device, now, null);
    }

    Retry retryNow(Device device, long now, List<ConfigSections.Section<?>> sectionsOverride) {
        String number = device.getNumber();
        Set<String> tokens = AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(number));
        if (!AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CAPABILITY, tokens)) return Retry.UNSUPPORTED;
        DesiredConfig full;
        try {
            full = currentDocument(device);
        } catch (IllegalStateException e) {
            logBuildFailed(device, e);
            return Retry.BUILD_FAILED;
        }
        if (full == null) return Retry.NO_CONFIGURATION;
        com.hmdm.persistence.domain.DeviceState state = commandDAO.getState(number);
        String applied = state == null ? null : state.getAppliedConfigRevision();
        List<ConfigSections.Section<?>> withheld = sectionsOverride == null
                ? ConfigSections.withheld(full, tokens)
                : ConfigSections.withheld(full, tokens, sectionsOverride);
        List<String> unsupported = unsupportedSections(full, applied, withheld);
        DesiredConfig doc = forAgent(full, withheld);
        String agentVersion = state == null ? null : state.getAgentVersion();
        boolean agentChanged = state != null
                && ConfigReconcileDecision.agentChanged(agentVersion, state.getConfigAgentVersion());
        if (doc.getRevision().equals(applied) && !agentChanged) {
            commandDAO.retirePendingOfType(number, DesiredConfigBuilder.COMMAND_TYPE, now,
                    ConfigReconcileDecision.REDUNDANT_DETAIL);
        } else {
            refreshQueued(number, doc, agentVersion);
        }
        boolean open = commandDAO.hasOpenOfType(number, DesiredConfigBuilder.COMMAND_TYPE);
        if (ConfigReconcileDecision.decideRetry(tokens, doc.getRevision(), applied, open, agentChanged)
                != ConfigReconcileDecision.Action.ENQUEUE) {
            if (open) return Retry.ALREADY_QUEUED;
            if (!unsupported.isEmpty()) {
                return unsupported.size() == 1 && "appPermissions".equals(unsupported.get(0))
                        ? Retry.APP_PERMISSIONS_UNSUPPORTED
                        : Retry.SECTIONS_UNSUPPORTED;
            }
            return Retry.IN_SYNC;
        }
        if (!enqueue(number, doc, agentVersion, now)) return Retry.ALREADY_QUEUED;
        logger.info("config.apply queued for {} by Retry apply (revision {} -> {})", number, applied, doc.getRevision());
        return Retry.QUEUED;
    }

    /**
     * Delivery-time freshness check for a pending {@code config.apply} row, atomically coupled with claim. Rebuilds
     * the current capability-filtered document before handing out any pending {@code config.apply}:
     * <ul>
     *   <li>Transient build failure holds delivery rather than serving a stale payload.</li>
     *   <li>Unassigned configuration ({@code doc == null}) retires the pending row as {@code NO_CONFIG_DETAIL}.</li>
     *   <li>Redundant revision (matches {@code appliedRevision} with unchanged agent version, e.g. {@code A -> B -> A}
     *       revert or capability loss reducing back to {@code A}) retires the pending row as {@code REDUNDANT_DETAIL}
     *       and delivers nothing.</li>
     *   <li>Drifted or agent-changed configuration atomically refreshes {@code payload} + {@code agentVersion} and
     *       claims the row in one UPDATE.</li>
     * </ul>
     */
    /** True when this reconciler is wired to live DAOs (false only for no-op test stand-ins). */
    public boolean supportsFreshDelivery() {
        return unsecureDAO != null && commandDAO != null;
    }

    private static final int MAX_SERIALIZATION_RETRIES = 5;

    public AgentCommand claimFreshForDelivery(Device device, Set<String> deviceTokens, String appliedRevision,
                                              String agentVersion, String configAgentVersion,
                                              AgentCommand stored, long now) {
        if (!supportsFreshDelivery()) {
            return commandDAO == null ? null : commandDAO.claimForDelivery(stored, now);
        }
        if (!AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CAPABILITY, deviceTokens)) {
            return null;
        }
        for (int attempt = 1; attempt <= MAX_SERIALIZATION_RETRIES; attempt++) {
            try {
                return commandDAO.claimFreshConfigApply(device, stored, now, (freshDevice, locked) -> {
                    String number = freshDevice.getNumber();
                    DesiredConfig doc;
                    try {
                        doc = currentDocumentDirect(freshDevice, deviceTokens);
                    } catch (DeviceGoneException e) {
                        throw e;
                    } catch (Exception e) {
                        Integer cfgId = freshDevice.getConfigurationId();
                        if (shouldWarn(cfgId == null ? Integer.valueOf(-1) : cfgId, now)) {
                            logger.warn("config.apply delivery held for {} (configuration {}): build failed",
                                    number, cfgId, e);
                        } else {
                            logger.debug("config.apply delivery held for {} (configuration {}): build failed",
                                    number, cfgId, e);
                        }
                        return AgentCommandDAO.FreshConfigDecision.hold();
                    }
                    if (doc == null) {
                        logger.info("pending config.apply {} for {} retired: device has no configuration",
                                locked.getId(), number);
                        return AgentCommandDAO.FreshConfigDecision.retire(ConfigReconcileDecision.NO_CONFIG_DETAIL);
                    }
                    boolean agentChanged = ConfigReconcileDecision.agentChanged(agentVersion, configAgentVersion);
                    if (doc.getRevision().equals(appliedRevision) && !agentChanged) {
                        logger.info("pending config.apply {} for {} retired: already matches current revision {}",
                                locked.getId(), number, doc.getRevision());
                        return AgentCommandDAO.FreshConfigDecision.retire(ConfigReconcileDecision.REDUNDANT_DETAIL);
                    }
                    String freshPayload = DesiredConfigBuilder.toPayloadJson(doc);
                    String effectiveAgentVersion = agentVersion != null ? agentVersion : locked.getAgentVersion();
                    return AgentCommandDAO.FreshConfigDecision.claim(freshPayload, effectiveAgentVersion);
                });
            } catch (RuntimeException e) {
                if (SqlErrors.isSqlState(e, SqlErrors.SERIALIZATION_FAILURE)) {
                    if (attempt < MAX_SERIALIZATION_RETRIES) {
                        logger.debug("config.apply {} claim for {} hit serialization failure (attempt {}/{}), retrying",
                                stored.getId(), device.getNumber(), attempt, MAX_SERIALIZATION_RETRIES);
                        continue;
                    }
                    logger.warn("config.apply {} claim for {} held back after {} serialization retries",
                            stored.getId(), device.getNumber(), MAX_SERIALIZATION_RETRIES, e);
                    return null;
                }
                throw e;
            }
        }
        return null;
    }

    /**
     * A config.apply still queued for another revision gets {@code doc} (and its current {@code agentVersion}
     * baseline) instead: the device is sent the configuration as it is when the command is delivered, not as it was
     * when it was queued.
     */
    private void refreshQueued(String number, DesiredConfig doc, String agentVersion) {
        String payload = DesiredConfigBuilder.toPayloadJson(doc);
        if (commandDAO.refreshPendingConfig(number, payload, agentVersion)) {
            logger.info("queued config.apply for {} brought up to revision {}", number, doc.getRevision());
        }
    }

    /** Queue {@code doc} for the device; false when a concurrent check-in or retry queued one first. */
    private boolean enqueue(String number, DesiredConfig doc, String agentVersion, long now) {
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(number);
        cmd.setType(DesiredConfigBuilder.COMMAND_TYPE);
        cmd.setPayload(DesiredConfigBuilder.toPayloadJson(doc));
        cmd.setRequiresCapability(DesiredConfigBuilder.CAPABILITY);
        cmd.setAgentVersion(agentVersion);
        cmd.setStatus("pending");
        cmd.setCreatedAt(now);
        try {
            commandDAO.insert(cmd);
            return true;
        } catch (RuntimeException e) {
            if (!isUniqueViolation(e)) throw e;
            logger.debug("config.apply for {} already queued by a concurrent check-in", number);
            return false;
        }
    }

    /** The insert hit the one-open-config.apply-per-device index (PostgreSQL unique_violation). */
    static boolean isUniqueViolation(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException && "23505".equals(((SQLException) t).getSQLState())) return true;
        }
        return false;
    }

    static final long WARN_INTERVAL_MS = 60_000L;
    private final ConcurrentHashMap<Integer, Long> lastWarnAt = new ConcurrentHashMap<Integer, Long>();

    /** True when no WARN was logged for this configuration in the last {@link #WARN_INTERVAL_MS}. */
    boolean shouldWarn(Integer configurationId, long now) {
        Long prev = lastWarnAt.get(configurationId);
        if (prev != null && now - prev < WARN_INTERVAL_MS) return false;
        if (prev == null) return lastWarnAt.putIfAbsent(configurationId, now) == null;
        return lastWarnAt.replace(configurationId, prev, now);
    }
}
