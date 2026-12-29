/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.filter;

import com.google.inject.Module;
import com.google.inject.servlet.ServletModule;
import com.hmdm.HMDMApplication;
import com.hmdm.plugins.audit.rest.filter.AuditFilter;
import com.hmdm.plugins.audit.rest.filter.ResourceAuditInfo;
import org.junit.Test;

import javax.ws.rs.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiPredicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Verifies every {@link ResourceAuditInfo} rule is reachable at runtime: it matches at least one real JAX-RS route
 * with the declared HTTP verb (and not only {@code GET}, which {@link AuditFilter} bypasses), that route passes
 * through {@link AuditFilter} in Guice's servlet pipeline (exactly once), and no earlier rule in
 * {@link ResourceAuditInfo} shadows it.
 *
 * <p>Reuses {@link HMDMApplication} + {@link PublicRouteInventoryTest#jaxRsRoutesOf} for JAX-RS route discovery and
 * {@link PrivateRouteFilterTest#servletModules()} / {@link PrivateRouteFilterTest#mappings} for Guice's own
 * {@code ServletModuleBinding#matchesUri} filter reach.</p>
 */
public class AuditRouteReachabilityTest {

    /** A rule's name and matcher over {@code (httpMethod, rawRequestUri)}. */
    static final class RuleSpec {
        final String name;
        final BiPredicate<String, String> matcher;

        RuleSpec(String name, BiPredicate<String, String> matcher) {
            this.name = name;
            this.matcher = matcher;
        }

        static RuleSpec of(ResourceAuditInfo rule) {
            return new RuleSpec(rule.name(), rule::matchesRequest);
        }
    }

    @Test
    public void everyAuditRuleIsReachableAndUnshadowed() {
        List<PublicRouteInventoryTest.JaxRsRoute> routes = productionJaxRsRoutes();
        assertTrue("discovered production JAX-RS routes (" + routes.size() + ")", routes.size() > 100);
        assertTrue("audit rules present (" + ResourceAuditInfo.values().length + ")",
                ResourceAuditInfo.values().length > 30);

        PrivateRouteFilterTest.Mappings mappings =
                PrivateRouteFilterTest.mappings(PrivateRouteFilterTest.servletModules());

        // Verify first-match evaluation agrees with production ResourceAuditInfo.findAuditInfo on every non-GET route.
        for (PublicRouteInventoryTest.JaxRsRoute route : routes) {
            if ("GET".equalsIgnoreCase(route.httpMethod)) {
                continue;
            }
            String uri = PrivateRouteFilterTest.sampleUri(route.path);
            Optional<ResourceAuditInfo> fromFind = ResourceAuditInfo.findAuditInfo(route.httpMethod, uri);
            Optional<ResourceAuditInfo> fromFirstMatch = Arrays.stream(ResourceAuditInfo.values())
                    .filter(rule -> rule.matchesRequest(route.httpMethod, uri))
                    .findFirst();
            assertEquals("first-match consistency for " + route, fromFind, fromFirstMatch);
        }

        assertEquals("unreachable, unfiltered, shadowed, or double-filtered ResourceAuditInfo rules",
                new TreeSet<String>(), diagnose(productionRules(), routes, mappings));
    }

    @Test
    public void updatePluginsRoutePassesThroughAuthAndAuditFilter() {
        List<PublicRouteInventoryTest.JaxRsRoute> routes = productionJaxRsRoutes();
        assertTrue("PluginResource exposes POST /rest/plugin/main/private/disabled",
                routes.stream().anyMatch(r -> "POST".equalsIgnoreCase(r.httpMethod)
                        && "/rest/plugin/main/private/disabled".equals(r.path)));

        PrivateRouteFilterTest.Mappings mappings =
                PrivateRouteFilterTest.mappings(PrivateRouteFilterTest.servletModules());
        List<Class<?>> chain = mappings.chain("/rest/plugin/main/private/disabled");
        int authIndex = chain.indexOf(AuthFilter.class);
        int auditIndex = chain.indexOf(AuditFilter.class);

        assertTrue("AuthFilter runs on /rest/plugin/main/private/disabled: " + chain, authIndex >= 0);
        assertTrue("AuditFilter runs on /rest/plugin/main/private/disabled: " + chain, auditIndex >= 0);
        assertTrue("AuthFilter runs before AuditFilter: " + chain, authIndex < auditIndex);
        assertEquals("AuditFilter runs once", 1L, chain.stream().filter(AuditFilter.class::equals).count());
        assertEquals(Optional.of(ResourceAuditInfo.UPDATE_PLUGINS),
                ResourceAuditInfo.findAuditInfo("POST", "/rest/plugin/main/private/disabled"));
    }

    @Test
    public void deviceAndBulkSyncMutationRoutesReachAuditFilterOnceAndAgentDeviceEndpointsDoNot() {
        List<PublicRouteInventoryTest.JaxRsRoute> routes = productionJaxRsRoutes();
        PrivateRouteFilterTest.Mappings mappings =
                PrivateRouteFilterTest.mappings(PrivateRouteFilterTest.servletModules());

        Map<ResourceAuditInfo, String[]> expected = new LinkedHashMap<>();
        expected.put(ResourceAuditInfo.GROUP_DEVICES,
                new String[]{"/rest/private/devices/groupBulk", "/rest/private/devices/groupBulk"});
        expected.put(ResourceAuditInfo.NOTIFY_DEVICE_APP_SETTINGS,
                new String[]{"/rest/private/devices/{id}/applicationSettings/notify",
                        "/rest/private/devices/1/applicationSettings/notify"});
        expected.put(ResourceAuditInfo.UPDATE_DEVICE_APP_SETTINGS,
                new String[]{"/rest/private/devices/{id}/applicationSettings",
                        "/rest/private/devices/1/applicationSettings"});
        expected.put(ResourceAuditInfo.UPDATE_DEVICE_DESCRIPTION,
                new String[]{"/rest/private/devices/{id}/description",
                        "/rest/private/devices/1/description"});
        expected.put(ResourceAuditInfo.SYNC_DEVICE,
                new String[]{"/rest/private/agent/v1/devices/{deviceId}/sync",
                        "/rest/private/agent/v1/devices/h0001/sync"});
        expected.put(ResourceAuditInfo.BULK_SYNC_DEVICES,
                new String[]{"/rest/private/agent/v1/bulk/sync", "/rest/private/agent/v1/bulk/sync"});

        for (Map.Entry<ResourceAuditInfo, String[]> entry : expected.entrySet()) {
            ResourceAuditInfo rule = entry.getKey();
            String jaxRsPath = entry.getValue()[0];
            String sampleUri = entry.getValue()[1];

            assertTrue("Production JAX-RS route exists: POST " + jaxRsPath,
                    routes.stream().anyMatch(r -> "POST".equalsIgnoreCase(r.httpMethod)
                            && jaxRsPath.equals(r.path)));

            List<Class<?>> chain = mappings.chain(sampleUri);
            int authIndex = chain.indexOf(AuthFilter.class);
            int auditIndex = chain.indexOf(AuditFilter.class);
            assertTrue("AuthFilter runs on " + sampleUri + ": " + chain, authIndex >= 0);
            assertTrue("AuditFilter runs on " + sampleUri + ": " + chain, auditIndex >= 0);
            assertTrue("AuthFilter runs before AuditFilter on " + sampleUri + ": " + chain, authIndex < auditIndex);
            assertEquals("AuditFilter runs once on " + sampleUri,
                    1L, chain.stream().filter(AuditFilter.class::equals).count());
            assertEquals(Optional.of(rule), ResourceAuditInfo.findAuditInfo("POST", sampleUri));
        }

        // Device-facing agent endpoints must never be intercepted by AuditFilter or matched by any audit rule.
        for (String agentPath : new String[]{"/rest/agent/v1/enroll", "/rest/agent/v1/checkin"}) {
            List<Class<?>> chain = mappings.chain(agentPath);
            assertEquals("AuditFilter must not intercept " + agentPath + ": " + chain,
                    0L, chain.stream().filter(AuditFilter.class::equals).count());
            assertEquals(Optional.empty(), ResourceAuditInfo.findAuditInfo("POST", agentPath));
        }
    }

    @Test
    public void aRuleWithNoMatchingRouteIsReported() {
        List<RuleSpec> rules = new ArrayList<>(productionRules());
        rules.add(new RuleSpec("DEAD_ROUTE",
                (method, uri) -> "POST".equalsIgnoreCase(method) && "/rest/private/does-not-exist".equals(uri)));

        PrivateRouteFilterTest.Mappings mappings =
                PrivateRouteFilterTest.mappings(PrivateRouteFilterTest.servletModules());
        assertEquals(Collections.singleton("DEAD_ROUTE: matches no JAX-RS route"),
                diagnose(rules, productionJaxRsRoutes(), mappings));
    }

    @Test
    public void aRuleWithWrongHttpVerbOrGetOnlyRouteIsReported() {
        List<RuleSpec> rules = new ArrayList<>(productionRules());
        rules.add(new RuleSpec("WRONG_VERB",
                (method, uri) -> "DELETE".equalsIgnoreCase(method)
                        && "/rest/plugin/main/private/disabled".equals(uri)));
        rules.add(new RuleSpec("GET_ONLY_RULE",
                (method, uri) -> "GET".equalsIgnoreCase(method)
                        && "/rest/plugin/main/private/available".equals(uri)));

        PrivateRouteFilterTest.Mappings mappings =
                PrivateRouteFilterTest.mappings(PrivateRouteFilterTest.servletModules());
        TreeSet<String> problems = diagnose(rules, productionJaxRsRoutes(), mappings);

        assertEquals(2, problems.size());
        assertTrue(problems.toString(), problems.contains("WRONG_VERB: matches no JAX-RS route"));
        assertTrue(problems.toString(), problems.stream().anyMatch(
                p -> p.startsWith("GET_ONLY_RULE: only matches GET route(s)")));
    }

    @Test
    public void aRuleOutsideAuditFilterMappingsIsReported() {
        // Reproduces the pre-fix AuditRestModule mappings (/rest/plugin/* omitted).
        Module preFixAuditModule = new ServletModule() {
            @Override
            protected void configureServlets() {
                filter("/rest/private/*").through(AuditFilter.class);
                filter("/rest/public/*").through(AuditFilter.class);
                filter("/rest/plugins/*").through(AuditFilter.class);
            }
        };
        PrivateRouteFilterTest.Mappings mappings =
                PrivateRouteFilterTest.mappings(Collections.singletonList(preFixAuditModule));

        TreeSet<String> problems = diagnose(productionRules(), productionJaxRsRoutes(), mappings);
        assertEquals(1, problems.size());
        assertTrue(problems.toString(), problems.first().startsWith(
                "UPDATE_PLUGINS: matched route(s) [POST /rest/plugin/main/private/disabled"));
        assertTrue(problems.toString(), problems.first().contains("never pass through AuditFilter"));
    }

    @Test
    public void aShadowedRuleIsReported() {
        // Swapping REMOVE_APP ahead of REMOVE_APP_VERSION shadows REMOVE_APP_VERSION via prefix precedence.
        List<RuleSpec> reordered = new ArrayList<>(productionRules());
        int versionIdx = indexOf(reordered, "REMOVE_APP_VERSION");
        int appIdx = indexOf(reordered, "REMOVE_APP");
        assertTrue(versionIdx >= 0 && appIdx > versionIdx);
        Collections.swap(reordered, versionIdx, appIdx);

        // Also plant a regex rule after REMOVE_DEVICE that matches the same DELETE /rest/private/devices/{id} route.
        Pattern deviceDeletePattern = Pattern.compile("/rest/private/devices/[^/]+/?");
        reordered.add(new RuleSpec("SHADOWED_DEVICE_DELETE",
                (method, uri) -> "DELETE".equalsIgnoreCase(method) && deviceDeletePattern.matcher(uri).matches()));

        PrivateRouteFilterTest.Mappings mappings =
                PrivateRouteFilterTest.mappings(PrivateRouteFilterTest.servletModules());
        TreeSet<String> problems = diagnose(reordered, productionJaxRsRoutes(), mappings);

        assertEquals(2, problems.size());
        assertTrue(problems.toString(), problems.stream().anyMatch(
                p -> p.startsWith("REMOVE_APP_VERSION: shadowed by [REMOVE_APP]")));
        assertTrue(problems.toString(), problems.stream().anyMatch(
                p -> p.startsWith("SHADOWED_DEVICE_DELETE: shadowed by [REMOVE_DEVICE]")));
    }

    @Test
    public void overlappingAuditFilterMappingsAreReported() {
        Module overlappingAuditModule = new ServletModule() {
            @Override
            protected void configureServlets() {
                filter("/rest/private/*").through(AuditFilter.class);
                filter("/rest/public/*").through(AuditFilter.class);
                filter("/rest/plugin/*").through(AuditFilter.class);
                filter("/rest/plugin/main/*").through(AuditFilter.class);
                filter("/rest/plugins/*").through(AuditFilter.class);
            }
        };
        PrivateRouteFilterTest.Mappings mappings =
                PrivateRouteFilterTest.mappings(Collections.singletonList(overlappingAuditModule));

        TreeSet<String> problems = diagnose(productionRules(), productionJaxRsRoutes(), mappings);
        assertEquals(1, problems.size());
        assertTrue(problems.toString(), problems.first().startsWith(
                "UPDATE_PLUGINS: route POST /rest/plugin/main/private/disabled"));
        assertTrue(problems.toString(), problems.first().contains("passes through AuditFilter 2 times"));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------------

    private static List<RuleSpec> productionRules() {
        return Arrays.stream(ResourceAuditInfo.values())
                .map(RuleSpec::of)
                .collect(Collectors.toList());
    }

    /** Every JAX-RS endpoint served by production resource classes (excluding this module's test fixtures). */
    static List<PublicRouteInventoryTest.JaxRsRoute> productionJaxRsRoutes() {
        List<PublicRouteInventoryTest.JaxRsRoute> routes = new ArrayList<>();
        for (Class<?> type : new HMDMApplication(null).getClasses()) {
            if (type.isAnnotationPresent(Path.class) && !PublicRouteInventoryTest.isThisModulesTest(type)) {
                routes.addAll(PublicRouteInventoryTest.jaxRsRoutesOf(type));
            }
        }
        return routes;
    }

    /**
     * Checks every rule in {@code rules} against the discovered JAX-RS {@code routes} and Guice filter
     * {@code mappings}, preserving HTTP verbs, normalized paths, first-match precedence, and {@link AuditFilter}
     * reachability.
     */
    static TreeSet<String> diagnose(List<RuleSpec> rules,
                                    Collection<PublicRouteInventoryTest.JaxRsRoute> routes,
                                    PrivateRouteFilterTest.Mappings mappings) {
        Map<RuleSpec, List<PublicRouteInventoryTest.JaxRsRoute>> matchedAnyVerb = new LinkedHashMap<>();
        Map<RuleSpec, List<PublicRouteInventoryTest.JaxRsRoute>> matchedNonGet = new LinkedHashMap<>();
        Map<RuleSpec, List<PublicRouteInventoryTest.JaxRsRoute>> reachedFilter = new LinkedHashMap<>();
        Map<RuleSpec, List<PublicRouteInventoryTest.JaxRsRoute>> won = new LinkedHashMap<>();
        Map<RuleSpec, Set<String>> shadowedBy = new LinkedHashMap<>();
        for (RuleSpec rule : rules) {
            matchedAnyVerb.put(rule, new ArrayList<>());
            matchedNonGet.put(rule, new ArrayList<>());
            reachedFilter.put(rule, new ArrayList<>());
            won.put(rule, new ArrayList<>());
            shadowedBy.put(rule, new LinkedHashSet<>());
        }

        TreeSet<String> problems = new TreeSet<>();
        for (PublicRouteInventoryTest.JaxRsRoute route : routes) {
            String uri = PrivateRouteFilterTest.sampleUri(route.path);
            boolean isGet = "GET".equalsIgnoreCase(route.httpMethod);
            List<Class<?>> chain = mappings.chain(uri);
            long auditFilterCount = chain.stream().filter(AuditFilter.class::equals).count();

            RuleSpec firstMatch = null;
            for (RuleSpec rule : rules) {
                if (rule.matcher.test(route.httpMethod, uri)) {
                    if (firstMatch == null) {
                        firstMatch = rule;
                    }
                    matchedAnyVerb.get(rule).add(route);
                    if (!isGet) {
                        matchedNonGet.get(rule).add(route);
                        if (auditFilterCount > 0) {
                            reachedFilter.get(rule).add(route);
                            if (firstMatch == rule) {
                                won.get(rule).add(route);
                            } else {
                                shadowedBy.get(rule).add(firstMatch.name);
                            }
                        }
                    }
                }
            }
            if (!isGet && firstMatch != null && auditFilterCount > 1) {
                problems.add(firstMatch.name + ": route " + route + " passes through AuditFilter "
                        + auditFilterCount + " times");
            }
        }

        for (RuleSpec rule : rules) {
            if (matchedAnyVerb.get(rule).isEmpty()) {
                problems.add(rule.name + ": matches no JAX-RS route");
            } else if (matchedNonGet.get(rule).isEmpty()) {
                problems.add(rule.name + ": only matches GET route(s) " + matchedAnyVerb.get(rule)
                        + ", which AuditFilter bypasses");
            } else if (reachedFilter.get(rule).isEmpty()) {
                problems.add(rule.name + ": matched route(s) " + matchedNonGet.get(rule)
                        + " never pass through AuditFilter (check AuditRestModule)");
            } else if (won.get(rule).isEmpty()) {
                problems.add(rule.name + ": shadowed by " + shadowedBy.get(rule)
                        + " on " + reachedFilter.get(rule));
            }
        }
        return problems;
    }

    private static int indexOf(List<RuleSpec> rules, String name) {
        for (int i = 0; i < rules.size(); i++) {
            if (rules.get(i).name.equals(name)) {
                return i;
            }
        }
        return -1;
    }
}
