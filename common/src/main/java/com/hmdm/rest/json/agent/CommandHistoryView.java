package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.security.Actor;
import com.hmdm.util.CommandPayloads;
import lombok.Getter;
import lombok.Setter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One row of a device's command history as the console sees it. Deliberately has NO payload: payloads carry secrets
 * in plain text ({@code device.passcodeReset} the new device passcode; {@code config.apply} and {@code kiosk.enter}
 * the kiosk exit password as entered), and the history is readable by every user of the customer.
 * {@link #subject} is a safe, server-derived label instead.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CommandHistoryView {
    private Integer id;
    private String type;
    private String status;
    private String detail;
    private Long createdAt;
    private Long deliveredAt;
    private Long completedAt;
    /** When a pending command expires (epoch ms); absent once delivered or ended. */
    private Long expiresAt;
    /** The package an {@code app.install}/{@code app.uninstall} targets; null for every other type. */
    private String subject;
    /** Who created it ({@link Actor}): {@code user}, {@code support} or {@code server}; absent on rows from before
     *  0.7.0. Logins only when {@code showLogins}; {@code support} reads as {@code user} without them. */
    private String origin;
    private String createdByLogin;
    private String createdAs;
    /** True for a Return to configured kiosk ({@code kiosk.enter} the server built); absent otherwise. */
    private Boolean configured;
    /** Only in the answer to queueing it: the requiresCapability the device's agent doesn't report yet. */
    private String missingCapability;

    /** @param showLogins whether the viewer may see who by login ({@link Actor#loginsVisible}) */
    public static CommandHistoryView from(AgentCommand c, boolean showLogins) {
        CommandHistoryView v = new CommandHistoryView();
        v.setId(c.getId());
        v.setType(c.getType());
        v.setStatus(c.getStatus());
        v.setDetail(c.getDetail());
        v.setCreatedAt(c.getCreatedAt());
        v.setDeliveredAt(c.getDeliveredAt());
        v.setCompletedAt(c.getCompletedAt());
        if ("pending".equals(c.getStatus()) && c.getCreatedAt() != null) {
            v.setExpiresAt(c.getCreatedAt() + AgentCommandDAO.DEFAULT_PENDING_TTL_MS);
        }
        v.setSubject(subjectOf(c.getType(), c.getPayload()));
        if (c.isConfigured()) v.setConfigured(true);
        boolean support = Actor.SUPPORT.equals(c.getOrigin());
        v.setOrigin(support && !showLogins ? Actor.USER : c.getOrigin());
        if (showLogins) {
            v.setCreatedByLogin(support ? null : c.getCreatedByLogin());
            v.setCreatedAs(c.getCreatedAs());
        }
        return v;
    }

    public static List<CommandHistoryView> fromAll(List<AgentCommand> rows, boolean showLogins) {
        if (rows == null || rows.isEmpty()) return Collections.emptyList();
        List<CommandHistoryView> out = new ArrayList<CommandHistoryView>(rows.size());
        for (AgentCommand c : rows) out.add(from(c, showLogins));
        return out;
    }

    /**
     * The history label for a command: its target package for {@code app.install}/{@code app.uninstall}
     * (exact type match — command types are exact strings across the protocol), null for every other type.
     * Never throws; the payload parsing rules live in {@link CommandPayloads#packageNameOf}.
     */
    public static String subjectOf(String type, String payloadJson) {
        if (!"app.install".equals(type) && !"app.uninstall".equals(type)) return null;
        return CommandPayloads.packageNameOf(payloadJson);
    }
}
