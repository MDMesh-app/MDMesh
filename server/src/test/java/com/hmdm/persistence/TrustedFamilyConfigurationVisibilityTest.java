package com.hmdm.persistence;

import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.SharedOperatingProfile;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.security.SecurityException;
import com.hmdm.security.SecurityContext;
import com.hmdm.testsupport.Fakes;
import com.hmdm.testsupport.Fakes.FakeMapper;
import org.junit.After;
import org.junit.Test;

import java.nio.file.Files;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

/** The trusted-family review exception is narrow; service-provider keeps tenant configuration lists isolated. */
public class TrustedFamilyConfigurationVisibilityTest {

    @After
    public void tearDown() {
        SecurityContext.release();
    }

    @Test
    public void trustedFamilySuperAdminListsAndSearchesEveryCustomerConfiguration() throws Exception {
        FakeMapper<ConfigurationMapper> configs = new FakeMapper<>(ConfigurationMapper.class)
                .answer("getAllConfigurationsForTrustedSuperAdmin", a -> Fakes.list(configuration(11), configuration(22)))
                .answer("getAllConfigurationsByValueForTrustedSuperAdmin", a -> Fakes.list(configuration(22)));
        ConfigurationDAO dao = dao(configs, SharedOperatingProfile.TRUSTED_FAMILY, "shared");
        SecurityContext.init(Fakes.superAdmin(1, 2));

        assertEquals(2, dao.getAllConfigurations().size());
        assertEquals(22, dao.getAllConfigurationsByValue("family").get(0).getId().intValue());
        assertEquals(1, configs.callsTo("getAllConfigurationsForTrustedSuperAdmin").size());
        assertEquals(1, configs.callsTo("getAllConfigurationsByValueForTrustedSuperAdmin").size());
    }

    @Test
    public void serviceProviderSuperAdminUsesOnlyItsOwnTenantQuery() throws Exception {
        FakeMapper<ConfigurationMapper> configs = new FakeMapper<>(ConfigurationMapper.class)
                .answer("getAllConfigurations", a -> Fakes.list(configuration(2)));
        ConfigurationDAO dao = dao(configs, SharedOperatingProfile.SERVICE_PROVIDER, "shared");
        SecurityContext.init(Fakes.superAdmin(1, 2));

        assertEquals(1, dao.getAllConfigurations().size());
        assertEquals(1, configs.callsTo("getAllConfigurations").size());
        assertEquals(0, configs.callsTo("getAllConfigurationsForTrustedSuperAdmin").size());
    }

    @Test
    public void platformStarterIsNotReadableOrMutableThroughConfigurationApis() throws Exception {
        FakeMapper<ConfigurationMapper> configs = new FakeMapper<>(ConfigurationMapper.class)
                .answer("isPlatformCustomerStarterConfiguration", a -> true)
                .answer("getConfigurationById", a -> configuration((Integer) a[0]));
        ConfigurationDAO dao = dao(configs, SharedOperatingProfile.TRUSTED_FAMILY, "shared");
        SecurityContext.init(Fakes.superAdmin(1, 2));

        assertDenied(() -> dao.getConfigurationById(99));
        assertDenied(() -> dao.updateConfiguration(configuration(99)));
        assertDenied(() -> dao.removeConfigurationById(99));
    }

    @Test
    public void trustedFamilyListQueryExcludesThePlatformStarter() {
        String listSql = Fakes.sqlOf(ConfigurationMapper.class, "getAllConfigurationsForTrustedSuperAdmin");
        String searchSql = Fakes.sqlOf(ConfigurationMapper.class, "getAllConfigurationsByValueForTrustedSuperAdmin");
        assertEquals(true, listSql.contains("newDeviceConfigurationId = configurations.id"));
        assertEquals(true, searchSql.contains("newDeviceConfigurationId = configurations.id"));
    }

    private static ConfigurationDAO dao(FakeMapper<ConfigurationMapper> configs, SharedOperatingProfile profile,
                                        String scenario) throws Exception {
        CustomerDAO customers = new CustomerDAO(null, null, null, null, null, null, null, "unused", 0, null) {
            @Override public SharedOperatingProfile sharedOperatingProfile() { return profile; }
        };
        return new ConfigurationDAO(configs.mapper, new FakeMapper<>(ApplicationMapper.class).mapper, null, null,
                "https://mdm.example.test", Files.createTempDirectory("config-list").toString(), null, customers, scenario);
    }

    private static Configuration configuration(int id) {
        Configuration configuration = new Configuration();
        configuration.setId(id);
        configuration.setName("family-" + id);
        configuration.setCustomerId(id);
        return configuration;
    }

    private static void assertDenied(Runnable action) {
        try {
            action.run();
            fail("Expected the internal customer starter to be denied");
        } catch (SecurityException expected) {
            // expected
        }
    }
}
