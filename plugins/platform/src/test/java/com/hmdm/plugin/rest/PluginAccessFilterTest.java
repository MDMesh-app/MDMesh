package com.hmdm.plugin.rest;

import com.hmdm.plugin.persistence.mapper.PluginMapper;
import com.hmdm.plugin.service.PluginStatusCache;
import org.junit.Test;

import javax.servlet.FilterChain;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Function;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Pins {@link PluginAccessFilter}: enabled plugins pass through, disabled plugins return HTTP 404 without running the
 * filter chain, non-plugin paths pass through without querying {@link PluginStatusCache}, and lookup or
 * {@code sendError} failures fail closed by propagating without ever invoking the filter chain.
 */
public class PluginAccessFilterTest {

    @Test
    public void enabledPluginCallsFilterChain() throws Exception {
        List<String> queried = new ArrayList<>();
        PluginAccessFilter filter = new PluginAccessFilter(cache(id -> {
            queried.add(id);
            return false;
        }));

        Outcome outcome = new Outcome();
        filter.doFilter(request("/rest/plugins/audit/private/log"), response(outcome, null), chain(outcome));

        assertTrue("enabled plugin must reach filter chain", outcome.passed);
        assertEquals(0, outcome.errorStatus);
        assertEquals(Collections.singletonList("audit"), queried);
    }

    @Test
    public void disabledPluginReturns404WithoutCallingFilterChain() throws Exception {
        List<String> queried = new ArrayList<>();
        PluginAccessFilter filter = new PluginAccessFilter(cache(id -> {
            queried.add(id);
            return true;
        }));

        Outcome outcome = new Outcome();
        filter.doFilter(request("/rest/plugins/audit/private/log"), response(outcome, null), chain(outcome));

        assertEquals(404, outcome.errorStatus);
        assertEquals("Plugin unavailable", outcome.errorMessage);
        assertFalse("disabled plugin must not reach filter chain", outcome.passed);
        assertEquals(Collections.singletonList("audit"), queried);
    }

    @Test
    public void statusLookupFailurePropagatesWithoutCallingFilterChain() {
        IllegalStateException failure = new IllegalStateException("database unavailable");
        PluginAccessFilter filter = new PluginAccessFilter(cache(id -> {
            throw failure;
        }));

        Outcome outcome = new Outcome();
        IllegalStateException thrown = assertThrows(
                IllegalStateException.class,
                () -> filter.doFilter(request("/rest/plugins/audit/private/log"), response(outcome, null), chain(outcome))
        );

        assertSame(failure, thrown);
        assertFalse("lookup failure must fail closed and not invoke filter chain", outcome.passed);
        assertEquals("lookup failure must not fabricate an HTTP error status", 0, outcome.errorStatus);
    }

    @Test
    public void sendErrorFailureOnDisabledPluginPropagatesWithoutCallingFilterChain() {
        IOException ioFailure = new IOException("client disconnected");
        PluginAccessFilter filter = new PluginAccessFilter(cache(id -> true));

        Outcome outcome = new Outcome();
        IOException thrown = assertThrows(
                IOException.class,
                () -> filter.doFilter(request("/rest/plugins/audit/private/log"), response(outcome, ioFailure), chain(outcome))
        );

        assertSame(ioFailure, thrown);
        assertEquals(404, outcome.errorStatus);
        assertEquals("Plugin unavailable", outcome.errorMessage);
        assertFalse("sendError IOException must not fall through to filter chain", outcome.passed);
    }

    @Test
    public void nonPluginPathsPassThroughWithoutCacheLookup() throws Exception {
        List<String> queried = new ArrayList<>();
        PluginAccessFilter filter = new PluginAccessFilter(cache(id -> {
            queried.add(id);
            throw new AssertionError("cache must not be queried for non-plugin path, got: " + id);
        }));

        for (String path : new String[]{"/rest/private/devices/search", "/rest/plugins/", null}) {
            Outcome outcome = new Outcome();
            filter.doFilter(request(path), response(outcome, null), chain(outcome));
            assertTrue("path " + path + " must pass through", outcome.passed);
            assertEquals("path " + path + " must not send an error", 0, outcome.errorStatus);
        }

        assertTrue("cache must not be queried for non-plugin paths", queried.isEmpty());
    }

    // ---- fakes ------------------------------------------------------------------------------------------------------

    private static final class Outcome {
        int errorStatus;
        String errorMessage;
        boolean passed;
    }

    private static PluginStatusCache cache(Function<String, Boolean> isDisabled) {
        PluginMapper emptyMapper = (PluginMapper) Proxy.newProxyInstance(
                PluginMapper.class.getClassLoader(),
                new Class<?>[]{PluginMapper.class},
                (proxy, method, args) -> {
                    if (method.getReturnType() == List.class) {
                        return Collections.emptyList();
                    }
                    return null;
                }
        );
        return new PluginStatusCache(emptyMapper) {
            @Override
            public boolean isPluginDisabled(String pluginIdentifier) {
                return isDisabled.apply(pluginIdentifier);
            }
        };
    }

    private static HttpServletRequest request(String servletPath) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                HttpServletRequest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> "getServletPath".equals(method.getName()) ? servletPath : null
        );
    }

    private static HttpServletResponse response(Outcome outcome, IOException sendErrorFailure) {
        return (HttpServletResponse) Proxy.newProxyInstance(
                HttpServletResponse.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> {
                    if ("sendError".equals(method.getName())) {
                        outcome.errorStatus = (Integer) args[0];
                        if (args.length > 1) {
                            outcome.errorMessage = (String) args[1];
                        }
                        if (sendErrorFailure != null) {
                            throw sendErrorFailure;
                        }
                    }
                    return null;
                }
        );
    }

    private static FilterChain chain(Outcome outcome) {
        return (req, res) -> outcome.passed = true;
    }
}
