package com.hmdm;

import com.google.inject.Binding;
import com.google.inject.Guice;
import com.google.inject.Injector;
import com.google.inject.servlet.InstanceFilterBinding;
import com.google.inject.servlet.InstanceServletBinding;
import com.google.inject.servlet.LinkedFilterBinding;
import com.google.inject.servlet.LinkedServletBinding;
import com.google.inject.servlet.ServletModuleBinding;
import com.google.inject.servlet.ServletModuleTargetVisitor;
import com.google.inject.spi.DefaultBindingTargetVisitor;
import com.google.inject.spi.Element;
import com.google.inject.spi.Elements;
import com.hmdm.guice.module.PrivateRestModule;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.plugin.PluginList;
import com.hmdm.rest.filter.AuthFilter;
import com.hmdm.rest.filter.PrivateIPFilter;
import com.hmdm.rest.filter.PrivateRouteGuard;
import com.hmdm.rest.resource.PasswordResetResource;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.jwt.JWTFilter;
import com.mdmesh.fixture.FixturePrivateResource;
import com.mdmesh.fixture.FixturePublicResource;
import io.swagger.jaxrs.listing.ApiListingResource;
import io.swagger.jaxrs.listing.SwaggerSerializers;
import org.glassfish.hk2.utilities.binding.AbstractBinder;
import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ContainerResponse;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.Test;

import javax.servlet.ServletContext;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Jersey serves only the resource classes {@link HMDMApplication} registers. A fork plugin's REST lives under
 * {@code com.mdmesh} (web/EXTENDING.md), so the application must scan that package as well as core's {@code com.hmdm}:
 * otherwise the plugin installs, its filters run, and every one of its routes answers 404.
 */
public class HMDMApplicationTest {

    @Test
    public void registersAForkPluginsPrivateAndPublicResources() {
        Set<Class<?>> classes = new HMDMApplication(null).getClasses();

        assertTrue("com.mdmesh private resource registered", classes.contains(FixturePrivateResource.class));
        assertTrue("com.mdmesh public resource registered", classes.contains(FixturePublicResource.class));
        assertTrue("core's com.hmdm resources still registered", classes.contains(PasswordResetResource.class));
        assertTrue("the private-route guard registered", classes.contains(PrivateRouteGuard.class));
    }

    @Test
    public void swaggerDocumentsThePluginScansPackages() {
        assertEquals(Arrays.asList("com.hmdm", "com.mdmesh"), PluginList.PACKAGES);
        // BeanConfig.setResourcePackage takes a comma-separated list.
        assertEquals(PluginList.PACKAGES, Arrays.asList(HMDMApplication.swaggerResourcePackage().split(",")));
    }

    @Test
    public void swaggerIsOffByDefaultAndOptInViaServletContextParameter() {
        for (String off : new String[]{null, "", "0", "false", "no"}) {
            Set<Class<?>> classes = new HMDMApplication(null, servletContext(off)).getClasses();
            assertFalse("ApiListingResource must stay unregistered when swagger.enabled=" + off,
                    classes.contains(ApiListingResource.class));
            assertFalse("SwaggerSerializers must stay unregistered when swagger.enabled=" + off,
                    classes.contains(SwaggerSerializers.class));
        }

        for (String on : new String[]{"1", "true", "TRUE", " 1 "}) {
            Set<Class<?>> classes = new HMDMApplication(null, servletContext(on)).getClasses();
            assertTrue("ApiListingResource must be registered when swagger.enabled=" + on,
                    classes.contains(ApiListingResource.class));
            assertTrue("SwaggerSerializers must be registered when swagger.enabled=" + on,
                    classes.contains(SwaggerSerializers.class));
        }
    }

    @Test
    public void jerseyInjectsServletContextIntoHMDMApplication() {
        ApplicationHandler offHandler = startAppHandler(servletContext("0"));
        assertFalse("default Swagger must not be registered by Jersey ApplicationHandler",
                offHandler.getConfiguration().getClasses().contains(ApiListingResource.class));

        ApplicationHandler onHandler = startAppHandler(servletContext("1"));
        assertTrue("opt-in Swagger must be registered by Jersey ApplicationHandler",
                onHandler.getConfiguration().getClasses().contains(ApiListingResource.class));
        assertTrue("opt-in SwaggerSerializers must be registered by Jersey ApplicationHandler",
                onHandler.getConfiguration().getClasses().contains(SwaggerSerializers.class));
    }

    @Test
    public void privateRestModuleFiltersSwaggerOnlyWhenEnabled() {
        List<Class<?>> expectedChain = Arrays.<Class<?>>asList(
                JWTFilter.class, AuthFilter.class, PrivateIPFilter.class);

        for (String path : new String[]{"/rest/swagger.json", "/rest/swagger.json/", "/rest/swagger.yaml", "/rest/swagger.yaml/"}) {
            assertEquals("disabled Swagger must not be intercepted before 404: " + path,
                    Collections.<Class<?>>emptyList(), filterChain(new PrivateRestModule(servletContext("0")), path));
            assertEquals("enabled Swagger must require JWT/Auth/PrivateIP: " + path,
                    expectedChain, filterChain(new PrivateRestModule(servletContext("1")), path));
        }
    }

    @Test
    public void privateRouteGuardRefusesUnauthenticatedSwaggerRegardlessOfPathSpelling() throws Exception {
        ApplicationHandler app = new ApplicationHandler(
                new ResourceConfig(ApiListingResource.class, SwaggerSerializers.class, PrivateRouteGuard.class));
        for (String path : new String[]{"swagger.json", "swagger.yaml", "swagger.json;x=y"}) {
            ContainerRequest req = new ContainerRequest(
                    URI.create("http://localhost/rest/"),
                    URI.create("http://localhost/rest/" + path),
                    "GET", null, new MapPropertiesDelegate());
            ContainerResponse res = app.apply(req).get();
            assertEquals("unauthenticated " + path + " must be refused by PrivateRouteGuard", 403, res.getStatus());
        }

        User user = new User();
        user.setId(1);
        user.setLogin("admin");
        UserRole role = new UserRole();
        role.setSuperAdmin(true);
        user.setUserRole(role);
        SecurityContext.init(user);
        try {
            ContainerRequest req = new ContainerRequest(
                    URI.create("http://localhost/rest/"),
                    URI.create("http://localhost/rest/swagger.json"),
                    "GET", null, new MapPropertiesDelegate());
            ContainerResponse res = app.apply(req).get();
            assertNotEquals("signed-in Swagger request must pass PrivateRouteGuard", 403, res.getStatus());
        } finally {
            SecurityContext.release();
        }
    }

    private static ServletContext servletContext(String swaggerEnabled) {
        Injector injector = Guice.createInjector();
        return (ServletContext) Proxy.newProxyInstance(
                HMDMApplicationTest.class.getClassLoader(),
                new Class<?>[]{ServletContext.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getInitParameter":
                            return HMDMApplication.SWAGGER_ENABLED_PARAMETER.equals(args[0]) ? swaggerEnabled : null;
                        case "getAttribute":
                            return Injector.class.getName().equals(args[0]) ? injector : null;
                        case "getContextPath":
                            return "";
                        case "getInitParameterNames":
                        case "getAttributeNames":
                            return Collections.emptyEnumeration();
                        case "getMajorVersion":
                            return 2;
                        case "getMinorVersion":
                            return 5;
                        default:
                            return null;
                    }
                });
    }

    private static ApplicationHandler startAppHandler(final ServletContext context) {
        return new ApplicationHandler(
                ResourceConfig.forApplicationClass(HMDMApplication.class),
                new AbstractBinder() {
                    @Override
                    protected void configure() {
                        bind(context).to(ServletContext.class);
                    }
                });
    }

    private static List<Class<?>> filterChain(PrivateRestModule module, String uri) {
        List<Class<?>> chain = new ArrayList<>();
        DefaultBindingTargetVisitor<Object, Void> visitor = new FilterVisitor(chain, uri);
        for (Element element : Elements.getElements(Collections.singletonList(module))) {
            if (element instanceof Binding) {
                ((Binding<?>) element).acceptTargetVisitor(visitor);
            }
        }
        return chain;
    }

    private static final class FilterVisitor extends DefaultBindingTargetVisitor<Object, Void>
            implements ServletModuleTargetVisitor<Object, Void> {
        private final List<Class<?>> chain;
        private final String uri;

        FilterVisitor(List<Class<?>> chain, String uri) {
            this.chain = chain;
            this.uri = uri;
        }

        @Override
        public Void visit(LinkedFilterBinding binding) {
            if (((ServletModuleBinding) binding).matchesUri(uri)) {
                chain.add(binding.getLinkedKey().getTypeLiteral().getRawType());
            }
            return null;
        }

        @Override
        public Void visit(InstanceFilterBinding binding) {
            if (((ServletModuleBinding) binding).matchesUri(uri)) {
                chain.add(binding.getFilterInstance().getClass());
            }
            return null;
        }

        @Override
        public Void visit(LinkedServletBinding binding) {
            return null;
        }

        @Override
        public Void visit(InstanceServletBinding binding) {
            return null;
        }
    }
}
