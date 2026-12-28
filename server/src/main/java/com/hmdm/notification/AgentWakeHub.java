/*
 * MDMesh agent wake hub: holds live device WebSocket sessions and fans out wake-only signals.
 */
package com.hmdm.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.util.CryptoUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.websocket.Session;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry of live agent WebSocket sessions (one per device number) plus the wake fan-out.
 *
 * <p>The wake payload is signal-only ({@code {"wake":"commands"}}) — never a command — so a leaked
 * connection reveals nothing; the device still authenticates its actual sync with its bearer secret. The frames are
 * pinned by {@code proto/vectors/wake-signal.json}, which the agent's tests read too.
 * Sessions are authenticated at connect via that same per-device secret (see {@link #validate}).</p>
 *
 * <p>A wake sent while the device has no socket is dropped, so {@link #register} replays it: a socket that registers
 * while the device has pending commands gets one {@code commands} wake at once, instead of the device waiting for its
 * floor check-in.</p>
 *
 * <p>Reached from the container-managed {@code AgentWakeEndpoint} via {@link #INSTANCE} (JSR-356
 * endpoints aren't Guice-instantiated); the hub is an eager singleton so {@code INSTANCE} is set at
 * boot, before any device can connect.</p>
 */
@Singleton
public class AgentWakeHub {

    private static final Logger log = LoggerFactory.getLogger(AgentWakeHub.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Static bridge for the container-created WebSocket endpoint. Set in the constructor. */
    public static volatile AgentWakeHub INSTANCE;

    private final AgentCommandDAO commandDAO;
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    @Inject
    public AgentWakeHub(AgentCommandDAO commandDAO) {
        this.commandDAO = commandDAO;
        INSTANCE = this;
    }

    /** Constant-time check of the presented secret against the stored per-device SHA-256 hash. */
    public boolean validate(String deviceNumber, String secret) {
        if (deviceNumber == null || secret == null) {
            return false;
        }
        String expectedHash = commandDAO.getDeviceSecretHash(deviceNumber);
        return expectedHash != null
                && CryptoUtil.constantTimeEquals(CryptoUtil.getSHA256String(secret), expectedHash);
    }

    public void register(String deviceNumber, Session session) {
        Session previous = sessions.put(deviceNumber, session);
        if (previous != null && previous != session && previous.isOpen()) {
            try { previous.close(); } catch (Exception ignored) { }
        }
        log.debug("Agent wake socket registered for {}", deviceNumber);

        // A wake may have been queued while the device was temporarily offline.
        // On reconnect, immediately wake the agent when commands are still pending.
        // Not capability-gated: a pending command the device can't run (check-in withholds it) wakes the device on
        // every reconnect until the check-in's lazy expiry drops it (60 min). Bounded and accepted.
        // Best-effort: this runs inside AgentWakeEndpoint.onOpen, and an exception escaping it makes
        // Tomcat close the socket that just authenticated. The floor check-in still picks the commands up.
        try {
            if (commandDAO.hasPending(deviceNumber)) {
                log.debug("Pending commands found after wake socket registration for {}", deviceNumber);
                wake(deviceNumber, "commands");
            }
        } catch (Exception e) {
            log.warn("Pending-commands check on wake socket registration failed for {}: {}",
                    deviceNumber, e.getMessage());
        }
    }

    public void unregister(String deviceNumber, Session session) {
        sessions.remove(deviceNumber, session);
    }

    public boolean isOnline(String deviceNumber) {
        if (deviceNumber == null) {
            return false;
        }
        Session s = sessions.get(deviceNumber);
        return s != null && s.isOpen();
    }

    /**
     * Send a wake-only signal to the device if connected. No-op when offline: the {@link #register} replay (or, failing
     * that, the floor check-in) picks the commands up once the device is back.
     *
     * @return {@code true} when a live WebSocket session was open and the wake frame was handed off to it
     */
    public boolean wake(String deviceNumber, String wakeKind) {
        if (deviceNumber == null) {
            return false;
        }
        Session s = sessions.get(deviceNumber);
        if (s == null || !s.isOpen()) {
            return false;
        }
        ObjectNode message = JSON.createObjectNode();
        if ("interactive".equals(wakeKind)) {
            message.put("wake", "interactive").put("ttlSec", 120);
        } else {
            message.put("wake", "commands");
        }
        try {
            s.getAsyncRemote().sendText(JSON.writeValueAsString(message));
            return true;
        } catch (Exception e) {
            log.warn("Agent wake send failed for {}: {}", deviceNumber, e.getMessage());
            return false;
        }
    }
}
