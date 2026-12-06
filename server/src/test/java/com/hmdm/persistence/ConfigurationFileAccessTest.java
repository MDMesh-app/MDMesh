package com.hmdm.persistence;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ConfigurationFile;
import com.hmdm.persistence.mapper.ConfigurationFileMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/** Direct configuration-file reads use the same profile-aware customer boundary as configuration updates. */
public class ConfigurationFileAccessTest {

    private static final int PLATFORM = 1;
    private static final int TENANT = 2;
    private static final int TENANT_CONFIGURATION = 7;

    private FakeMapper<ConfigurationFileMapper> files;
    private ConfigurationFileDAO dao;

    @Before
    public void setUp() {
        files = new FakeMapper<>(ConfigurationFileMapper.class)
                .answer("getConfigurationFiles", a -> Collections.singletonList(new ConfigurationFile()));
        FakeMapper<ConfigurationMapper> configurations = new FakeMapper<>(ConfigurationMapper.class)
                .answer("getConfigurationById", a -> {
                    Configuration configuration = new Configuration();
                    configuration.setId((Integer) a[0]);
                    configuration.setCustomerId(TENANT);
                    return configuration;
                });
        dao = new ConfigurationFileDAO(files.mapper, configurations.mapper, null);
        SecurityContext.init(Fakes.superAdmin(1, PLATFORM));
    }

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void serviceProviderSuperAdminCannotReadTenantConfigurationFiles() {
        SecurityContext.get().setCrossCustomerSuperAdminAccess(false);

        try {
            dao.getConfigurationFiles(TENANT_CONFIGURATION);
            fail("expected tenant configuration-file read to be denied");
        } catch (SecurityException expected) {
            // expected
        }
        assertEquals(0, files.callsTo("getConfigurationFiles").size());

        SecurityContext.get().setCrossCustomerSuperAdminAccess(true);
        assertEquals(1, dao.getConfigurationFiles(TENANT_CONFIGURATION).size());
    }

    @Test
    public void serviceProviderSuperAdminCannotReadTenantFileReferences() {
        SecurityContext.get().setCrossCustomerSuperAdminAccess(false);
        try {
            dao.getUsingConfigurations(TENANT, 99);
            fail("expected tenant file-reference read to be denied");
        } catch (SecurityException expected) {
            // expected
        }

        SecurityContext.get().setCrossCustomerSuperAdminAccess(true);
        dao.getUsingConfigurations(TENANT, 99);
        assertEquals(1, files.callsTo("getUsingConfigurations").size());
    }
}
