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

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

import com.google.inject.Singleton;
import com.hmdm.event.ConfigurationUpdatedEvent;
import com.hmdm.event.EventService;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationSetting;
import com.hmdm.persistence.domain.Configuration;
import com.hmdm.persistence.domain.ConfigurationFile;
import com.hmdm.persistence.domain.ConfigurationUsage;
import com.hmdm.persistence.domain.ManagedAppPermission;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.persistence.domain.ConfigurationApplicationParameters;
import com.hmdm.persistence.mapper.ConfigurationMapper;
import com.hmdm.policy.CorePolicies;
import com.hmdm.security.SecurityException;
import com.hmdm.util.CryptoUtil;
import com.hmdm.util.DesiredConfigBuilder;
import com.hmdm.util.HostedFiles;
import com.hmdm.util.InputValidation;
import org.mybatis.guice.transactional.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.inject.Named;

@Singleton
public class ConfigurationDAO extends AbstractLinkedDAO<Configuration, Application> {

    private static final Logger log = LoggerFactory.getLogger(ConfigurationDAO.class);

    private final ConfigurationMapper mapper;
    private final ApplicationMapper applicationMapper;

    private final ApplicationSettingDAO applicationSettingDAO;
    private final ConfigurationFileDAO configurationFileDAO;
    private String baseUrl;
    private HostedFiles hostedFiles;
    private final EventService eventService;


    @Inject
    public ConfigurationDAO(ConfigurationMapper mapper,
                            ApplicationMapper applicationMapper,
                            ApplicationSettingDAO applicationSettingDAO,
                            ConfigurationFileDAO configurationFileDAO,
                            @Named("base.url") String baseUrl,
                            @Named("files.directory") String filesDirectory,
                            EventService eventService) {
        this.mapper = mapper;
        this.applicationMapper = applicationMapper;
        this.applicationSettingDAO = applicationSettingDAO;
        this.configurationFileDAO = configurationFileDAO;
        this.baseUrl = baseUrl;
        this.hostedFiles = new HostedFiles(filesDirectory, baseUrl);
        this.eventService = eventService;
        log.info("Base URL: " + baseUrl);
    }

    /** The user's configurations, as list rows: without their {@code extensions} (see {@link #withoutExtensions}). */
    public List<Configuration> getAllConfigurations() {
        return withoutExtensions(getListWithCurrentUser(currentUser ->
                this.mapper.getAllConfigurations(currentUser.getCustomerId(), currentUser.getId())));
    }

    /** The user's configurations matching {@code value}, as list rows: without their {@code extensions}. */
    public List<Configuration> getAllConfigurationsByValue(String value) {
        return withoutExtensions(getListWithCurrentUser(currentUser ->
                this.mapper.getAllConfigurationsByValue(currentUser.getCustomerId(), "%" + value + "%", currentUser.getId())));
    }

    /**
     * List rows leave out {@code extensions}, up to 64 KB a row that no list reads, as they leave out files and app
     * settings: one configuration (getConfigurationById) carries them. A row saved back as it is keeps what is stored,
     * since a save without extensions keeps them.
     */
    private static List<Configuration> withoutExtensions(List<Configuration> rows) {
        for (Configuration c : rows) c.setExtensions(null);
        return rows;
    }

    public Configuration getConfigurationByName(String name) {
        return getSingleRecord(customerId -> this.mapper.getConfigurationByName(customerId, name));
    }

    public boolean hasConfigurationAccess(int configurationId) {
        Configuration c = getSingleRecordWithCurrentUser(currentUser ->
                this.mapper.checkConfigurationAccess(currentUser.getCustomerId(), currentUser.getId(), configurationId));
        return c != null;
    }

    /** The current customer's configurations that have a managed background image: id, name and file id only. */
    public List<Configuration> getBackgroundImageUses() {
        return getListWithCurrentUser(currentUser -> this.mapper.getBackgroundImageUses(currentUser.getCustomerId()));
    }

    /** Of {@link #getBackgroundImageUses()}, the configurations the current user may open: one query for all. */
    public List<Configuration> getAccessibleBackgroundImageUses() {
        return getListWithCurrentUser(currentUser ->
                this.mapper.getAccessibleBackgroundImageUses(currentUser.getCustomerId(), currentUser.getId()));
    }

    /** True when an uploaded file is the managed background image of at least one configuration. */
    public boolean isBackgroundImageFileUsed(int fileId) {
        return this.mapper.countBackgroundImageFileReferences(fileId) > 0;
    }

    private static void validateConfiguration(Configuration configuration, Configuration stored) {
        configuration.setName(InputValidation.requireNonBlankSpacesTrimmed(
                configuration.getName(), InputValidation.MAX_CONFIG_NAME,
                "error.configuration.name.empty", "error.configuration.name.tooLong"));
        if (stored == null || !Objects.equals(stored.getQrParameters(), configuration.getQrParameters())) {
            configuration.setQrParameters(InputValidation.normalizeQrParameters(
                    configuration.getQrParameters(), "error.configuration.qr.invalid"));
        }
        configuration.setWifiSecurityType(InputValidation.optionalWifiSecurityType(
                configuration.getWifiSecurityType(), "error.configuration.wifi.security.invalid"));
        configuration.setSystemUpdateFrom(InputValidation.optionalHhMm(
                configuration.getSystemUpdateFrom(), "error.configuration.updateTime.invalid"));
        configuration.setSystemUpdateTo(InputValidation.optionalHhMm(
                configuration.getSystemUpdateTo(), "error.configuration.updateTime.invalid"));
        configuration.setAppUpdateFrom(InputValidation.optionalHhMm(
                configuration.getAppUpdateFrom(), "error.configuration.updateTime.invalid"));
        configuration.setAppUpdateTo(InputValidation.optionalHhMm(
                configuration.getAppUpdateTo(), "error.configuration.updateTime.invalid"));
        configuration.setPolicies(CorePolicies.validateAndNormalize(
                configuration.getPolicies(), configuration));
    }

    @Transactional
    public void insertConfiguration(Configuration config) {
        insertRecord(config, configuration -> {
            validateConfiguration(configuration, null);
            // Lock order: applications (ORDER BY id, FOR SHARE) -> configurations (FOR UPDATE), matching ApplicationDAO.
            if (configuration.isAutoUpdate()) {
                lockApplications(configuration.getApplications());
            }
            this.mapper.insertConfiguration(configuration);
            if (configuration.getVersion() == null) {
                configuration.setVersion(1);
            }
            insertApplications(configuration);
            if (configuration.isAutoUpdate()) {
                // Its apps went in on the latest version: the main and content app follow them, as on update.
                this.applicationMapper.recheckConfigurationMainApplication(configuration.getId());
                this.applicationMapper.recheckConfigurationContentApplication(configuration.getId());
            }
            if (configuration.getApplicationSettings() != null && !configuration.getApplicationSettings().isEmpty()) {
                this.mapper.insertConfigurationApplicationSettings(configuration.getId(), configuration.getApplicationSettings());
            }
            insertManagedAppPermissions(configuration);
            if (configuration.getApplicationUsageParameters() != null && !configuration.getApplicationUsageParameters().isEmpty()) {
                this.mapper.saveConfigurationApplicationUsageParameters(configuration.getId(), configuration.getApplicationUsageParameters());
            }

            final List<ConfigurationFile> files = configuration.getFiles();
            if (files != null && !files.isEmpty()) {
                this.mapper.insertConfigurationFiles(configuration.getId(), files);
            }
        });
    }

    private static List<Integer> extractSortedAppIds(List<Application> applications) {
        if (applications == null || applications.isEmpty()) {
            return Collections.emptyList();
        }
        return applications.stream()
                .filter(Objects::nonNull)
                .map(Application::getId)
                .filter(Objects::nonNull)
                .distinct()
                .sorted()
                .collect(Collectors.toList());
    }

    private void lockApplications(List<Application> applications) {
        List<Integer> appIds = extractSortedAppIds(applications);
        if (!appIds.isEmpty()) {
            this.applicationMapper.lockApplicationsByIds(appIds);
        }
    }

    private void insertApplications(Configuration configuration) {
        final List<Application> applications = configuration.getApplications();
        if (applications != null && !applications.isEmpty()) {
            applications.forEach(app -> app.setRemove(app.getAction() == 2));
            this.mapper.insertConfigurationApplications(configuration.getId(), applications);
        }
    }

    /**
     * Stores the save's permission rules (none sent: the stored ones stay) for the apps the configuration installs once
     * its apps are written, those sent or those kept. A rule for another app is dropped, not refused: another path (the
     * Applications page, a new version) can change a configuration's apps under the editor, and the console still holds
     * that app's rules, so refusing would make the configuration unsaveable.
     */
    private void insertManagedAppPermissions(Configuration configuration) {
        if (configuration.getManagedAppPermissions() == null) return;
        final Set<Integer> installed = this.mapper.getPlainConfigurationAppsOptimized(configuration.getId()).stream()
                .filter(app -> app.getAction() == DesiredConfigBuilder.ACTION_INSTALL)
                .map(Application::getId).collect(Collectors.toSet());
        final List<ManagedAppPermission> kept = configuration.getManagedAppPermissions().stream()
                .filter(rule -> installed.contains(rule.getApplicationId())).collect(Collectors.toList());
        if (!kept.isEmpty()) {
            this.mapper.insertManagedAppPermissions(configuration.getId(), kept);
        }
    }

    @Transactional
    public void updateConfiguration(Configuration config) {
        final Integer[] storedVersion = new Integer[1];
        updateRecord(
                config,
                id -> {
                    Configuration existing = this.mapper.getConfigurationById(id);
                    if (existing != null) {
                        storedVersion[0] = existing.getVersion();
                    }
                    return existing;
                },
                configuration -> {
                    // Lock order: applications (union of currently linked + incoming, ORDER BY id, FOR SHARE)
                    // -> configurations (FOR UPDATE), matching ApplicationDAO version publication.
                    this.applicationMapper.lockConfigurationAndIncomingApplications(
                            configuration.getId(), extractSortedAppIds(configuration.getApplications()));
                    this.mapper.lockConfiguration(configuration.getId());
                    Configuration stored = this.mapper.getConfigurationById(configuration.getId());
                    if (!configuration.isAutoUpdateSpecified() && stored != null) {
                        configuration.setAutoUpdate(stored.isAutoUpdate());
                    }
                    validateConfiguration(configuration, stored);
                    // Run the conditional UPDATE before mutating child tables so a version conflict causes zero
                    // child-table churn and rolls back cleanly.
                    int updated = this.mapper.updateConfiguration(configuration);
                    if (updated == 0) {
                        throw new ConfigurationConflictException(configuration.getId());
                    }
                    Integer baseVersion = configuration.getVersion() != null
                            ? configuration.getVersion()
                            : (stored != null ? stored.getVersion() : storedVersion[0]);
                    if (baseVersion != null) {
                        configuration.setVersion(baseVersion + 1);
                    }
                    // A list the request leaves out (null) keeps what is stored; an empty list clears it. A client that
                    // sends a configuration without its apps, files or app settings must not delete them.
                    if (configuration.getApplications() != null) {
                        this.mapper.removeConfigurationApplicationsById(configuration.getId());
                        insertApplications(configuration);
                    } else if (configuration.isAutoUpdate()) {
                        this.applicationMapper.autoUpdateConfigurationApplicationsToLatest(configuration.getId());
                    }

                    this.applicationMapper.recheckConfigurationMainApplication(configuration.getId());
                    this.applicationMapper.recheckConfigurationContentApplication(configuration.getId());
                    // #6159: When updating the configuration via configuration editor page the state of Kiosk Mode flag
                    // is specified explicitly by the submitted form value, so there is no need to re-check the state of
                    // that flag based on presence of content app in configuration
                    if (configuration.getApplicationSettings() != null) {
                        this.mapper.removeConfigurationApplicationSettingsById(configuration.getId());
                        if (!configuration.getApplicationSettings().isEmpty()) {
                            this.mapper.insertConfigurationApplicationSettings(configuration.getId(), configuration.getApplicationSettings());
                        }
                    }
                    if (configuration.getManagedAppPermissions() != null) {
                        this.mapper.removeManagedAppPermissions(configuration.getId());
                    }
                    insertManagedAppPermissions(configuration);
                    if (configuration.getApplicationUsageParameters() != null && !configuration.getApplicationUsageParameters().isEmpty()) {
                        this.mapper.saveConfigurationApplicationUsageParameters(configuration.getId(), configuration.getApplicationUsageParameters());
                    }

                    final List<ConfigurationFile> files = configuration.getFiles();
                    if (files != null) {
                        List<ConfigurationFile> legacyFiles = this.configurationFileDAO.getConfigurationFiles(configuration.getId());
                        Map<Integer,ConfigurationFile> legacyFilesMap = new HashMap<Integer, ConfigurationFile>();
                        for (ConfigurationFile file : legacyFiles) {
                            legacyFilesMap.put(file.getId(), file);
                        }

                        this.mapper.removeConfigurationFilesById(configuration.getId());
                        if (!files.isEmpty()) {
                            files.forEach(file -> {
                                if (!file.isOverrideDevicePath()) {
                                    file.setDevicePath(null);
                                }
                            });
                            files.stream()
                                    .filter(file -> file.getExternalUrl() != null)
                                    .forEach(file -> {
                                        ConfigurationFile legacyFile = legacyFilesMap.get(file.getId());
                                        if (legacyFile != null && file.getExternalUrl().equals(legacyFile.getExternalUrl())) {
                                            file.setChecksum(legacyFile.getChecksum());
                                        } else {
                                            file.setChecksum(externalFileChecksum(file.getExternalUrl(), this.hostedFiles));
                                        }
                                    });
                            this.mapper.insertConfigurationFiles(configuration.getId(), files);
                        }
                    }

                    // Deprecated and not used any more
/*                    final List<Integer> filesToRemove = config.getFilesToRemove();
                    if (filesToRemove != null) {
                        filesToRemove.forEach(fileId -> {
                            this.configurationFileDAO.removeFileFromDisk(fileId);
                        });
                    } */

                    this.eventService.fireEvent(new ConfigurationUpdatedEvent(configuration.getId()));
                },
                SecurityException::onConfigurationAccessViolation
        );
    }

    /** What uses the configuration, for a user who may open it. */
    public ConfigurationUsage getUsage(int id) {
        getConfigurationById(id);   // refuses one of another customer
        return this.mapper.getUsage(id, System.currentTimeMillis());
    }

    /**
     * Deletes the configuration unless something uses it ({@link ConfigurationUsage#refusal}). With {@code stopCodes},
     * first stops the enrollment codes that name it, undone when the delete is refused.
     *
     * <p>Takes the codes that name it, then the configuration, and counts under both locks: the order enrollment
     * takes them (its code, then the configuration through the new device's key), so the two can't deadlock, and
     * nothing counted as unused can start using it before the delete commits.</p>
     *
     * @throws ConfigurationReferenceExistsException something uses it (nothing changed)
     */
    @Transactional
    public void removeConfigurationById(Integer id, boolean stopCodes) {
        long now = System.currentTimeMillis();
        this.mapper.lockEnrollmentTokens(id);
        if (stopCodes) {
            this.mapper.stopEnrollmentTokens(id, now);
        }
        this.mapper.lockConfiguration(id);
        this.mapper.clearUnusedNewDeviceConfiguration(id);
        updateById(
                id,
                this.mapper::getConfigurationById,
                configuration -> {
                    ConfigurationUsage usage = this.mapper.getUsage(id, now);
                    if (usage.refusal() != null) {
                        throw new ConfigurationReferenceExistsException(id, usage);
                    }
                    this.mapper.removeConfigurationById(configuration.getId());
                },
                SecurityException::onConfigurationAccessViolation
        );
    }

    public List<Application> getConfigurationApplications(Integer id) {
        return getLinkedList(
                id,
                this.mapper::getConfigurationById,
                customerId -> this.mapper.getConfigurationApplications(customerId, id, "ca" + CryptoUtil.randomHexString(8)),
                SecurityException::onConfigurationAccessViolation
        );
    }

    @Transactional
    public List<Application> getPlainConfigurationApplications(Integer id) {
        String tblName = "ca" + CryptoUtil.randomHexString(8);
        mapper.createTempConfigAppTable(tblName, id);
        return getLinkedList(
                id,
                this.mapper::getConfigurationById,
                customerId -> this.mapper.getPlainConfigurationApplications(customerId, tblName, id),
                SecurityException::onConfigurationAccessViolation
        );
    }

    public boolean isAppInstalledInConfiguration(String pkg, Integer configurationId) {
        return this.mapper.isAppInstalledInConfiguration(pkg, configurationId);
    }

    public Configuration getConfigurationById(Integer id) {
        return getSingleRecord(() -> this.mapper.getConfigurationById(id), SecurityException::onConfigurationAccessViolation);
    }

    @Transactional
    public Configuration getConfigurationByIdFull(Integer id) {
        final Configuration configuration = getSingleRecord(() -> this.mapper.getConfigurationById(id), SecurityException::onConfigurationAccessViolation);
        if (configuration != null) {
            final List<ApplicationSetting> appSettings = this.applicationSettingDAO.getApplicationSettingsByConfigurationId(id);
            configuration.setApplicationSettings(appSettings);
            configuration.setManagedAppPermissions(this.mapper.getManagedAppPermissions(id));

            final List<ConfigurationApplicationParameters> applicationParameters = this.mapper.getApplicationParameters(id);
            configuration.setApplicationUsageParameters(applicationParameters);

            final List<ConfigurationFile> files = this.configurationFileDAO.getConfigurationFiles(id);
            configuration.setFiles(files);

        }

        return configuration;
    }

    /**
     * <p>Upgrades the useage of specified application by specified configuration to most recent version available for
     * application.</p>
     *
     * @param configurationId an ID of a configuration to upgrade application version for.
     * @param applicationId an ID of application to upgrade.
     */
    @Transactional
    public void upgradeConfigurationApplication(Integer configurationId, Integer applicationId) {
        updateLinkedData(configurationId,
                this.mapper::getConfigurationById,
                configuration -> {
                    // Lock order as in updateConfiguration: the application, the configuration, then its app links.
                    this.applicationMapper.lockApplicationsByIds(Collections.singletonList(applicationId));
                    this.mapper.lockConfiguration(configuration.getId());
                    this.mapper.upgradeConfigurationApplication(configuration.getId(), applicationId);
                    this.mapper.bumpVersion(configuration.getId());
                    log.debug("Upgraded application #{} to most recent version for configuration #{}",
                            applicationId, configurationId);
                },
                SecurityException::onConfigurationAccessViolation
        );
    }

    /**
     * The checksum stored with a configuration file's external URL (the Headwind launcher compares it with the file it
     * downloads): the MD5 of the file when this server hosts it ({@code <base.url>/files/...}), read from disk; empty for
     * any other URL, however it is spelled (never an error: saving a configuration must not depend on its file URLs).
     * The server never fetches a URL to hash it; the Files page only accepts http(s) URLs for new or changed files.
     */
    static String externalFileChecksum(String url, HostedFiles hosted) {
        File local;
        try {
            local = url == null || hosted == null ? null : hosted.localFile(url);
        } catch (RuntimeException e) {
            local = null;
        }
        if (local == null) {
            return "";
        }
        try (InputStream in = new FileInputStream(local)) {
            return CryptoUtil.calculateChecksum(in);
        } catch (NoSuchAlgorithmException | IOException e) {
            log.error("Failed to calculate checksum for hosted file: {}", url, e);
            return "";
        }
    }

    // Moved baseUrl here from resources due to a weird Guice issue (bug?):
    // the resource singleton initializes multiple times and (for DeviceResource)
    // baseUrl is injected incorrectly (either an empty string or a wrong context parameter)
    // This is apparently due to call the constructor from a background thread
    // Nevermind, looks like injection of baseUrl in this DAO object works well!
    public String getBaseUrl() {
        return baseUrl;
    }
}
