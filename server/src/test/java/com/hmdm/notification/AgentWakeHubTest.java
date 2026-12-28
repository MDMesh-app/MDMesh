package com.hmdm.notification;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hmdm.persistence.AgentCommandDAO;
import com.hmdm.persistence.domain.AgentCommand;
import com.hmdm.testsupport.LogCapture;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import javax.websocket.RemoteEndpoint;
import javax.websocket.Session;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Pins the wake replay in {@link AgentWakeHub#register}: a socket that registers while commands are pending gets one
 * {@code {"wake":"commands"}} at once (a wake sent while the device was offline was dropped), one with nothing pending
 * gets nothing, and a failing pending-commands read never escapes. If it escaped {@code AgentWakeEndpoint.onOpen},
 * Tomcat would close the socket that had just authenticated. The DAO and the session are hand-made fakes (the
 * {@link Proxy} pattern PluginDiscoveryTest uses), so no database or container is needed. The frames are the shared
 * {@code proto/vectors/wake-signal.json}, which the agent's WakeSignalTest reads too.
 */
public class AgentWakeHubTest {

    private static final String DEVICE = "dev-1";

    private final List<String> sent = new ArrayList<>();
    private boolean closed;
    private LogCapture log;

    @Before
    public void captureLog() {
        log = LogCapture.of(AgentWakeHub.class);
    }

    @After
    public void releaseLog() {
        log.close();
    }

    /** An open session that records what is sent on it and whether it was closed. */
    private Session session() {
        RemoteEndpoint.Async async = (RemoteEndpoint.Async) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{RemoteEndpoint.Async.class},
                (proxy, method, args) -> {
                    if ("sendText".equals(method.getName())) {
                        sent.add((String) args[0]);
                    }
                    return null;
                });
        return (Session) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Session.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "isOpen":
                            return !closed;
                        case "getAsyncRemote":
                            return async;
                        case "close":
                            closed = true;
                            return null;
                        default:
                            return null;
                    }
                });
    }

    /**
     * A DAO whose existence check answers {@code pending}, or throws when {@code pending} is null. The full
     * {@code listPending} read (every row with its payload) must not be used for the check.
     */
    private static AgentCommandDAO dao(Boolean pending) {
        return new AgentCommandDAO(null, null, null, null) {
            @Override
            public boolean hasPending(String deviceNumber) {
                if (pending == null) {
                    throw new IllegalStateException("database unavailable");
                }
                return pending;
            }

            @Override
            public List<AgentCommand> listPending(String deviceNumber) {
                throw new AssertionError("register must use hasPending, not listPending");
            }
        };
    }

    private static JsonNode vector() throws IOException {
        String path = "proto/vectors/wake-signal.json";
        for (File dir = new File(System.getProperty("basedir", ".")).getAbsoluteFile(); dir != null;
             dir = dir.getParentFile()) {
            if (new File(dir, path).isFile()) {
                return new ObjectMapper().readTree(new File(dir, path));
            }
        }
        throw new AssertionError(path + " not found above " + System.getProperty("basedir", "."));
    }

    /** The vector's frame for a wake kind. */
    private static String frame(String kind) throws IOException {
        for (JsonNode m : vector().get("messages")) {
            if (kind.equals(m.get("kind").asText())) {
                return m.get("text").asText();
            }
        }
        throw new AssertionError("no " + kind + " message in the vector");
    }

    @Test
    public void wakeSendsEachVectorFrameByteForByte() throws IOException {
        AgentWakeHub hub = new AgentWakeHub(dao(false));
        hub.register(DEVICE, session());
        JsonNode messages = vector().get("messages");
        assertTrue("the vector has messages", messages.size() > 0);

        for (JsonNode m : messages) {
            sent.clear();
            assertTrue(hub.wake(DEVICE, m.get("kind").asText()));
            assertEquals(Collections.singletonList(m.get("text").asText()), sent);
        }
    }

    @Test
    public void wakeReturnsFalseWhenOfflineClosedOrSendFails() {
        AgentWakeHub hub = new AgentWakeHub(dao(false));
        assertFalse(hub.wake(null, "commands"));
        assertFalse(hub.wake(DEVICE, "commands"));

        Session s = session();
        hub.register(DEVICE, s);
        assertTrue(hub.wake(DEVICE, "commands"));

        closed = true;
        assertFalse(hub.wake(DEVICE, "commands"));

        // Send failure returns false and logs a warning without throwing.
        RemoteEndpoint.Async failing = (RemoteEndpoint.Async) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{RemoteEndpoint.Async.class},
                (proxy, method, args) -> {
                    if ("sendText".equals(method.getName())) {
                        throw new IllegalStateException("socket broken");
                    }
                    return null;
                });
        Session badSession = (Session) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{Session.class},
                (proxy, method, args) -> {
                    if ("isOpen".equals(method.getName())) return true;
                    if ("getAsyncRemote".equals(method.getName())) return failing;
                    return null;
                });
        hub.register("dev-fail", badSession);
        assertFalse(hub.wake("dev-fail", "commands"));
        assertEquals(1, log.warnings().size());
    }

    @Test
    public void registerWithPendingCommandsSendsOneCommandsWake() throws IOException {
        AgentWakeHub hub = new AgentWakeHub(dao(true));

        hub.register(DEVICE, session());

        assertEquals(Collections.singletonList(frame("commands")), sent);
        assertTrue(hub.isOnline(DEVICE));
    }

    @Test
    public void registerWithNothingPendingSendsNothing() {
        AgentWakeHub hub = new AgentWakeHub(dao(false));

        hub.register(DEVICE, session());

        assertTrue("unexpected wake: " + sent, sent.isEmpty());
        assertTrue(hub.isOnline(DEVICE));
    }

    @Test
    public void failingPendingCheckKeepsTheSessionAndLogsAWarning() {
        AgentWakeHub hub = new AgentWakeHub(dao(null));

        hub.register(DEVICE, session());

        assertFalse("the session was closed", closed);
        assertTrue("the device is no longer registered", hub.isOnline(DEVICE));
        assertTrue("unexpected wake: " + sent, sent.isEmpty());
        assertEquals("warnings logged", 1, log.warnings().size());
    }
}
