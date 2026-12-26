package com.hmdm.guice.module;

import com.hmdm.rest.filter.LegacyDeviceApiFilter;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

import static com.hmdm.testsupport.Fakes.servletContext;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * {@code secure.enrollment} makes {@code /files/*} demand the Headwind launcher's request signature. It is honoured as
 * configured whatever the legacy device API switch says: an operator who asked for signed downloads keeps them.
 */
public class SecureEnrollmentSettingTest {

    @Test
    public void itIsOffByDefault() {
        assertFalse(ConfigureModule.secureEnrollment(servletContext(new HashMap<>())));
    }

    @Test
    public void itIsHonouredWhileTheLegacyDeviceApiIsOff() {
        Map<String, String> p = new HashMap<>();
        p.put("secure.enrollment", "1");
        assertTrue(ConfigureModule.secureEnrollment(servletContext(p)));
        p.put(LegacyDeviceApiFilter.PARAMETER, "0");
        assertTrue(ConfigureModule.secureEnrollment(servletContext(p)));
        p.put("secure.enrollment", "0");
        assertFalse(ConfigureModule.secureEnrollment(servletContext(p)));
    }

    @Test
    public void itIsHonouredWhileTheLegacyDeviceApiIsOn() {
        Map<String, String> p = new HashMap<>();
        p.put("secure.enrollment", "true");
        p.put(LegacyDeviceApiFilter.PARAMETER, "1");
        assertTrue(ConfigureModule.secureEnrollment(servletContext(p)));
        p.put("secure.enrollment", "0");
        assertFalse(ConfigureModule.secureEnrollment(servletContext(p)));
    }
}
