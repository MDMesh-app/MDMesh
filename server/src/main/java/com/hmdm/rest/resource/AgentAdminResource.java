/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.resource;

import com.hmdm.persistence.DeviceGoneException;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.AgentEnrollmentTokenDAO;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.SqlErrors;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.ValidationException;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentEnrollmentToken;
import com.hmdm.persistence.domain.Device;
import com.hmdm.rest.json.agent.DeviceStateView;
import com.hmdm.rest.json.agent.EnrolledDeviceView;
import com.hmdm.persistence.domain.DeviceState;
import com.hmdm.persistence.domain.DeviceSyncRow;
import com.hmdm.notification.AgentWakeHub;
import com.hmdm.rest.json.AgentBulkCommandRequest;
import com.hmdm.rest.json.AgentBulkSyncRequest;
import com.hmdm.rest.json.AgentBulkSyncResponse;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.json.agent.CommandHistoryView;
import com.hmdm.rest.json.agent.ConfigStatusView;
import com.hmdm.rest.json.agent.ConfigSyncSummary;
import com.hmdm.rest.resource.support.AdminCommandPolicy;
import com.hmdm.rest.resource.support.InstallHashes;
import com.hmdm.rest.resource.support.KioskCommandImages;
import com.hmdm.rest.json.agent.DesiredConfig;
import com.hmdm.rest.resource.support.ConfigReconciler;
import com.hmdm.rest.resource.support.ConfigReconciler.ConfiguredKioskUnavailable;
import com.hmdm.security.Actor;
import com.hmdm.security.SecurityContext;
import com.hmdm.util.AgentCapabilityTokens;
import com.hmdm.util.ConfigSyncState;
import com.hmdm.util.DesiredConfigBuilder;
import com.hmdm.util.EnrollmentTokenLimits;
import com.hmdm.util.InstallIntegrity;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.ws.rs.BadRequestException;
import javax.ws.rs.Consumes;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * <p>Authenticated admin resource for the from-scratch Android agent v1 protocol: mints enrollment
 * tokens and queues opaque commands. As with {@link AgentResource}, command {@code type}/{@code
 * payload} are not interpreted by the server, with one exception: an {@code app.install} is given the
 * APK's SHA-256 before it is queued (see {@link InstallIntegrity}), and replaces the device's open install of the same
 * app.</p>
 */
@Singleton
@Path("/private/agent/v1")
@Api(tags = {"Agent v1 admin"})
public class AgentAdminResource {

    private static final Logger logger = LoggerFactory.getLogger(AgentAdminResource.class);
    /** The foreign key from an enrollment token to its configuration. */
    private static final Set<String> TOKEN_CONFIGURATION_KEY =
            Collections.singleton("agentenrollmenttoken_configurationid_fkey");

    static final String INSTALL_QUEUED_MEANWHILE =
            "Cannot install: another install of this app was queued for the device at the same moment. Try again.";

    static final String CANCELLED_BY_OPERATOR = "Cancelled by operator";

    private AgentEnrollmentTokenDAO tokenDAO;
    private AgentCommandDAO commandDAO;
    private UnsecureDAO unsecureDAO;
    private DeviceDAO deviceDAO;
    private AgentWakeHub wakeHub;
    private com.hmdm.rest.resource.support.ConfigAppInstaller configAppInstaller;
    private ConfigReconciler configReconciler;
    private InstallHashes installHashes;
    private KioskCommandImages kioskImages;

    /**
     * <p>A constructor required by Swagger.</p>
     */
    public AgentAdminResource() {
    }

    @Inject
    public AgentAdminResource(AgentEnrollmentTokenDAO tokenDAO,
                              AgentCommandDAO commandDAO,
                              UnsecureDAO unsecureDAO,
                              DeviceDAO deviceDAO,
                              AgentWakeHub wakeHub,
                              com.hmdm.rest.resource.support.ConfigAppInstaller configAppInstaller,
                              ConfigReconciler configReconciler,
                              InstallHashes installHashes,
                              KioskCommandImages kioskImages) {
        this.tokenDAO = tokenDAO;
        this.commandDAO = commandDAO;
        this.unsecureDAO = unsecureDAO;
        this.deviceDAO = deviceDAO;
        this.wakeHub = wakeHub;
        this.configAppInstaller = configAppInstaller;
        this.configReconciler = configReconciler;
        this.installHashes = installHashes;
        this.kioskImages = kioskImages;
    }

    /**
     * <p>Every mutation here acts on devices (commands incl. wipe/passcode reset, wake-ups, enrollment
     * tokens), so it needs {@code edit_devices}, exactly like {@link DeviceResource}. Reads stay open to
     * any user of the customer. Every device-level route, read or write, is limited to the devices the user
     * may access ({@link DeviceDAO#isAccessibleToUser}: same customer and, for a user limited to some device
     * groups, one of those groups).</p>
     */
    private static boolean canEditDevices(String action) {
        SecurityContext ctx = SecurityContext.get();
        if (ctx != null && ctx.hasPermission("edit_devices")) {
            return true;
        }
        logger.warn("Permission denied: {} requires edit_devices (user {})", action,
                ctx == null ? "?" : ctx.getCurrentUser().map(u -> u.getLogin()).orElse("?"));
        return false;
    }

    /**
     * Why this user may not queue anything for {@code device}, or null when they may: outside their devices, or refused
     * by {@link AdminCommandPolicy#refusalFor} (marked wiped). Every route here that queues for a device asks; bulk skips
     * such a device.
     */
    private Response queueRefusal(Device device) {
        if (!deviceDAO.isAccessibleToUser(device)) {
            return Response.PERMISSION_DENIED();
        }
        String refusal = AdminCommandPolicy.refusalFor(device);
        return refusal == null ? null : Response.ERROR(refusal);
    }

    // =================================================================================================================
    @ApiOperation(value = "Mint enrollment token", notes = "Creates an enrollment token for the current customer. "
            + "An optional configurationId binds the enrolled devices to that configuration. An optional maxUses (1 to "
            + "1000, default 1: single use) lets one token enroll that many devices, and an optional validHours (1 to "
            + "720, default 24) sets how long it is valid. The server records who minted it (not returned). Without a "
            + "configurationId, refused with error.enrollment.no.default when there is no configuration for new devices.")
    @POST
    @Path("/token")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response mintToken(AgentEnrollmentToken body) {
        if (!canEditDevices("mint enrollment token")) {
            return Response.PERMISSION_DENIED();
        }
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }

        // Optional config binding: the enrolled device lands in this configuration instead of the
        // customer's settings default. Validate ownership — a token must not be able to place a
        // device into another customer's configuration.
        Integer configurationId = body == null ? null : body.getConfigurationId();
        if (configurationId != null) {
            com.hmdm.persistence.domain.Configuration cfg = unsecureDAO.getConfigurationById(configurationId);
            if (cfg == null || cfg.getCustomerId() != customerId.get()) {
                return Response.ERROR("error.configuration.not.found");
            }
            // A user limited to some configurations may bind only one of those.
            if (!deviceDAO.isConfigurationUsableByUser(configurationId)) {
                logger.warn("Enrollment token refused: configuration {} is not usable by user {}", configurationId,
                        SecurityContext.get().getCurrentUser().map(u -> u.getLogin()).orElse("?"));
                return Response.ERROR("error.configuration.not.found");
            }
        }

        // How many devices, and for how long: one, for a day, unless the request says otherwise.
        Integer maxUses = body == null ? null : body.getMaxUses();
        Integer validHours = body == null ? null : body.getValidHours();
        String limitsProblem = EnrollmentTokenLimits.problem(maxUses, validHours);
        if (limitsProblem != null) {
            return Response.ERROR(limitsProblem);
        }

        long now = System.currentTimeMillis();
        AgentEnrollmentToken token = new AgentEnrollmentToken();
        token.setToken(UUID.randomUUID().toString());
        token.setCustomerId(customerId.get());
        token.setConfigurationId(configurationId);
        token.setUsed(false);
        token.setMaxUses(EnrollmentTokenLimits.uses(maxUses));
        token.setUseCount(0);
        token.setCreatedAt(now);
        token.setExpiresAt(now + EnrollmentTokenLimits.validMillis(validHours));
        try {
            if (configurationId != null) {
                tokenDAO.insert(token);
            } else if (!tokenDAO.insertForNewDevices(token)) {
                // It would enroll nothing: the device would land in the configuration for new devices, and there is none.
                return Response.ERROR("error.enrollment.no.default");
            }
        } catch (RuntimeException e) {
            if (SqlErrors.violates(e, SqlErrors.FOREIGN_KEY_VIOLATION, TOKEN_CONFIGURATION_KEY)) {
                return Response.ERROR("error.configuration.not.found");   // deleted since the check above
            }
            throw e;
        }

        logger.info("Agent enrollment token {} minted for customer {} (configuration {}, {} device(s))",
                token.getId(), customerId.get(), configurationId, token.getMaxUses());
        return Response.OK(token);
    }

    // =================================================================================================================
    @ApiOperation(value = "Stop all enrollment codes", notes = "Stops every enrollment token of the current customer "
            + "that has not expired, including codes for a batch already printed or shared, so none enrolls another "
            + "device. Devices already enrolled are not affected. Returns {\"revoked\": n}, the tokens stopped.")
    @POST
    @Path("/token/revoke-all")
    @Produces(MediaType.APPLICATION_JSON)
    public Response revokeAllTokens() {
        if (!canEditDevices("stop enrollment codes")) {
            return Response.PERMISSION_DENIED();
        }
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        int revoked = tokenDAO.revokeAll(customerId.get());
        logger.info("Agent enrollment tokens stopped for customer {} by user {}: {}", customerId.get(),
                SecurityContext.get().getCurrentUser().map(u -> u.getLogin()).orElse("?"), revoked);
        Map<String, Object> result = new HashMap<>();
        result.put("revoked", revoked);
        return Response.OK(result);
    }

    // =================================================================================================================
    @ApiOperation(value = "Sync configuration apps", notes = "Queues app.install commands for every one of the device's "
            + "configuration apps marked action=install. Apps added to its configuration, and a move to another "
            + "configuration, install at the next check-in without this; use it to send apps again, e.g. after one "
            + "was removed on the device or gave up after failing. Answers {queued, failed}: failed counts the apps "
            + "that got no install command now (recorded as failed with the reason, or logged on the server).")
    @POST
    @Path("/devices/{deviceId}/syncApps")
    @Produces(MediaType.APPLICATION_JSON)
    public Response syncConfigApps(@PathParam("deviceId") String deviceId) {
        if (!canEditDevices("sync configuration apps")) {
            return Response.PERMISSION_DENIED();
        }
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        Response refused = queueRefusal(device);
        if (refused != null) {
            return refused;
        }
        com.hmdm.rest.resource.support.ConfigAppInstaller.Queued result;
        try {
            result = configAppInstaller.enqueueConfigApps(device);
        } catch (DeviceGoneException e) {
            return deviceGone(deviceId, "sync configuration apps");
        } catch (RuntimeException e) {
            logger.error("Sync apps for device {}: the configuration's apps could not be read", deviceId, e);
            return Response.INTERNAL_ERROR();
        }
        logger.info("Sync apps for device {}: {} app.install queued, {} not", deviceId, result.getQueued(),
                result.getFailed());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("queued", result.getQueued());
        body.put("failed", result.getFailed());
        return Response.OK(body);
    }

    // =================================================================================================================
    @ApiOperation(value = "Queue agent command", notes = "Queues an opaque command for a device. A device marked wiped is "
            + "refused (error.agent.command.wiped). The answer names missingCapability when the device's agent doesn't "
            + "report the command's requiresCapability yet: the command waits for it, and expires if it never comes. "
            + "An app.install replaces the device's open (pending or delivered) install of the same app, which ends as "
            + "expired.")
    @POST
    @Path("/devices/{deviceId}/commands")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response queueCommand(@PathParam("deviceId") String deviceId, AgentCommand body) {
        if (!canEditDevices("queue agent command")) {
            return Response.PERMISSION_DENIED();
        }
        if (body == null || body.getType() == null || body.getType().trim().isEmpty()) {
            return Response.ERROR("error.agent.command.invalid");
        }
        final String type = body.getType().trim();
        if (AdminCommandPolicy.isServerOwned(type)) {
            return Response.ERROR(AdminCommandPolicy.SERVER_OWNED);
        }

        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }

        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        Response refused = queueRefusal(device);
        if (refused != null) {
            return refused;
        }
        boolean reports = reportsCapability(device, body.getRequiresCapability());

        final String payload;
        try {
            payload = payloadToQueue(type, body.getPayload(), customerId.get());
        } catch (CommandRejectedException e) {
            return e.response;
        }

        final boolean configured = com.hmdm.util.KioskExitPin.wantsConfiguredKiosk(type, payload);
        final String devicePayload;
        try {
            devicePayload = forDevice(type, payload, device, new HashMap<>());
        } catch (ConfiguredKioskUnavailable e) {
            return Response.ERROR(e.getMessage());
        }

        AgentCommand command;
        try {
            command = enqueue(device, type, devicePayload, body.getRequiresCapability(), configured);
        } catch (DeviceGoneException e) {
            return deviceGone(deviceId, "queue command");
        }
        if (command == null) {
            logger.info("Agent command {} for device {} not queued: another install of the app (a check-in, a rollout or "
                    + "another console install) was queued at the same moment", type, deviceId);
            return Response.ERROR(INSTALL_QUEUED_MEANWHILE);
        }
        logger.info("Agent command {} queued for device {}", command.getId(), deviceId);
        // Payload-free view (same shape as the history): never echo a payload back to the console.
        CommandHistoryView view = CommandHistoryView.from(command, Actor.loginsVisible());
        if (!reports) {
            view.setMissingCapability(body.getRequiresCapability());
        }
        return Response.OK(view);
    }

    // =================================================================================================================
    @ApiOperation(value = "Cancel pending command", notes = "Cancels a pending command before the device claims it. "
            + "Returns the updated command history view on success, error.agent.command.notFound when no such command "
            + "exists on the device, or error.agent.command.notPending (with {status}) when the command was already "
            + "delivered or finished.")
    @POST
    @Path("/devices/{deviceId}/commands/{commandId}/cancel")
    @Produces(MediaType.APPLICATION_JSON)
    public Response cancelCommand(@PathParam("deviceId") String deviceId,
                                  @PathParam("commandId") Integer commandId) {
        if (!canEditDevices("cancel agent command")) {
            return Response.PERMISSION_DENIED();
        }
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        if (!deviceDAO.isAccessibleToUser(device)) {
            return Response.PERMISSION_DENIED();
        }
        if (commandId == null || commandId <= 0) {
            return Response.ERROR("error.agent.command.notFound");
        }
        String number = device.getNumber();
        // Never embed actor login in detail: CommandHistoryView.detail is visible to users without settings access;
        // the actor is recorded in the Audit log instead.
        boolean cancelled = commandDAO.failPending(number, commandId, CANCELLED_BY_OPERATOR, System.currentTimeMillis());
        if (cancelled) {
            AgentCommand updated = commandDAO.findByDeviceAndId(number, commandId);
            if (updated == null) {
                return deviceGone(deviceId, "cancel agent command");
            }
            logger.info("Agent command {} for device {} cancelled by user {}", commandId, number,
                    SecurityContext.get().getCurrentUser().map(u -> u.getLogin()).orElse("?"));
            return Response.OK(CommandHistoryView.from(updated, Actor.loginsVisible()));
        }
        AgentCommand existing = commandDAO.findByDeviceAndId(number, commandId);
        if (existing == null) {
            return Response.ERROR("error.agent.command.notFound");
        }
        return Response.ERROR("error.agent.command.notPending",
                Collections.singletonMap("status", existing.getStatus()));
    }

    /** Whether the device's agent last reported {@code requiresCapability}: the check-in delivers only then. */
    private boolean reportsCapability(Device device, String requiresCapability) {
        return requiresCapability == null || requiresCapability.isEmpty()
                || AgentCapabilityTokens.isAllowed(requiresCapability,
                        AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(device.getNumber())));
    }

    /** A command that cannot be queued, with the response that says why. */
    private static final class CommandRejectedException extends Exception {
        final Response response;

        CommandRejectedException(Response response) {
            super(response.getMessage());
            this.response = response;
        }
    }

    /**
     * The payload to queue: an {@code app.install} gets its APK's SHA-256 (see {@link InstallIntegrity}), and a
     * {@code kiosk.enter} its managed background image's current URL (see {@link KioskCommandImages}), after its exit PIN
     * is checked ({@link com.hmdm.util.KioskExitPin#enterCommandProblem}). Single and bulk commands both come through
     * here.
     */
    private String payloadToQueue(String type, String payload, int customerId) throws CommandRejectedException {
        // A kiosk PIN sent by the client follows the configurations' rule. The configured kiosk's PIN is never sent:
        // the payload asks for it, and forDevice fills it in from each device's own configuration.
        String pinProblem = com.hmdm.util.KioskExitPin.enterCommandProblem(type, payload);
        if (pinProblem != null) {
            logger.warn("Agent command {} rejected: exit PIN format", type);
            throw new CommandRejectedException(Response.ERROR(pinProblem));
        }
        if (kioskImages != null) payload = kioskImages.forCommand(type, payload, customerId);
        try {
            return InstallIntegrity.forCommand(type, payload, installHashes.forCustomer(customerId));
        } catch (InstallIntegrity.LookupFailedException e) {
            logger.error("Agent command {}: APK hash lookup failed", type, e);
            throw new CommandRejectedException(
                    Response.ERROR("Cannot install: the APK's SHA-256 could not be looked up; try again"));
        } catch (IllegalArgumentException e) {
            logger.warn("Agent command {} rejected: {}", type, e.getMessage());
            throw new CommandRejectedException(Response.ERROR("Cannot install: " + e.getMessage()));
        }
    }

    /**
     * The payload as {@code device} gets it: a {@code kiosk.enter} that asks for the configured kiosk gets the kiosk its
     * configuration defines (Return to configured kiosk), memoised in {@code configuredKiosks} by configuration id,
     * refusals included. One that asks only for the configured PIN gets its own configuration's PIN.
     */
    private String forDevice(String type, String payload, Device device, Map<Integer, Object> configuredKiosks)
            throws ConfiguredKioskUnavailable {
        if (com.hmdm.util.KioskExitPin.wantsConfiguredKiosk(type, payload)) {
            Integer cfgId = device.getConfigurationId();
            if (!configuredKiosks.containsKey(cfgId)) {
                try { configuredKiosks.put(cfgId, configReconciler.configuredKiosk(device)); }
                catch (ConfiguredKioskUnavailable e) { configuredKiosks.put(cfgId, e); }
            }
            Object kiosk = configuredKiosks.get(cfgId);
            if (kiosk instanceof ConfiguredKioskUnavailable) throw (ConfiguredKioskUnavailable) kiosk;
            return (String) kiosk;
        }
        if (!com.hmdm.util.KioskExitPin.wantsConfiguredPin(type, payload)) return payload;
        com.hmdm.persistence.domain.Configuration cfg = device.getConfigurationId() == null ? null
                : unsecureDAO.getConfigurationById(device.getConfigurationId());
        if (cfg == null) throw new ConfiguredKioskUnavailable("error.agent.command.noConfiguration");
        return com.hmdm.util.KioskExitPin.withConfiguredPin(payload, cfg.getPassword());
    }

    /** The answer when the device was deleted while the request ran: the one an unknown device gets. */
    private static Response deviceGone(String deviceId, String action) {
        logger.warn("Agent admin {}: device {} was deleted meanwhile", action, deviceId);
        return Response.ERROR("error.agent.device.unknown");
    }

    /** Queue {@code payload} for {@code device}, already checked by {@link #queueRefusal}, and wake it to pull it. An
     *  app.install replaces the device's open install of the same app ({@link AgentCommandDAO#insertNewestInstall}).
     *  @return null when a check-in, a rollout or another console install queued an install of that app at the
     *  same moment
     *  @throws DeviceGoneException the device was deleted meanwhile */
    private AgentCommand enqueue(Device device, String type, String payload, String requiresCapability,
                                 boolean configured) {
        AgentCommand command = new AgentCommand();
        command.setDeviceNumber(device.getNumber());
        command.setType(type);
        command.setPayload(payload);
        command.setConfigured(configured);
        command.setRequiresCapability(requiresCapability);
        command.setStatus("pending");
        command.setCreatedAt(System.currentTimeMillis());
        if (!InstallIntegrity.INSTALL_TYPE.equals(type)) {
            commandDAO.insert(command);
        } else if (!commandDAO.insertNewestInstall(command)) {
            return null;
        }
        // Best effort: without a live connection it gets the command at its next check-in.
        wakeHub.wake(device.getNumber(), "commands");
        return command;
    }

    // =================================================================================================================
    @ApiOperation(value = "Queue agent command for many devices",
            notes = "Fans one opaque command out to a list of device ids. Destructive types are rejected; "
                    + "devices the user can't reach or marked wiped are skipped. withoutCapability lists the queued "
                    + "devices whose agent doesn't report the command's requiresCapability yet.")
    @POST
    @Path("/bulk/commands")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response queueCommandBulk(AgentBulkCommandRequest req) {
        if (!canEditDevices("queue bulk agent command")) {
            return Response.PERMISSION_DENIED();
        }
        if (req == null || req.getCommand() == null
                || req.getCommand().getType() == null || req.getCommand().getType().trim().isEmpty()) {
            return Response.ERROR("error.agent.command.invalid");
        }
        if (req.getDeviceIds() == null || req.getDeviceIds().isEmpty()) {
            return Response.ERROR("error.agent.command.invalid");
        }
        final String type = req.getCommand().getType().trim();
        if (AdminCommandPolicy.isBulkForbidden(type)) {
            return Response.ERROR(AdminCommandPolicy.BULK_FORBIDDEN);
        }
        if (AdminCommandPolicy.isServerOwned(type)) {
            return Response.ERROR(AdminCommandPolicy.SERVER_OWNED);
        }

        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }

        // Hashed once for the whole fan-out: every device verifies the same bytes.
        final String payload;
        try {
            payload = payloadToQueue(type, req.getCommand().getPayload(), customerId.get());
        } catch (CommandRejectedException e) {
            return e.response;
        }

        int queued = 0;
        List<Integer> skipped = new ArrayList<>();
        List<Integer> withoutCapability = new ArrayList<>();
        Map<Integer, Object> configuredKiosks = new HashMap<>();
        boolean configured = com.hmdm.util.KioskExitPin.wantsConfiguredKiosk(type, payload);
        // Each device on its own: one that fails is skipped, so the answer always counts what was queued.
        for (Integer id : req.getDeviceIds()) {
            if (id == null) { continue; }
            try {
                Device device = unsecureDAO.getDeviceById(id);
                if (device == null || queueRefusal(device) != null) {
                    skipped.add(id);
                    continue;
                }
                boolean reports = reportsCapability(device, req.getCommand().getRequiresCapability());
                if (enqueue(device, type, forDevice(type, payload, device, configuredKiosks),
                        req.getCommand().getRequiresCapability(), configured) == null) {
                    logger.info("Bulk command {}: device {} skipped, another install of the app (a check-in, a rollout "
                            + "or another console install) was queued at the same moment", type, id);
                    skipped.add(id);
                    continue;
                }
                queued++;
                if (!reports) withoutCapability.add(id);
            } catch (ConfiguredKioskUnavailable e) {
                skipped.add(id); // asks for its configuration's kiosk or PIN, and that has none to give
            } catch (DeviceGoneException e) {
                logger.warn("Bulk command {}: device {} was deleted meanwhile, skipped", type, id);
                skipped.add(id);
            } catch (RuntimeException e) {
                logger.warn("Bulk command {}: device {} not queued, skipped: {}", type, id, e.toString());
                skipped.add(id);
            }
        }

        logger.info("Bulk command {} queued for {} device(s), {} skipped", type, queued, skipped.size());
        java.util.Map<String, Object> result = new java.util.HashMap<>();
        result.put("queued", queued);
        result.put("skipped", skipped);
        result.put("withoutCapability", withoutCapability);
        return Response.OK(result);
    }

    // =================================================================================================================
    @ApiOperation(value = "Device state", notes = "Latest agent-reported device-state snapshot, with live wake "
            + "WebSocket reachability (wsConnected, computed per request and never persisted).")
    @GET
    @Path("/devices/{deviceId}/state")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getState(@PathParam("deviceId") String deviceId) {
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        if (!deviceDAO.isAccessibleToUser(device)) {
            return Response.PERMISSION_DENIED();
        }
        DeviceState state = commandDAO.getState(deviceId);
        return Response.OK(DeviceStateView.from(state, wakeHub.isOnline(device.getNumber())));
    }

    /** The most devices one "enrolled since" answer lists (the Enroll page shows the newest). */
    static final int MAX_ENROLLED_SINCE = 50;

    // =================================================================================================================
    @ApiOperation(value = "Devices enrolled since", notes = "The devices of the customer the user may access that "
            + "enrolled at or after `since` (server time, ms), newest first, at most `limit` (1 to 50, default 25), with "
            + "the server's time: {serverTime, devices}. The Enroll page polls it while a code is shown.")
    @GET
    @Path("/devices/enrolled")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listEnrolledSince(@QueryParam("since") Long since, @QueryParam("limit") Integer limit) {
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) return Response.PERMISSION_DENIED();
        Optional<com.hmdm.persistence.domain.User> user = SecurityContext.get().getCurrentUser();
        if (!user.isPresent()) return Response.PERMISSION_DENIED();
        long now = System.currentTimeMillis();
        long from = since == null ? now : since;
        int max = limit == null ? 25 : Math.max(1, Math.min(limit, MAX_ENROLLED_SINCE));
        // Access is filtered in the query, before its LIMIT, so a user limited to some groups still gets theirs.
        List<EnrolledDeviceView> out = new ArrayList<>();
        for (Device d : commandDAO.listEnrolledSince(customerId.get(), user.get().getId(), user.get().isSuperAdmin(),
                from, max)) {
            out.add(new EnrolledDeviceView(d));
        }
        // The server's clock with the list: the page compares it with these server times, never the browser's clock.
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("serverTime", now);
        body.put("devices", out);
        return Response.OK(body);
    }

    // =================================================================================================================
    @ApiOperation(value = "Device configuration status", notes = "Desired-state revision vs the revision the agent "
            + "last applied. appPermissionsUnsupported: the device applied all of it but the app permission rules, "
            + "which its agent can't apply.")
    @GET
    @Path("/devices/{deviceId}/configStatus")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getConfigStatus(@PathParam("deviceId") String deviceId) {
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) return Response.PERMISSION_DENIED();
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) return Response.ERROR("error.agent.device.unknown");
        if (!deviceDAO.isAccessibleToUser(device)) return Response.PERMISSION_DENIED();

        ConfigStatusView v = new ConfigStatusView();
        v.setConfigurationId(device.getConfigurationId());
        Set<String> tokens = AgentCapabilityTokens.flatten(commandDAO.getDeviceCapabilities(deviceId));
        DesiredConfig doc = configReconciler.statusDocument(device);
        String currentRevision = ConfigReconciler.statusRevision(doc, tokens);
        v.setCurrentRevision(currentRevision);
        v.setKioskBackgroundImageFrom(doc);
        DeviceState state = commandDAO.getState(deviceId);
        if (state != null) { v.setAppliedRevision(state.getAppliedConfigRevision()); v.setAppliedAt(state.getAppliedConfigAt()); }
        boolean supported = AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CAPABILITY, tokens);
        List<String> unsupportedSections = supported
                ? ConfigReconciler.unsupportedSections(doc, tokens, v.getAppliedRevision())
                : Collections.emptyList();
        boolean appPermissionsUnsupported = unsupportedSections.contains("appPermissions");
        AgentCommand latest = commandDAO.findLatestOfType(deviceId, DesiredConfigBuilder.COMMAND_TYPE);
        boolean matchesCurrent = ConfigSyncState.matchesCurrentRevision(
                currentRevision,
                latest == null ? null : latest.getPayload(),
                latest == null ? null : latest.getDetail());
        ConfigSyncState.State syncState = ConfigSyncState.classify(
                device.getConfigurationId(),
                device.getWipedAt() != null,
                supported,
                unsupportedSections,
                currentRevision,
                v.getAppliedRevision(),
                latest == null ? null : latest.getStatus(),
                latest == null ? null : latest.getDetail(),
                matchesCurrent);
        v.setSupported(supported);
        v.setState(syncState.wire);
        v.setInSync(syncState.isInSync());
        v.setAppPermissionsUnsupported(appPermissionsUnsupported);
        v.setUnsupportedSections(unsupportedSections.isEmpty() ? null : unsupportedSections);
        v.setLastCommand(ConfigStatusView.LastCommand.from(latest));
        return Response.OK(v);
    }

    // =================================================================================================================
    @ApiOperation(value = "Configuration sync summary", notes = "Per configuration: how many devices applied its current revision.")
    @GET
    @Path("/configurations/syncSummary")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getSyncSummary() {
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) return Response.PERMISSION_DENIED();
        Map<Integer, DesiredConfig> documentByConfig = new HashMap<>();
        Map<Integer, ConfigSyncSummary> out = new LinkedHashMap<>();
        Set<String> accessible = deviceDAO.getDeviceNumbersAccessibleToUser();
        for (DeviceSyncRow row : commandDAO.listDevicesForSync(customerId.get())) {
            if (!accessible.contains(row.getDeviceNumber())) continue;
            Integer cfgId = row.getConfigurationId();
            ConfigSyncSummary s = out.computeIfAbsent(cfgId, id -> { ConfigSyncSummary x = new ConfigSyncSummary(); x.setConfigurationId(id); return x; });
            if (row.isWiped()) {
                s.setWiped(s.getWiped() + 1);
                continue;
            }
            s.setTotal(s.getTotal() + 1);
            // containsKey/put, not computeIfAbsent: a configuration whose plugin fails has a null document, which
            // computeIfAbsent wouldn't keep, so the document would be rebuilt (and fail again) for every device on it.
            if (!documentByConfig.containsKey(cfgId)) {
                Device probe = new Device(); probe.setConfigurationId(cfgId); probe.setCustomerId(customerId.get());
                documentByConfig.put(cfgId, configReconciler.statusDocument(probe));
            }
            DesiredConfig doc = documentByConfig.get(cfgId);
            Set<String> tokens = AgentCapabilityTokens.flatten(row.getCapabilitiesJson());
            // Per device: an agent without app permission support is compared with what it can apply.
            String current = ConfigReconciler.statusRevision(doc, tokens);
            boolean supported = AgentCapabilityTokens.isAllowed(DesiredConfigBuilder.CAPABILITY, tokens);
            List<String> unsupportedSections = supported
                    ? ConfigReconciler.unsupportedSections(doc, tokens, row.getAppliedConfigRevision())
                    : Collections.emptyList();
            boolean matchesCurrent = ConfigSyncState.matchesCurrentRevision(
                    current, row.getLastApplyPayload(), row.getLastApplyDetail());
            ConfigSyncState.State syncState = ConfigSyncState.classify(
                    cfgId,
                    false,
                    supported,
                    unsupportedSections,
                    current,
                    row.getAppliedConfigRevision(),
                    row.getLastApplyStatus(),
                    row.getLastApplyDetail(),
                    matchesCurrent);
            switch (syncState) {
                case UNSUPPORTED:
                    s.setUnsupported(s.getUnsupported() + 1);
                    break;
                case IN_SYNC:
                    s.setInSync(s.getInSync() + 1);
                    break;
                case IN_SYNC_DEFERRED:
                    s.setInSync(s.getInSync() + 1);
                    s.setDeferred(s.getDeferred() + 1);
                    break;
                case APPLY_FAILED:
                    s.setOutOfSync(s.getOutOfSync() + 1);
                    s.setFailed(s.getFailed() + 1);
                    break;
                case NEVER_SEEN:
                    s.setNeverSeen(s.getNeverSeen() + 1);
                    break;
                default:
                    s.setOutOfSync(s.getOutOfSync() + 1);
                    break;
            }
        }
        return Response.OK(new ArrayList<>(out.values()));
    }

    // =================================================================================================================
    @ApiOperation(value = "Device telemetry", notes = "Latest full census snapshot (JSON) reported by the agent.")
    @GET
    @Path("/devices/{deviceId}/telemetry")
    @Produces(MediaType.APPLICATION_JSON)
    public Response getTelemetry(@PathParam("deviceId") String deviceId) {
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        if (!deviceDAO.isAccessibleToUser(device)) {
            return Response.PERMISSION_DENIED();
        }
        com.hmdm.persistence.domain.DeviceState s = commandDAO.getState(deviceId);
        String json = s == null ? null : s.getTelemetry();
        try {
            return Response.OK(json == null ? null
                    : new com.fasterxml.jackson.databind.ObjectMapper().readTree(json));
        } catch (Exception e) {
            return Response.OK(null);
        }
    }

    // =================================================================================================================
    @ApiOperation(value = "Device events", notes = "Agent lifecycle event timeline, newest first.")
    @GET
    @Path("/devices/{deviceId}/events")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listEvents(@PathParam("deviceId") String deviceId,
                               @QueryParam("since") Long since,
                               @QueryParam("limit") Integer limit) {
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        if (!deviceDAO.isAccessibleToUser(device)) {
            return Response.PERMISSION_DENIED();
        }
        long sinceMillis = since == null ? 0L : since;
        int cap = limit == null ? 200 : Math.min(limit, 500);
        return Response.OK(commandDAO.listEvents(deviceId, sinceMillis, cap));
    }

    // =================================================================================================================
    @ApiOperation(value = "Command history", notes = "Command lifecycle history for a device, newest first. "
            + "Payloads are never returned (they can embed secrets); app commands carry the package as 'subject'. "
            + "'origin' says who created a command (user, support or server; absent before 0.7.0). Users with the "
            + "settings permission also get 'createdByLogin' (who signed in; not for support) and 'createdAs' (the "
            + "account they signed in as); without it, support reads as user.")
    @GET
    @Path("/devices/{deviceId}/commands")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listCommands(@PathParam("deviceId") String deviceId,
                                 @QueryParam("since") Long since) {
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        if (!deviceDAO.isAccessibleToUser(device)) {
            return Response.PERMISSION_DENIED();
        }
        long sinceMillis = since == null ? 0L : since;
        return Response.OK(CommandHistoryView.fromAll(commandDAO.listHistory(deviceId, sinceMillis, 200),
                Actor.loginsVisible()));
    }

    // =================================================================================================================
    @ApiOperation(value = "Location history", notes = "Recent location breadcrumb trail for a device, newest first.")
    @GET
    @Path("/devices/{deviceId}/locations")
    @Produces(MediaType.APPLICATION_JSON)
    public Response listLocations(@PathParam("deviceId") String deviceId,
                                  @QueryParam("since") Long since) {
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        if (!deviceDAO.isAccessibleToUser(device)) {
            return Response.PERMISSION_DENIED();
        }
        long sinceMillis = since == null ? 0L : since;
        return Response.OK(commandDAO.listLocations(deviceId, sinceMillis, 500));
    }

    // =================================================================================================================
    @ApiOperation(value = "Retry configuration apply", notes = "Queues the device's configuration (config.apply) now, "
            + "without the hour the server otherwise waits after a failed attempt, and wakes the device. Answers "
            + "{result, connected, powerMode}: result is queued, alreadyQueued (one is on its way: the device is woken for it), "
            + "inSync, appPermissionsUnsupported (the device applied all but the app permission rules, which its "
            + "agent can't apply), sectionsUnsupported (the device applied all but section(s) its agent can't apply), "
            + "unsupported (the agent can't apply configurations), noConfiguration or "
            + "buildFailed (the configuration can't be built: see the server log); connected is false when the device has no live "
            + "connection, so it gets the configuration at its next check-in; powerMode is the connection mode the "
            + "device last reported (adaptive holds the connection only while the screen is on or it charges).")
    @POST
    @Path("/devices/{deviceId}/retryConfig")
    @Produces(MediaType.APPLICATION_JSON)
    public Response retryConfig(@PathParam("deviceId") String deviceId) {
        if (!canEditDevices("retry configuration apply")) {
            return Response.PERMISSION_DENIED();
        }
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        Response refused = queueRefusal(device);
        if (refused != null) {
            return refused;
        }
        ConfigReconciler.Retry result;
        try {
            result = configReconciler.retryNow(device, System.currentTimeMillis());
        } catch (DeviceGoneException e) {
            return deviceGone(deviceId, "retry configuration apply");
        }
        Map<String, Object> reach = reach(deviceId);
        if (result == ConfigReconciler.Retry.QUEUED || result == ConfigReconciler.Retry.ALREADY_QUEUED) {
            wakeHub.wake(deviceId, "commands");
        }
        logger.info("Retry apply for device {} by user {}: {}", deviceId,
                SecurityContext.get().getCurrentUser().map(u -> u.getLogin()).orElse("?"), result);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("result", retryResultName(result));
        body.putAll(reach);
        return Response.OK(body);
    }

    /**
     * The API's name for a retry result: queued, alreadyQueued, inSync, appPermissionsUnsupported,
     * sectionsUnsupported, unsupported, noConfiguration, buildFailed.
     */
    static String retryResultName(ConfigReconciler.Retry result) {
        switch (result) {
            case QUEUED: return "queued";
            case ALREADY_QUEUED: return "alreadyQueued";
            case IN_SYNC: return "inSync";
            case APP_PERMISSIONS_UNSUPPORTED: return "appPermissionsUnsupported";
            case SECTIONS_UNSUPPORTED: return "sectionsUnsupported";
            case UNSUPPORTED: return "unsupported";
            case BUILD_FAILED: return "buildFailed";
            default: return "noConfiguration";
        }
    }

    /** Maximum number of explicit deviceIds accepted in one bulk force-sync request. */
    static final int MAX_BULK_SYNC_DEVICES = 1000;

    // =================================================================================================================
    @ApiOperation(value = "Force sync for many devices",
            notes = "Wakes live devices specified by deviceIds (at most 1000) or by configurationId (exactly one must "
                    + "be set). Optional mode accepts commands (default) or interactive. Devices that are unknown, "
                    + "inaccessible or marked wiped are skipped. Answers {woken, notConnected, skipped}.")
    @POST
    @Path("/bulk/sync")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response forceSyncBulk(AgentBulkSyncRequest req) {
        if (!canEditDevices("bulk force sync")) {
            return Response.PERMISSION_DENIED();
        }
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        boolean hasDeviceIds = req != null && req.getDeviceIds() != null && !req.getDeviceIds().isEmpty();
        boolean hasConfigurationId = req != null && req.getConfigurationId() != null;
        if (hasDeviceIds == hasConfigurationId) {
            return Response.ERROR("error.agent.sync.invalidTarget");
        }
        final String resolvedMode;
        try {
            resolvedMode = resolveSyncMode(req.getMode());
        } catch (ValidationException e) {
            return Response.ERROR(e.getErrorKey());
        }

        int woken = 0;
        int notConnected = 0;
        int skipped = 0;

        if (hasDeviceIds) {
            if (req.getDeviceIds().size() > MAX_BULK_SYNC_DEVICES) {
                return Response.ERROR("error.agent.sync.tooMany");
            }
            Set<Integer> uniqueIds = new LinkedHashSet<>();
            for (Integer id : req.getDeviceIds()) {
                if (id != null) {
                    uniqueIds.add(id);
                }
            }
            if (uniqueIds.isEmpty()) {
                return Response.ERROR("error.agent.sync.invalidTarget");
            }
            for (Integer id : uniqueIds) {
                Device device = unsecureDAO.getDeviceById(id);
                if (device == null || device.getCustomerId() != customerId.get()
                        || !deviceDAO.isAccessibleToUser(device)
                        || AdminCommandPolicy.refusalFor(device) != null) {
                    skipped++;
                    continue;
                }
                if (wakeHub.wake(device.getNumber(), resolvedMode)) {
                    woken++;
                } else {
                    notConnected++;
                }
            }
        } else {
            Integer configurationId = req.getConfigurationId();
            com.hmdm.persistence.domain.Configuration cfg = unsecureDAO.getConfigurationById(configurationId);
            if (cfg == null || cfg.getCustomerId() != customerId.get()
                    || !deviceDAO.isConfigurationUsableByUser(configurationId)) {
                return Response.ERROR("error.configuration.not.found");
            }
            List<Device> cfgDevices = unsecureDAO.getAllConfigurationDevices(configurationId, customerId.get());
            if (cfgDevices != null) {
                for (Device device : cfgDevices) {
                    if (device == null || device.getCustomerId() != customerId.get()
                            || !deviceDAO.isAccessibleToUser(device)) {
                        continue;
                    }
                    if (AdminCommandPolicy.refusalFor(device) != null) {
                        skipped++;
                        continue;
                    }
                    if (wakeHub.wake(device.getNumber(), resolvedMode)) {
                        woken++;
                    } else {
                        notConnected++;
                    }
                }
            }
        }

        logger.info("Bulk force sync (mode={}, config={}): {} woken, {} not connected, {} skipped",
                resolvedMode, req.getConfigurationId(), woken, notConnected, skipped);
        return Response.OK(new AgentBulkSyncResponse(woken, notConnected, skipped));
    }

    // =================================================================================================================
    @ApiOperation(value = "Force sync", notes = "Wake the device now so it pulls pending commands + reports state. " +
            "An optional mode query parameter accepts commands (default) or interactive (triggers the agent's 2.5s " +
            "fast-sync loop for 120s while an operator watches); any other value is refused with HTTP 400 " +
            "(error.agent.sync.invalidMode). Answers {connected, powerMode}: connected is false when the device has " +
            "no live connection, so the wake can't reach it and it syncs at its next check-in; powerMode is the " +
            "connection mode it last reported (adaptive holds the connection only while the screen is on or it " +
            "charges), left out when unknown.")
    @POST
    @Path("/devices/{deviceId}/sync")
    @Produces(MediaType.APPLICATION_JSON)
    public Response forceSync(@PathParam("deviceId") String deviceId, @QueryParam("mode") String mode) {
        if (!canEditDevices("force sync")) {
            return Response.PERMISSION_DENIED();
        }
        Optional<Integer> customerId = SecurityContext.get().getCurrentCustomerId();
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        final String resolvedMode;
        try {
            resolvedMode = resolveSyncMode(mode);
        } catch (ValidationException e) {
            throw badRequest(e.getErrorKey());
        }
        Device device = unsecureDAO.getDeviceByNumber(deviceId);
        if (device == null) {
            return Response.ERROR("error.agent.device.unknown");
        }
        if (!deviceDAO.isAccessibleToUser(device)) {
            return Response.PERMISSION_DENIED();
        }
        // The wake is dropped without a live socket: say so, so the console doesn't report a sync that can't happen.
        Map<String, Object> reach = reach(device.getNumber());
        wakeHub.wake(device.getNumber(), resolvedMode);
        return Response.OK(reach);
    }

    /**
     * Resolves the optional {@code mode} query parameter on force sync: omitted ({@code null}) or {@code "commands"}
     * sends the standard {@code commands} wake; {@code "interactive"} triggers the agent's fast-sync loop; anything
     * else is refused with {@code error.agent.sync.invalidMode}.
     */
    static String resolveSyncMode(String mode) {
        if (mode == null || "commands".equals(mode)) {
            return "commands";
        }
        if ("interactive".equals(mode)) {
            return "interactive";
        }
        throw new ValidationException("error.agent.sync.invalidMode");
    }

    /** A 400 with the usual ERROR envelope, so the console maps {@code errorKey} to words. */
    private static BadRequestException badRequest(String errorKey) {
        return new BadRequestException(javax.ws.rs.core.Response.status(javax.ws.rs.core.Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(Response.ERROR(errorKey))
                .build());
    }

    /**
     * Whether a wake reaches the device now ({@code connected}: it holds the wake socket), the connection mode it
     * last reported ({@code powerMode}, left out when unknown), and its anchored scheduled quiet window
     * ({@code quietFrom} and {@code quietUntil}, left out when unscheduled).
     */
    private Map<String, Object> reach(String deviceNumber) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("connected", wakeHub.isOnline(deviceNumber));
        DeviceState state = commandDAO.getState(deviceNumber);
        if (state != null) {
            if (state.getPowerMode() != null) {
                body.put("powerMode", state.getPowerMode());
            }
            if (state.getQuietFrom() != null) {
                body.put("quietFrom", state.getQuietFrom());
            }
            if (state.getQuietUntil() != null) {
                body.put("quietUntil", state.getQuietUntil());
            }
        }
        return body;
    }
}
