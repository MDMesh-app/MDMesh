/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.resource;

import com.hmdm.notification.AgentWakeHub;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.DeviceGoneException;
import com.hmdm.persistence.RolloutDAO;
import com.hmdm.persistence.UnsecureDAO;
import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.domain.RolloutDeviceRow;
import com.hmdm.rest.json.Response;
import com.hmdm.rest.resource.support.RolloutRequeuer;
import com.hmdm.security.SecurityContext;
import com.hmdm.util.RolloutProgress;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import javax.ws.rs.Consumes;
import javax.ws.rs.GET;
import javax.ws.rs.POST;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.core.MediaType;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * <p>Admin resource for staged agent-APK rollouts (canary → fleet). Reuses the opaque
 * {@code app.install}/{@code app.silentInstall} OTA path — the command is enqueued exactly like
 * {@link AgentAdminResource#queueCommand}; progress is derived from each device's reported
 * {@code agentVersion}. Both stages are admin-gated; one active rollout per customer.</p>
 */
@Singleton
@Path("/private/agent/v1/rollout")
@Api(tags = {"Agent v1 rollout"})
public class RolloutResource {

    private static final Logger logger = LoggerFactory.getLogger(RolloutResource.class);
    private static final String AGENT_PACKAGE = "com.mdmesh.agent";

    private RolloutDAO rolloutDAO;
    private DeviceDAO deviceDAO;
    private UnsecureDAO unsecureDAO;
    private RolloutRequeuer requeuer;
    private AgentWakeHub wakeHub;
    private String baseUrl;

    public RolloutResource() {
    }

    @Inject
    public RolloutResource(RolloutDAO rolloutDAO, DeviceDAO deviceDAO, RolloutRequeuer requeuer, AgentWakeHub wakeHub,
                           @Named("base.url") String baseUrl, UnsecureDAO unsecureDAO) {
        this.rolloutDAO = rolloutDAO;
        this.deviceDAO = deviceDAO;
        this.unsecureDAO = unsecureDAO;
        this.requeuer = requeuer;
        this.wakeHub = wakeHub;
        this.baseUrl = baseUrl;
    }

    /**
     * <p>Rollout mutations enqueue {@code app.install} commands on the customer's devices, so they need
     * {@code edit_devices} like {@link AgentAdminResource#queueCommand}. The operating profile decides
     * whether the Shared platform operator or customer admin manages rollouts.</p>
     */
    private boolean canEditDevices(String action) {
        if (!canViewRollouts()) return false;
        if (SecurityContext.get().hasPermission("edit_devices")) {
            return true;
        }
        logger.warn("Permission denied: {} requires edit_devices (user {})", action,
                SecurityContext.get().getCurrentUser().map(u -> u.getLogin()).orElse("?"));
        return false;
    }

    private boolean canViewRollouts() {
        if (!unsecureDAO.isSharedInstallation()) return true;
        SecurityContext context = SecurityContext.get();
        if (context.isSuperAdmin()) return !context.isServiceProviderOperator();
        return context.getCurrentUser().map(unsecureDAO::mayManageCustomerAgentRollouts).orElse(false);
    }

    /** The fleet stage reaches every device of the customer, so it is only for users not limited to some device groups. */
    private static boolean canReachWholeFleet(String action) {
        if (SecurityContext.get().canReachAllDevices()) {
            return true;
        }
        logger.warn("Permission denied: {} requires access to all devices (user {})", action,
                SecurityContext.get().getCurrentUser().map(u -> u.getLogin()).orElse("?"));
        return false;
    }

    /** Request body for creating a rollout. */
    public static class CreateRolloutRequest {
        private String targetVersion;
        private String packageName;
        private Integer apkVersionCode;
        private String apkSha256;
        private List<String> canaryDeviceNumbers;
        // NOTE: apkUrl is deliberately NOT accepted from the client — it is built server-side from
        // base.url so a rollout can never be pointed at an attacker-controlled APK host.

        public String getTargetVersion() { return targetVersion; }
        public void setTargetVersion(String v) { this.targetVersion = v; }
        public String getPackageName() { return packageName; }
        public void setPackageName(String v) { this.packageName = v; }
        public Integer getApkVersionCode() { return apkVersionCode; }
        public void setApkVersionCode(Integer v) { this.apkVersionCode = v; }
        public String getApkSha256() { return apkSha256; }
        public void setApkSha256(String v) { this.apkSha256 = v; }
        public List<String> getCanaryDeviceNumbers() { return canaryDeviceNumbers; }
        public void setCanaryDeviceNumbers(List<String> v) { this.canaryDeviceNumbers = v; }
    }

    // =================================================================================================================
    @ApiOperation(value = "Create rollout", notes = "Start a canary-stage agent-APK rollout to the selected devices.")
    @POST
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    public Response create(CreateRolloutRequest body, @QueryParam("customerId") Integer requestedCustomerId) {
        if (!canEditDevices("create rollout")) {
            return Response.PERMISSION_DENIED();
        }
        // One active rollout per customer: a group-limited user must not hold it for the whole fleet
        if (!canReachWholeFleet("create rollout")) {
            return Response.PERMISSION_DENIED();
        }
        Optional<Integer> customerId = resolveCustomer(requestedCustomerId);
        if (!customerId.isPresent()) {
            return Response.PERMISSION_DENIED();
        }
        if (body == null || isBlank(body.getTargetVersion()) || isBlank(body.getPackageName())
                || body.getApkVersionCode() == null) {
            return Response.ERROR("error.rollout.invalid");
        }
        // Require a full SHA-256 — the device verifies the APK against it; never roll out unverified.
        if (body.getApkSha256() == null || !body.getApkSha256().matches("[0-9a-fA-F]{64}")) {
            return Response.ERROR("error.rollout.sha256");
        }
        if (body.getCanaryDeviceNumbers() == null || body.getCanaryDeviceNumbers().isEmpty()) {
            return Response.ERROR("error.rollout.canary.empty");
        }
        int cust = customerId.get();
        if (rolloutDAO.findActiveByCustomer(cust) != null) {
            return Response.ERROR("error.rollout.active");
        }
        // Build the APK URL server-side from THIS deployment's base URL — the client never supplies a
        // host, so a rollout cannot be pointed at an attacker-controlled APK (the mirror is at
        // /update/agent.apk, proxied to the supervisor by Caddy).
        String apkUrl = baseUrl.replaceAll("/+$", "") + "/update/agent.apk?v=" + body.getApkVersionCode();

        // The canary set: only device numbers of this customer that the user may access. Nothing is created
        // when none is left.
        List<RolloutDeviceRow> rows = visibleDevices(cust);
        Set<String> customerNumbers = new HashSet<>();
        for (RolloutDeviceRow row : rows) customerNumbers.add(row.getDeviceNumber());
        Set<String> canary = new HashSet<>(body.getCanaryDeviceNumbers());
        canary.retainAll(customerNumbers);
        if (canary.isEmpty()) {
            return Response.ERROR("error.rollout.canary.empty");
        }

        long now = System.currentTimeMillis();
        AgentRollout r = new AgentRollout();
        r.setCustomerId(cust);
        r.setTargetVersion(body.getTargetVersion());
        r.setPackageName(body.getPackageName());
        r.setApkUrl(apkUrl);
        r.setApkSha256(body.getApkSha256());
        r.setApkVersionCode(body.getApkVersionCode());
        r.setStage("canary");
        r.setCreatedAt(now);
        r.setUpdatedAt(now);
        try {
            rolloutDAO.insertRollout(r);
        } catch (Exception e) {
            // The partial unique index (one active rollout per customer) closes the check-then-act
            // race above: two concurrent creates → the loser lands here, not on a duplicate rollout.
            logger.info("Rollout create lost the single-active race for customer {}", cust);
            return Response.ERROR("error.rollout.active");
        }

        // Persist the canary set
        for (String n : canary) {
            try {
                rolloutDAO.insertCanary(r.getId(), n);
            } catch (DeviceGoneException e) {
                // Deleted since the canary set was read: not in the canary, and not queued below.
                logger.warn("Rollout {}: canary device {} was deleted meanwhile, skipped", r.getId(), n);
            }
        }

        // Enqueue to the eligible canary devices (skips already-updated / pending / ineligible).
        Set<String> pending = rolloutDAO.listPendingInstallNumbers(cust, r.getPackageName());
        List<RolloutDeviceRow> canaryRows = filter(rows, canary, true);
        int queued = enqueueEligible(r, canaryRows, pending);
        logger.info("Rollout {} created for customer {} (canary {}, queued {})", r.getId(), cust, canary.size(), queued);
        return Response.OK(buildView(r));
    }

    // =================================================================================================================
    @ApiOperation(value = "Promote to fleet", notes = "Advance a canary rollout to the rest of the fleet.")
    @POST
    @Path("/{id}/promote")
    @Produces(MediaType.APPLICATION_JSON)
    public Response promote(@PathParam("id") int id, @QueryParam("customerId") Integer requestedCustomerId) {
        if (!canEditDevices("promote rollout")) return Response.PERMISSION_DENIED();
        if (!canReachWholeFleet("promote rollout")) return Response.PERMISSION_DENIED();
        Optional<Integer> customerId = resolveCustomer(requestedCustomerId);
        if (!customerId.isPresent()) return Response.PERMISSION_DENIED();
        AgentRollout r = rolloutDAO.findById(id);
        if (r == null || !customerId.get().equals(r.getCustomerId())) return Response.PERMISSION_DENIED();
        if (!"canary".equals(r.getStage())) return Response.ERROR("error.rollout.stage");

        // Compare-and-set: a cancel, or the whole-fleet canary completing, may have moved it since the read above.
        if (!rolloutDAO.moveStage(r.getId(), "canary", "fleet")) return Response.ERROR("error.rollout.stage");
        r.setStage("fleet");

        int cust = customerId.get();
        List<RolloutDeviceRow> rows = rolloutDAO.listCustomerDevices(cust);
        Set<String> canary = new HashSet<>(rolloutDAO.listCanaryNumbers(r.getId()));
        Set<String> pending = rolloutDAO.listPendingInstallNumbers(cust, r.getPackageName());
        List<RolloutDeviceRow> fleetRows = filter(rows, canary, false); // everyone NOT in canary
        int queued = enqueueEligible(r, fleetRows, pending);
        logger.info("Rollout {} promoted to fleet (queued {})", r.getId(), queued);
        return Response.OK(buildView(r));
    }

    // =================================================================================================================
    @ApiOperation(value = "Cancel/finish rollout", notes = "Stop offering the update (in-flight installs run their course).")
    @POST
    @Path("/{id}/cancel")
    @Produces(MediaType.APPLICATION_JSON)
    public Response cancel(@PathParam("id") int id, @QueryParam("customerId") Integer requestedCustomerId) {
        if (!canEditDevices("cancel rollout")) return Response.PERMISSION_DENIED();
        if (!canReachWholeFleet("cancel rollout")) return Response.PERMISSION_DENIED();
        Optional<Integer> customerId = resolveCustomer(requestedCustomerId);
        if (!customerId.isPresent()) return Response.PERMISSION_DENIED();
        AgentRollout r = rolloutDAO.findById(id);
        if (r == null || !customerId.get().equals(r.getCustomerId())) return Response.PERMISSION_DENIED();
        rolloutDAO.cancelActive(r.getId()); // a rollout that already finished keeps "done"
        return Response.OK();
    }

    // =================================================================================================================
    @ApiOperation(value = "Active rollout", notes = "The current canary/fleet rollout for this customer + progress, or null.")
    @GET
    @Path("/active")
    @Produces(MediaType.APPLICATION_JSON)
    public Response active(@QueryParam("customerId") Integer requestedCustomerId) {
        if (!canViewRollouts()) return Response.PERMISSION_DENIED();
        Optional<Integer> customerId = resolveCustomer(requestedCustomerId);
        if (!customerId.isPresent()) return Response.PERMISSION_DENIED();
        AgentRollout r = completeCanaryWhenItIsTheWholeFleet(rolloutDAO.findActiveByCustomer(customerId.get()));
        return Response.OK(r == null ? null : buildView(r));
    }

    /**
     * Summarize visible devices against a supervisor-mirrored agent version even after a rollout
     * is done. This lets the console avoid offering the same APK again when all update-capable
     * devices already report it.
     */
    @GET
    @Path("/summary")
    @Produces(MediaType.APPLICATION_JSON)
    @ApiOperation(value = "Rollout target summary", notes = "Counts devices current, pending, outstanding, or ineligible for an agent version.")
    public Response summary(@QueryParam("targetVersion") String targetVersion,
                            @QueryParam("customerId") Integer requestedCustomerId) {
        if (!canViewRollouts()) return Response.PERMISSION_DENIED();
        Optional<Integer> customerId = resolveCustomer(requestedCustomerId);
        if (!customerId.isPresent()) return Response.PERMISSION_DENIED();
        if (isBlank(targetVersion)) return Response.ERROR("error.rollout.invalid");

        List<RolloutDeviceRow> rows = visibleDevices(customerId.get());
        RolloutProgress.Counts counts = RolloutProgress.counts(targetVersion, rows,
                rolloutDAO.listPendingInstallNumbers(customerId.get(), AGENT_PACKAGE));

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("targetVersion", targetVersion);
        view.put("progress", counts);
        view.put("complete", RolloutProgress.isComplete(counts));
        return Response.OK(view);
    }

    @GET
    @Path("/devices")
    @Produces(MediaType.APPLICATION_JSON)
    @ApiOperation(value = "Canary candidates for a Trusted Family customer")
    public Response devices(@QueryParam("customerId") Integer requestedCustomerId, @QueryParam("q") String query) {
        if (!canEditDevices("list canary candidates") || !unsecureDAO.isSharedInstallation()
                || !SecurityContext.get().isSuperAdmin()) return Response.PERMISSION_DENIED();
        Optional<Integer> customerId = resolveCustomer(requestedCustomerId);
        if (!customerId.isPresent()) return Response.PERMISSION_DENIED();

        String filter = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> items = new ArrayList<>();
        int total = 0;
        List<RolloutDeviceRow> rows = new ArrayList<>(rolloutDAO.listCustomerDevices(customerId.get()));
        rows.sort(Comparator.comparing(RolloutDeviceRow::getDeviceNumber));
        for (RolloutDeviceRow row : rows) {
            String description = row.getDescription();
            if (!row.getDeviceNumber().toLowerCase(Locale.ROOT).contains(filter)
                    && (description == null || !description.toLowerCase(Locale.ROOT).contains(filter))) continue;
            total++;
            if (items.size() == 200) continue;
            Map<String, Object> device = new LinkedHashMap<>();
            device.put("number", row.getDeviceNumber());
            device.put("description", description);
            device.put("lastUpdate", row.getLastUpdate());
            items.add(device);
        }
        return Response.OK(Map.of("items", items, "totalItemsCount", total));
    }

    /** Shared operators must explicitly choose an active customer. Other callers are scoped to their own. */
    private Optional<Integer> resolveCustomer(Integer requestedCustomerId) {
        SecurityContext context = SecurityContext.get();
        if (unsecureDAO.isSharedInstallation() && context.isSuperAdmin()) {
            return requestedCustomerId != null && unsecureDAO.canManageCustomerAsTrustedOperator(requestedCustomerId)
                    ? Optional.of(requestedCustomerId) : Optional.empty();
        }
        return context.getCurrentCustomerId().filter(id -> requestedCustomerId == null || id.equals(requestedCustomerId));
    }

    private List<RolloutDeviceRow> visibleDevices(int customerId) {
        List<RolloutDeviceRow> rows = rolloutDAO.listCustomerDevices(customerId);
        if (unsecureDAO.isSharedInstallation() && SecurityContext.get().isSuperAdmin()) return rows;
        Set<String> accessible = deviceDAO.getDeviceNumbersAccessibleToUser();
        List<RolloutDeviceRow> visible = new ArrayList<>();
        for (RolloutDeviceRow row : rows) {
            if (accessible.contains(row.getDeviceNumber())) visible.add(row);
        }
        return visible;
    }

    // ---- helpers ----------------------------------------------------------------------------------------------------

    private static boolean isBlank(String s) { return s == null || s.trim().isEmpty(); }

    /** Rows whose membership in {@code set} equals {@code inSet}. */
    private static List<RolloutDeviceRow> filter(List<RolloutDeviceRow> rows, Set<String> set, boolean inSet) {
        List<RolloutDeviceRow> out = new ArrayList<>();
        for (RolloutDeviceRow row : rows) {
            if (set.contains(row.getDeviceNumber()) == inSet) out.add(row);
        }
        return out;
    }

    /** Queue an app.install for every OUTSTANDING device (eligible, not updated, not already pending). */
    private int enqueueEligible(AgentRollout r, List<RolloutDeviceRow> rows, Set<String> pending) {
        int n = 0;
        for (RolloutDeviceRow row : rows) {
            boolean hasPending = pending.contains(row.getDeviceNumber());
            if (RolloutProgress.classify(r.getTargetVersion(), row, hasPending) == RolloutProgress.Status.OUTSTANDING) {
                try {
                    if (enqueueInstall(r, row.getDeviceNumber())) n++;
                } catch (DeviceGoneException e) {
                    // Deleted since the device list was read: nothing to queue for it.
                    logger.warn("Rollout {}: device {} was deleted meanwhile, skipped", r.getId(), e.deviceNumber);
                }
            }
        }
        return n;
    }

    /**
     * A canary containing every customer device has nobody left to promote. Once that cohort has
     * settled, close it during the normal rollout-status refresh instead of leaving an active
     * rollout with a meaningless promotion action.
     *
     * <p>This writes from a GET that any user who can read the rollout makes, while promote and cancel need
     * edit_devices and whole-fleet reach. That is deliberate: the move to done follows from the devices' own reports,
     * changes no device, and is a compare-and-set from canary, so it never overrides a cancel or promote.
     *
     * @return the rollout to show: {@code r}, done when it just completed, or what is active now when another
     *         request moved it first
     */
    private AgentRollout completeCanaryWhenItIsTheWholeFleet(AgentRollout r) {
        if (r == null || !"canary".equals(r.getStage())) return r;
        List<RolloutDeviceRow> rows = rolloutDAO.listCustomerDevices(r.getCustomerId());
        Set<String> canary = new HashSet<>(rolloutDAO.listCanaryNumbers(r.getId()));
        if (!filter(rows, canary, false).isEmpty()) return r;

        Set<String> pending = rolloutDAO.listPendingInstallNumbers(r.getCustomerId(), r.getPackageName());
        RolloutProgress.Counts progress = RolloutProgress.counts(r.getTargetVersion(), filter(rows, canary, true), pending);
        if (!RolloutProgress.isComplete(progress)) return r;

        if (!rolloutDAO.moveStage(r.getId(), "canary", "done")) {
            return rolloutDAO.findActiveByCustomer(r.getCustomerId());
        }
        r.setStage("done");
        logger.info("Rollout {} completed in canary stage: every device was a settled canary", r.getId());
        return r;
    }

    /** @return false when the device already had it in flight (e.g. its check-in re-queued it a moment ago). */
    private boolean enqueueInstall(AgentRollout r, String deviceNumber) {
        if (!requeuer.enqueue(r, deviceNumber, System.currentTimeMillis())) return false;
        wakeHub.wake(deviceNumber, "commands");
        return true;
    }

    private Map<String, Object> buildView(AgentRollout r) {
        int cust = r.getCustomerId();
        // Progress counts only the devices the current user may access
        List<RolloutDeviceRow> rows = visibleDevices(cust);
        Set<String> pending = rolloutDAO.listPendingInstallNumbers(cust, r.getPackageName());
        Set<String> canary = new HashSet<>(rolloutDAO.listCanaryNumbers(r.getId()));
        List<RolloutDeviceRow> canaryRows = filter(rows, canary, true);
        List<RolloutDeviceRow> fleetRows = filter(rows, canary, false);
        boolean fleetStarted = "fleet".equals(r.getStage()) || "done".equals(r.getStage());

        Map<String, Object> progress = new LinkedHashMap<>();
        progress.put("stage", r.getStage());
        progress.put("targetVersion", r.getTargetVersion());
        progress.put("canary", RolloutProgress.counts(r.getTargetVersion(), canaryRows, pending));
        progress.put("fleet", fleetStarted ? RolloutProgress.counts(r.getTargetVersion(), fleetRows, pending) : null);
        // Devices outside the canary: 0 means a promote would reach nobody, so the console offers Finish instead.
        progress.put("others", fleetRows.size());

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", r.getId());
        view.put("targetVersion", r.getTargetVersion());
        view.put("packageName", r.getPackageName());
        view.put("apkVersionCode", r.getApkVersionCode());
        view.put("stage", r.getStage());
        view.put("createdAt", r.getCreatedAt());
        view.put("updatedAt", r.getUpdatedAt());
        view.put("progress", progress);
        return view;
    }
}
