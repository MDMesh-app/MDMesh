package com.hmdm.rest.resource.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.DeviceGoneException;
import com.hmdm.persistence.RolloutDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.persistence.domain.AgentRollout;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.RolloutDeviceRow;
import com.hmdm.util.RolloutProgress;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Inject;
import javax.inject.Singleton;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Queues a rollout's {@code app.install}, and from every check-in queues it again for a device the active rollout
 * still targets when none was queued, the last one expired before reaching it, or the last one failed or expired
 * after reaching it (the result was lost: the agent died mid-install, say) within {@link RolloutProgress#MAX_ATTEMPTS}. Without this, such a device shows "queued" forever,
 * since the rollout only enqueues on create and promote, and v0.3.2-and-older agents can lose a result.
 * A device that reports the target version gets the rollout's install still open there (or expired after reaching
 * it) ended as done.
 */
@Singleton
public class RolloutRequeuer {
    private static final Logger logger = LoggerFactory.getLogger(RolloutRequeuer.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final RolloutDAO rolloutDAO;

    @Inject
    public RolloutRequeuer(RolloutDAO rolloutDAO) {
        this.rolloutDAO = rolloutDAO;
    }

    /** Insert the rollout's app.install for one device unless it already has it in flight (the caller wakes it when
     *  it is not checking in right now). @return true when queued. */
    public boolean enqueue(AgentRollout r, String deviceNumber, long now) {
        AgentCommand cmd = new AgentCommand();
        cmd.setDeviceNumber(deviceNumber);
        cmd.setType("app.install");
        cmd.setPayload(installPayload(r));
        cmd.setRequiresCapability(RolloutProgress.INSTALL_CAPABILITY);
        cmd.setStatus("pending");
        cmd.setCreatedAt(now);
        cmd.setRolloutId(r.getId());
        return rolloutDAO.insertIfNotInFlight(cmd);
    }

    /** Called from check-in, after stale commands were expired. @return true when the update was queued.
     *  @throws com.hmdm.persistence.DeviceGoneException the device was deleted meanwhile; nothing else is thrown */
    public boolean requeue(Device device, long now) {
        try {
            if (device == null) return false;
            AgentRollout r = rolloutDAO.findActiveByCustomer(device.getCustomerId());
            if (r == null) return false;
            String number = device.getNumber();
            if (!"fleet".equals(r.getStage()) && !rolloutDAO.isCanary(r.getId(), number)) return false;
            // Steady state stays cheap: an updated or ineligible device stops here, before its commands are read (an
            // updated one only ends an install still open there, with one UPDATE).
            RolloutDeviceRow row = rolloutDAO.findDeviceRow(number);
            RolloutProgress.Status status = RolloutProgress.classify(r.getTargetVersion(), row, false);
            if (status == RolloutProgress.Status.UPDATED) {
                completeInstalls(r, number, row.getAgentVersion(), now);
                return false;
            }
            if (status != RolloutProgress.Status.OUTSTANDING) return false;
            // This rollout's commands for the device (queued since it was created); the newest one decides.
            AgentCommand latest = null;
            int attempts = 0;   // commands that reached the device
            for (AgentCommand c : rolloutDAO.listInstallsSince(number, r.getCreatedAt() == null ? 0L : r.getCreatedAt())) {
                if (c.getRolloutId() != null && !c.getRolloutId().equals(r.getId())) continue;
                if (!RolloutProgress.isFor(r.getPackageName(), c)) continue;
                if (latest == null) latest = c;   // newest first
                if (c.getDeliveredAt() != null) attempts++;
            }
            if (!RolloutProgress.shouldRequeue(latest == null ? null : latest.getStatus(),
                    latest != null && latest.getDeliveredAt() != null, attempts)) return false;
            if (!enqueue(r, number, now)) return false;
            logger.info("Rollout {}: app.install queued again for {} (last: {}, attempts: {})", r.getId(), number,
                    latest == null ? "none" : latest.getStatus(), attempts);
            return true;
        } catch (DeviceGoneException e) {
            throw e; // the device was deleted meanwhile: its caller answers as for an unknown device
        } catch (Exception e) {
            logger.warn("rollout requeue skipped for {}", device == null ? "?" : device.getNumber(), e);
            return false;
        }
    }

    /** Moves {@code r} from {@code from} to {@code done}, recording version-confirmed completion for
     *  {@code updatedVersions} (deviceNumber -> reported agent version) and retiring any remaining pending installs in
     *  one atomic transaction. @return false when another request moved or cancelled {@code r} first. */
    public boolean completeStage(AgentRollout r, String from, Map<String, String> updatedVersions, long now) {
        if (r == null || r.getId() == null || r.getCustomerId() == null) return false;
        Map<String, String> details = new LinkedHashMap<>();
        if (updatedVersions != null) {
            for (Map.Entry<String, String> entry : updatedVersions.entrySet()) {
                details.put(entry.getKey(), "agent reports version " + entry.getValue());
            }
        }
        return rolloutDAO.completeStage(r.getId(), r.getCustomerId(), from, installPayload(r),
                r.getCreatedAt() == null ? 0L : r.getCreatedAt(), now, details);
    }

    /** The device runs the target version or a newer one ({@code reported}): this rollout's app.install still open
     *  there, or expired after reaching it, did its job. The agent replaces itself while running it, so its result can
     *  be lost with the old process; without this the command stays delivered until the 6 h expiry and then reads as
     *  expired. One UPDATE that usually matches nothing. Also called when a whole-fleet canary moves to done, since
     *  a check-in after that finds no active rollout. */
    public void completeInstalls(AgentRollout r, String number, String reported, long now) {
        if (r == null || r.getId() == null || r.getCustomerId() == null) return;
        int ended = rolloutDAO.completeOpenInstalls(r.getId(), r.getCustomerId(), number, installPayload(r),
                r.getCreatedAt() == null ? 0L : r.getCreatedAt(), now, "agent reports version " + reported);
        if (ended > 0) {
            logger.info("Rollout {}: {} reports {}, its app.install ended as done ({})", r.getId(), number,
                    reported, ended);
        }
    }

    private static String installPayload(AgentRollout r) {
        ObjectNode p = MAPPER.createObjectNode();
        p.put("url", r.getApkUrl());
        p.put("packageName", r.getPackageName());
        if (r.getApkVersionCode() != null) p.put("versionCode", r.getApkVersionCode());
        if (r.getApkSha256() != null) p.put("sha256", r.getApkSha256());
        p.put("runAfterInstall", false);
        try {
            return MAPPER.writeValueAsString(p);
        } catch (Exception e) {
            return "{}"; // unreachable for a plain ObjectNode
        }
    }
}
