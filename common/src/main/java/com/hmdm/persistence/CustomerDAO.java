/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modified by the MDMesh contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.persistence;

import com.google.inject.Inject;
import javax.inject.Named;

import com.google.inject.Singleton;
import com.hmdm.event.CustomerCreatedEvent;
import com.hmdm.event.DeviceInfoUpdatedEvent;
import com.hmdm.event.EventService;
import com.hmdm.persistence.domain.*;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.rest.json.CustomerSearchRequest;
import com.hmdm.rest.json.PaginatedData;
import com.hmdm.util.PasswordResetTokens;
import com.hmdm.util.PasswordUtil;
import org.mybatis.guice.transactional.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;
import com.hmdm.util.CryptoUtil;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * <p>$END$</p>
 *
 * @author isv
 */
@Singleton
public class CustomerDAO {

    private static final String DEFAULT_CUSTOMER_NAME = "DEFAULT";

    private final Logger log = LoggerFactory.getLogger(CustomerDAO.class);

    private final CustomerMapper mapper;
    private final ConfigurationMapper configurationMapper;
    private final ApplicationMapper applicationMapper;
    private final DeviceMapper deviceMapper;
    private final File filesDirectory;
    private final UserDAO userDAO;
    private final CommonDAO settingDAO;
    private final ApplicationSettingDAO applicationSettingDAO;
    private final int orgAdminRoleId;
    private final EventService eventService;
    private Path serviceProviderSeal;

    @Inject
    public CustomerDAO(CustomerMapper mapper,
                       ConfigurationMapper configurationMapper,
                       ApplicationMapper applicationMapper,
                       DeviceMapper deviceMapper,
                       UserDAO userDAO,
                       CommonDAO settingDAO,
                       ApplicationSettingDAO applicationSettingDAO,
                       @Named("files.directory") String filesDirectory,
                       @Named("role.orgadmin.id") int orgAdminRoleId,
                       EventService eventService) {
        this.mapper = mapper;
        this.configurationMapper = configurationMapper;
        this.applicationMapper = applicationMapper;
        this.deviceMapper = deviceMapper;
        this.filesDirectory = new File(filesDirectory);
        this.userDAO = userDAO;
        this.settingDAO = settingDAO;
        this.applicationSettingDAO = applicationSettingDAO;
        this.orgAdminRoleId = orgAdminRoleId;
        this.eventService = eventService;
    }

    @Inject
    void configureServiceProviderSeal(@Named("base.directory") String baseDirectory) {
        serviceProviderSeal = Paths.get(baseDirectory, "service-provider.seal");
    }

    /** Deletes the customer and its accounts. It takes the current user's password, as deleting an account does. */
    public void removeCustomerById(Integer id) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("delete customer by ID " + id);
        }
        userDAO.requireConfirmedPassword("delete customer " + id);

        Customer customer = this.mapper.findCustomerById(id);
        if (customer != null && !customer.isMaster()) {
            if (customer.getFilesDir() != null && !customer.getFilesDir().trim().isEmpty()) {
                File customerFilesDir = new File(this.filesDirectory, customer.getFilesDir());
                if (customerFilesDir.exists()) {
                    Path rootPath = Paths.get(customerFilesDir.getAbsolutePath());
                    try (Stream<Path> walk = Files.walk(rootPath)) {
                        walk
                                .sorted(Comparator.reverseOrder())
                                .map(Path::toFile)
                                .forEach(File::delete);
                    } catch (IOException e) {
                        log.error("Failed to delete the customer's files directory {} due to unexpected error",
                                customer.getFilesDir(), e);
                    }
                }
            } else {
                log.warn("Skipping to delete the customer's files due to invalid files directory name: {}", customer.getFilesDir());
            }
            this.mapper.delete(id);
            log.info("Deleted customer account {}", customer);
        }
    }

    public List<Customer> getAllCustomers() {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("get the list of customers");
        }
        return this.mapper.findAllExceptMaster();
    }

    /** The seeded DEFAULT row owns shared-install platform defaults; it is never a service tenant. */
    public boolean isServiceCustomer(Customer customer) {
        return customer != null && !customer.isMaster() && !DEFAULT_CUSTOMER_NAME.equalsIgnoreCase(customer.getName());
    }

    /** A tenant-level count for the Service Mode operator summary; no user rows leave the boundary. */
    public long userCount(int customerId) {
        return userDAO.countByCustomerId(customerId);
    }

    /** A tenant may read only its own aggregate quota usage; no account rows cross this boundary. */
    public long ownUserCount(int customerId) {
        if (!SecurityContext.get().isSuperAdmin() && SecurityContext.get().getCurrentCustomerId()
                .map(id -> id != customerId).orElse(true)) {
            throw SecurityException.onAdminDataAccessViolation("count users for another customer");
        }
        return userDAO.mapperCountByCustomerId(customerId);
    }

    public List<Customer> getAllCustomersByValue(String value) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("get the list of customers");
        }
        if (value == null) {
            value = "";
        }
        value = "%" + value + "%";

        return this.mapper.findAllByValue(value.toLowerCase());
    }

    public Customer getCustomerByName(String name) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("get the customer by name " + name);
        }
        return this.mapper.findCustomerByName(name);
    }

    public Customer getCustomerByEmail(String email) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("get the customer by email " + email);
        }
        return this.mapper.findCustomerByEmail(email);
    }

    /**
     * Made public because used by the UnsecureDAO to sign up a customer
     */
    public static final String[] DEFAULT_DEVICE_SUFFIXES = {"001", "002", "003"};

    /**
     * Creates the customer and its admin account, and answers that account's credentials. It takes the current user's
     * password, as creating an account does; checked here, before anything is written.
     */
    public String insertCustomer(Customer customer) {
        requireCustomerCreationApproval(customer);
        return insertCustomer(customer, true, provisioningSettings(), false);
    }

    /** Service-mode bootstrap: a tenant gets management defaults, never invented device records. */
    @Transactional
    public String provisionServiceCustomer(Customer customer) {
        requireCustomerCreationApproval(customer);
        // Legacy shared schemas require a non-null prefix even though Service Mode
        // deliberately creates no placeholder device numbers. Keep it internal and
        // collision-resistant rather than exposing a meaningless legacy field in
        // the operator contract.
        customer.setPrefix("service-" + UUID.randomUUID());
        Settings defaults = provisioningSettings();
        // A generated credential is only a bootstrap secret. Service tenants always replace it at first sign-in.
        String credentials = insertCustomer(customer, false, defaults, true);
        mapper.updateServiceStatus(customer.getId(), ServiceCustomerStatus.ACTIVE.value());
        Integer templateId = defaults.getNewDeviceConfigurationId();
        Configuration template = templateId == null ? null : configurationMapper.getConfigurationById(templateId);
        if (template == null) {
            throw new IllegalStateException("The default tenant has no new-device configuration template");
        }
        // A raw Configuration omits legacy non-null columns such as pushOptions.
        Configuration configuration = template.newCopy();
        configuration.setName(customer.getName() + " Configuration");
        configuration.setDescription("Initial configuration for " + customer.getName());
        configuration.setCustomerId(customer.getId());
        configurationMapper.insertConfiguration(configuration);
        settingDAO.saveEnrollmentConfigurationForCustomer(customer.getId(), configuration.getId());

        Group group = new Group();
        group.setName(customer.getName() + " Devices");
        group.setCustomerId(customer.getId());
        group.setEnrollmentDefault(true);
        deviceMapper.insertGroup(group);
        return credentials;
    }

    private void requireCustomerCreationApproval(Customer customer) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("create new customer account");
        }
        userDAO.requireConfirmedPassword("create customer " + customer.getName());
    }

    private String insertCustomer(Customer customer, boolean createDefaultDevices, Settings masterSettings,
                                  boolean forcePasswordReset) {
        log.debug("Creating customer account: {}", customer);

        File customerFilesDir;
        do {
            customerFilesDir = new File(this.filesDirectory, UUID.randomUUID().toString());
        } while (customerFilesDir.exists());
        if (customerFilesDir.mkdirs()) {
            customer.setRegistrationTime(System.currentTimeMillis());
            customer.setFilesDir(customerFilesDir.getName());
            this.mapper.insert(customer);

            // Create a customer admin record
            String password = PasswordUtil.generatePassword(masterSettings.getPasswordLength(), masterSettings.getPasswordStrength());

            UserRole orgAdminRole = new UserRole();
            orgAdminRole.setId(this.orgAdminRoleId);

            User user = new User();
            user.setCustomerId(customer.getId());
            user.setPassword(PasswordUtil.getHashFromRaw(password));
            user.setAuthToken(PasswordUtil.generateToken());
            if (forcePasswordReset || masterSettings.isPasswordReset()) {
                user.setPasswordReset(true);
                PasswordResetTokens.issue(user, System.currentTimeMillis());
            }
            user.setLogin(transliterate(customer.getName()));
            user.setName(customer.getMainUserName());
            user.setEmail(customer.getEmail());
            user.setUserRole(orgAdminRole);

            userDAO.insertInitialCustomerAdmin(user, customer.getId());
            log.info("Created customer account: {}", customer);
            log.info("Created customer admin account: {}", user.getLogin());

            // Copy design settings if required
            Settings customerSettings = new Settings();

            if (customer.isCopyDesign()) {
                customerSettings.setBackgroundColor(masterSettings.getBackgroundColor());
                customerSettings.setBackgroundImageUrl(masterSettings.getBackgroundImageUrl());
                customerSettings.setDesktopHeader(masterSettings.getDesktopHeader());
                customerSettings.setDesktopHeaderTemplate(masterSettings.getDesktopHeaderTemplate());
                customerSettings.setIconSize(masterSettings.getIconSize());
                customerSettings.setTextColor(masterSettings.getTextColor());
                customerSettings.setCustomerId(customer.getId());

                this.settingDAO.saveDefaultDesignSettingsBySuperAdmin(customerSettings);
            }

            // Copy configurations if required
            Map<Integer, Integer> configIdsMapping = new HashMap<>();
            if (customer.getConfigurationIds() != null && customer.getConfigurationIds().length > 0) {
                for (Integer configurationId: customer.getConfigurationIds()) {
                    final Integer copyId = copyConfigurationForCustomer(customer,
                            SecurityContext.get().getCurrentUser().get().getCustomerId(), configurationId);
                    configIdsMapping.put(configurationId, copyId);
                }
            }
            log.debug("Mapping for original and copied configurations: {}", configIdsMapping);

            // Notify plugins about new customer so they could set up default settings for this customer
            this.eventService.fireEvent(new CustomerCreatedEvent(customer));

            // Generate three default devices, within the customer's device limit (CustomerDeviceLimit: a limit of 1
            // or 2 gets that many, a negative one none).
            int defaultDevices = createDefaultDevices ? CustomerDeviceLimit.defaultDevices(customer.getDeviceLimit(),
                    DEFAULT_DEVICE_SUFFIXES.length) : 0;
            for (int i = 0; i < defaultDevices; i++) {
                String deviceNumber = customer.getPrefix() + DEFAULT_DEVICE_SUFFIXES[i];
                Device newDevice = new Device();
                newDevice.setLastUpdate(0L);
                newDevice.setNumber(deviceNumber);
                newDevice.setConfigurationId(configIdsMapping.get(customer.getDeviceConfigurationId()));
                newDevice.setCustomerId(customer.getId());

                this.deviceMapper.insertDevice(newDevice);

                this.eventService.fireEvent(new DeviceInfoUpdatedEvent(newDevice.getId()));

                log.info("Created default device '{}' for new customer account", deviceNumber);
            }

            return user.getLogin() + "/" + password;
        } else {
            log.error("Could not create files directory when creating customer {}", customer);
            throw new IllegalArgumentException("Could not create directory for customer's file.");
        }
    }

    /** The platform account has no Settings row on shared installations; DEFAULT owns site defaults. */
    private Settings provisioningSettings() {
        Settings settings = this.settingDAO.getSettings();
        if (settings == null) {
            Customer defaultCustomer = this.mapper.findCustomerByName(DEFAULT_CUSTOMER_NAME);
            if (defaultCustomer != null) {
                settings = this.settingDAO.getSettingsForCustomer(defaultCustomer.getId());
            }
        }
        if (settings == null) {
            throw new IllegalStateException("No default settings are available for customer provisioning");
        }
        return settings;
    }

    /**
     * <p>Creates the copy of specified master-customer configuration for specified customer account.</p>
     * <p>Notice: it is made public because it is used for signing up a customer in UnsecureDAO</p>
     * <p>Notice: UNSECURE! The permissions should be checked prior to calling this function</p>
     * @param customer a customer account to create configuration for.
     * @param configurationId an ID of a configuration to copy.
     * @return an ID of configuration copy.
     */
    public Integer copyConfigurationForCustomer(Customer customer, int masterCustomerId, Integer configurationId) {
        Configuration configurationTemplate = this.configurationMapper.getConfigurationById(configurationId);
        List<Application> configApplications = this.configurationMapper.getPlainConfigurationApplications(
                masterCustomerId, "configurationApplications", configurationId);
        configApplications = configApplications
                .stream()
                .filter(Application::isCommon)
                .collect(Collectors.toList());

        Configuration newConfiguration = configurationTemplate.newCopy();
        newConfiguration.setCustomerId(customer.getId());
        final List<ApplicationSetting> appSettings = this.applicationSettingDAO.getApplicationSettingsByConfigurationId(configurationId);
        newConfiguration.setApplicationSettings(appSettings);

        configurationMapper.insertConfiguration(newConfiguration);
        if (newConfiguration.getApplicationSettings() != null && !newConfiguration.getApplicationSettings().isEmpty()) {
            this.configurationMapper.insertConfigurationApplicationSettings(newConfiguration.getId(), newConfiguration.getApplicationSettings());
        }
        if (!configApplications.isEmpty()) {
            configurationMapper.insertConfigurationApplications(newConfiguration.getId(), configApplications);
            applicationMapper.getPrecedingVersion(newConfiguration.getId());
        }
        // Files are not copied because there's no "shared files" in Headwind MDM

        return newConfiguration.getId();
    }

    @Transactional
    public void updateCustomer(Customer customer) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("update customer account with ID " + customer.getId());
        }
        this.mapper.update(customer);

        log.info("Updated customer account: {}", customer);
    }

    public static String transliterate(String s) {
        s = s.toLowerCase();
        int n = s.length();

        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);

            switch (c) {
                case('а'): b.append('a');break;
                case('б'): b.append('b');break;
                case('в'): b.append('v');break;
                case('г'): b.append('g');break;
                case('д'): b.append('d');break;
                case('е'): b.append('e');break;
                case('ё'): b.append('e');break;
                case('ж'): b.append("zh");break;
                case('з'): b.append('z');break;
                case('и'): b.append('i');break;
                case('й'): b.append('i');break;
                case('к'): b.append('k');break;
                case('л'): b.append('l');break;
                case('м'): b.append('m');break;
                case('н'): b.append('n');break;
                case('о'): b.append('o');break;
                case('п'): b.append('p');break;
                case('р'): b.append('r');break;
                case('с'): b.append('s');break;
                case('т'): b.append('t');break;
                case('у'): b.append('u');break;
                case('ф'): b.append('f');break;
                case('х'): b.append("kh");break;
                case('ц'): b.append("ts");break;
                case('ч'): b.append("ch");break;
                case('ш'): b.append("sh");break;
                case('щ'): b.append("shch");break;
                case('ъ'): b.append("ie");break;
                case('ы'): b.append('y');break;
                case('ь'): b.append('-');break;
                case('э'): b.append('e');break;
                case('ю'): b.append("yu");break;
                case('я'): b.append("ya");break;
                case(' '): b.append("_");break;
                default: b.append(c);
            }
        }

        return b.toString();
    }

    public Customer findById(int customerId) {
        return mapper.findCustomerById(customerId);
    }

    public Customer findByIdForUpdate(int customerId) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("get customer account with ID " + customerId);
        }
        return mapper.findCustomerByIdForUpdate(customerId);
    }

    /**
     * <p>Checks if specified prefix is already used for some customer account.</p>
     *
     * @return <code>true</code> if prefix is already used; <code>false</code> otherwise.
     */
    public boolean isPrefixUsed(String prefix) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("check customer prefix " + prefix);
        }
        return mapper.isPrefixUsed(prefix);
    }

    /**
     * <p>Records the specified time of login the user related to specified customer account.</p>
     *
     * @param customerId an ID of a customer account related to authenticated user.
     * @param time a timestamp of successful authentication (in milliseconds since epoch).
     */
    public void recordLastLoginTime(int customerId, long time) {
        this.mapper.recordLastLoginTime(customerId, time);
    }

    /**
     * Whether a shared-service tenant may use the management plane. Called from authentication after the user's
     * identity has been established; it deliberately does not use the caller's customer as authority.
     */
    public boolean isServiceCustomerActive(int customerId) {
        return ServiceCustomerStatus.ACTIVE.value().equals(mapper.findServiceStatus(customerId));
    }

    public boolean canManageCustomerAsTrustedOperator(int customerId) {
        SecurityContext context = SecurityContext.get();
        return context.isSuperAdmin() && context.canAccessCustomer(customerId)
                && sharedOperatingProfile() == SharedOperatingProfile.TRUSTED_FAMILY
                && isServiceCustomerActive(customerId);
    }

    public long platformDeviceCount() {
        return mapper.countPlatformDevices();
    }

    /** Changes a non-master shared-service tenant's lifecycle state. */
    public boolean updateServiceCustomerStatus(int customerId, ServiceCustomerStatus status) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("change service status of customer " + customerId);
        }
        if (status == null) {
            throw new IllegalArgumentException("A service customer status is required");
        }
        return mapper.updateServiceStatus(customerId, status.value()) == 1;
    }

    /** Shared installations fail closed to service-provider when upgrading an older schema or reading a bad value. */
    public SharedOperatingProfile sharedOperatingProfile() {
        // Only a confirmed absence permits trusted-family access. An unreadable marker fails closed.
        if (serviceProviderSeal != null && !Files.notExists(serviceProviderSeal, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            return SharedOperatingProfile.SERVICE_PROVIDER;
        }
        boolean sealed = mapper.findSharedOperatingProfileSealedAt() != null;
        String stored = sealed ? SharedOperatingProfile.SERVICE_PROVIDER.value() : mapper.findSharedOperatingProfile();
        if (SharedOperatingProfile.SERVICE_PROVIDER.value().equals(stored)) {
            try {
                persistServiceProviderSeal();
            } catch (IOException e) {
                log.error("Could not persist the service-provider seal", e);
            }
        }
        return SharedOperatingProfile.from(stored);
    }

    private void persistServiceProviderSeal() throws IOException {
        if (serviceProviderSeal == null) return;
        try (java.nio.channels.FileChannel marker = java.nio.channels.FileChannel.open(serviceProviderSeal,
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
            marker.force(true);
        } catch (java.nio.file.FileAlreadyExistsException e) {
            if (!Files.isRegularFile(serviceProviderSeal, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw e;
        }
        // Persist the directory entry as well as the file on the supported Linux deployments.
        try (java.nio.channels.FileChannel directory = java.nio.channels.FileChannel.open(serviceProviderSeal.getParent(),
                java.nio.file.StandardOpenOption.READ)) {
            directory.force(true);
        }
    }

    /**
     * Changes the policy boundary and revokes every identity token in one transaction. Tenant records are deliberately
     * untouched; users must sign in again before any request is evaluated under the new profile.
     */
    @Transactional
    public boolean updateSharedOperatingProfile(SharedOperatingProfile profile) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("change shared operating profile");
        }
        if (profile != SharedOperatingProfile.SERVICE_PROVIDER ||
                !sharedOperatingProfile().canPromoteTo(profile)) return false;
        if (platformDeviceCount() > 0) return false;
        boolean changed = mapper.updateSharedOperatingProfile(profile.value()) > 0;
        if (changed) {
            mapper.revokePlatformEnrollmentTokens(System.currentTimeMillis());
            userDAO.revokeAllSessions();
            try {
                persistServiceProviderSeal();
            } catch (IOException e) {
                throw new IllegalStateException("Could not persist the service-provider seal", e);
            }
        }
        return changed;
    }

    /** Changes only Service Mode plan fields; the inherited CRM profile update route remains untouched. */
    public boolean updateServiceCustomerLimits(Customer customer) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("change service customer limits");
        }
        if (!isServiceCustomer(mapper.findCustomerById(customer.getId()))) {
            return false;
        }
        if (customer.getDeviceLimit() < 0 || customer.getUserLimit() < 0
                || customer.getApplicationLimit() < 0 || customer.getSizeLimit() < 0) {
            throw new IllegalArgumentException("Service customer limits cannot be negative");
        }
        return mapper.updateServiceLimits(customer) == 1;
    }

    /** Deletion safety gate for Service Mode: no tenant with device records may be removed. */
    public boolean hasDevices(int customerId) {
        return deviceCount(customerId) > 0;
    }

    public long deviceCount(int customerId) {
        Long count = deviceMapper.countAllDevicesForCustomer(customerId);
        return count == null ? 0 : count;
    }

    /**
     * <p>Searches for the customer accounts matching the specified criteria.</p>
     *
     * @param request the parameters for customers search.
     * @return a list of customer accounts matching the search parameters.
     */
    public PaginatedData<Customer> searchCustomers(CustomerSearchRequest request) {
        if (!SecurityContext.get().isSuperAdmin()) {
            throw SecurityException.onAdminDataAccessViolation("Search customers");
        }
        final List<Customer> customers = this.mapper.searchCustomers(request);
        final Long totalItemsCount = this.mapper.countAllCustomers(request);
        return new PaginatedData<>(customers, totalItemsCount);
    }

    public Customer getSingleCustomer() {
        return mapper.findCustomerById(1);
    }

}
