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
import java.io.IOException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.google.inject.Singleton;
import javax.inject.Named;
import com.hmdm.persistence.domain.ApplicationVersion;
import com.hmdm.persistence.domain.User;
import com.hmdm.rest.json.APKFileDetails;
import com.hmdm.rest.json.ApplicationConfigurationLink;
import com.hmdm.rest.json.ApplicationVersionConfigurationLink;
import com.hmdm.rest.json.LinkConfigurationsToAppRequest;
import com.hmdm.rest.json.LinkConfigurationsToAppVersionRequest;
import com.hmdm.rest.json.LookupItem;
import com.hmdm.util.*;
import org.apache.commons.codec.digest.DigestUtils;
import org.glassfish.jersey.jaxb.internal.XmlJaxbElementProvider;
import org.mybatis.guice.transactional.Transactional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.hmdm.persistence.domain.Application;
import com.hmdm.persistence.domain.ApplicationType;
import com.hmdm.persistence.domain.Customer;
import com.hmdm.persistence.mapper.ApplicationMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;

import javax.validation.constraints.NotNull;

@Singleton
public class ApplicationDAO extends AbstractLinkedDAO<Application, ApplicationConfigurationLink> {

    private static final Logger log = LoggerFactory.getLogger(ApplicationDAO.class);

    private final ApplicationMapper mapper;
    private final CustomerDAO customerDAO;
    private final String filesDirectory;
    private final String baseUrl;
    private final String apkTrustedUrl;
    private final HostedFiles hostedFiles;
    private APKFileAnalyzer apkFileAnalyzer;

    @Inject
    public ApplicationDAO(ApplicationMapper mapper, CustomerDAO customerDAO,
                          @Named("files.directory") String filesDirectory,
                          @Named("base.url") String baseUrl,
                          @Named("apk.trusted.url") String apkTrustedUrl,
                          APKFileAnalyzer apkFileAnalyzer) {
        this.mapper = mapper;
        this.customerDAO = customerDAO;
        this.filesDirectory = filesDirectory;
        this.baseUrl = baseUrl;
        this.apkTrustedUrl = apkTrustedUrl;
        this.apkFileAnalyzer = apkFileAnalyzer;
        this.hostedFiles = new HostedFiles(filesDirectory, baseUrl);
    }

    public List<Application> getAllApplications() {
        return getList(this.mapper::getAllApplications);
    }

    public List<Application> getAllApplicationsByValue(String value) {
        return getList(customerId -> this.mapper.getAllApplicationsByValue(customerId, "%" + value + "%"));
    }

    public List<Application> getAllApplicationsByUrl(String url) {
        List<Application> appList = getList(customerId -> this.mapper.getAllApplicationsByUrl(customerId, url));
        if (appList == null || appList.size() == 0) {
            // There's an issue with the last slash, it's sometimes duplicated!
            int i = url.lastIndexOf('/');
            if (i != -1) {
                String url1 = url.substring(0, i) + '/' + url.substring(i);
                return getList(customerId -> this.mapper.getAllApplicationsByUrl(customerId, url1));
            }
        }
        return appList;
    }

    /**
     * <p>Creates new application record in DB.</p>
     *
     * @param application an application record to be created.
     * @throws DuplicateApplicationException if another application record with same package ID and version already
     *         exists either for current or master customer account.
     */
    @Transactional
    public int insertApplication(Application application) {
        log.debug("Entering #insertApplication: application = {}", application);

        // The applications.type column is NOT NULL (DEFAULT 'app'), but the mapper INSERTs it explicitly —
        // so a client that omits type (e.g. the console's Add-to-Library call) would write an explicit NULL
        // and violate the constraint, silently failing the save. Default it here for the whole create path.
        if (application.getType() == null) {
            application.setType(ApplicationType.app);
        }

        // applicationVersions.version is NOT NULL. A split bundle has no version NAME (only a versionCode),
        // so the console omits it — fall back to the versionCode string so the version insert can't fail.
        if (application.getVersion() == null || application.getVersion().trim().isEmpty()) {
            application.setVersion(String.valueOf(application.getVersionCode()));
        }

        // Validate fields independent of APK analysis before moving/deleting any file in served storage.
        application.setSha256(InputValidation.optionalSha256(
                application.getSha256(), "error.application.sha256.invalid"));
        application.setParts(InputValidation.optionalParts(
                application.getParts(), "error.params.invalid",
                "error.application.url.invalid", "error.application.sha256.invalid"));

        // If an APK-file was set for new app then make the file available in Files area and parse the app parameters
        // from it (package ID, version)
        final String filePath = application.getFilePath();
        if (filePath != null && !filePath.trim().isEmpty()) {
            final int customerId = SecurityContext.get().getCurrentUser().get().getCustomerId();
            Customer customer = customerDAO.findById(customerId);

            File movedFile = null;
            try {
                movedFile = FileUtil.moveFile(customer, filesDirectory, null, filePath);
            } catch (FileExistsException e) {
                FileUtil.deleteFile(customer, filesDirectory, FileUtil.getNameFromTmpPath(filePath));
                movedFile = FileUtil.moveFile(customer, filesDirectory, null, filePath);
            }
            if (movedFile != null) {
                final String fileName = movedFile.getAbsolutePath();
                final APKFileDetails apkFileDetails = this.apkFileAnalyzer.analyzeFile(fileName);

                // If URL is not specified explicitly for new app then set the application URL to reference to that
                // file
                if ((application.getUrl() == null || application.getUrl().trim().isEmpty())) {
                    application.setUrl(FileUtil.createFileUrl(this.baseUrl, customer.getFilesDir(), movedFile.getName()));
                }

                application.setPkg(apkFileDetails.getPkg());
                application.setVersion(apkFileDetails.getVersion());
                if (application.getVersion() == null || application.getVersion().trim().isEmpty()) {
                    application.setVersion(String.valueOf(application.getVersionCode()));
                }
                application.setRequestedPermissions(encodeRequestedPermissions(apkFileDetails.getRequestedPermissions()));
                // APK architecture is determined on a previous step, and can be overridden by user's request
                //application.setArch(apkFileDetails.getArch());
            } else {
                log.error("Could not move the uploaded .apk-file {}", filePath);
                throw new DAOException("Could not move the uploaded .apk-file");
            }
        }

        application.setName(InputValidation.requireNonBlank(
                application.getName(), InputValidation.MAX_APP_NAME,
                "error.application.name.empty", "error.application.name.tooLong"));
        application.setPkg(InputValidation.requireAndroidPackage(
                application.getPkg(), InputValidation.MAX_APP_PKG,
                application.isSystem(), "error.application.pkg.invalid"));
        application.setVersion(InputValidation.requireNoControlChars(
                application.getVersion(), InputValidation.MAX_APP_VERSION,
                "error.application.version.empty", "error.application.version.tooLong",
                "error.application.version.invalid"));
        application.setUrl(InputValidation.optionalHttpUrl(
                application.getUrl(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
        application.setUrlArmeabi(InputValidation.optionalHttpUrl(
                application.getUrlArmeabi(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
        application.setUrlArm64(InputValidation.optionalHttpUrl(
                application.getUrlArm64(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));

        guardDuplicateApp(application);

        insertRecord(application, this.mapper::insertApplication);
        final ApplicationVersion applicationVersion = new ApplicationVersion(application);

        this.mapper.insertApplicationVersion(applicationVersion);
        this.mapper.recalculateLatestVersion(application.getId());

        return application.getId();
    }

    /**
     * <p>Creates new application record in DB.</p>
     *
     * @param application an application record to be created.
     */
    @Transactional
    public int insertWebApplication(Application application) {
        log.debug("Entering #insertWebApplication: application = {}", application);

        final Optional<Integer> currentCustomerId = SecurityContext.get().getCurrentCustomerId();
        if (currentCustomerId.isPresent()) {
            application.setName(InputValidation.requireNonBlank(
                    application.getName(), InputValidation.MAX_APP_NAME,
                    "error.application.name.empty", "error.application.name.tooLong"));
            application.setUrl(InputValidation.requireHttpUrl(
                    application.getUrl(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
            application.setType(ApplicationType.web);

            String pkg;
            Long count;
            do {
                pkg = DigestUtils.sha1Hex(application.getUrl() + System.currentTimeMillis());
                count = this.mapper.countByPackageId(currentCustomerId.get(), pkg);
            } while (count > 0);

            application.setPkg(pkg);
            application.setVersion("0");

            insertRecord(application, this.mapper::insertApplication);

            final ApplicationVersion applicationVersion = new ApplicationVersion(application);

            this.mapper.insertApplicationVersion(applicationVersion);
            this.mapper.recalculateLatestVersion(application.getId());

            return application.getId();
        } else {
            throw SecurityException.onAnonymousAccess();
        }
    }

    /**
     * <p>Checks if another application with the same package ID already exists for the current customer.
     * Scoped strictly to the current tenant so non-master tenants can still override master common apps,
     * and skipped for web applications.</p>
     *
     * @param application an application to check against duplicates.
     * @throws DuplicateApplicationException if a duplicated application is found for the same customer.
     */
    private void guardDuplicateApp(Application application) {
        if (application.getType() == ApplicationType.web || application.getPkg() == null) {
            return;
        }
        SecurityContext.get().getCurrentCustomerId().ifPresent(customerId -> {
            final List<Application> dbApps = this.mapper.findByPackageId(customerId, application.getPkg());
            if (dbApps != null) {
                for (Application dbApp : dbApps) {
                    if (dbApp.getCustomerId() == customerId) {
                        throw new DuplicateApplicationException(
                                application.getPkg(), application.getVersion(), dbApp.getCustomerId());
                    }
                }
            }
        });
    }

    /**
     * <p>Checks if another application version with same version number already exists for specified application or
     * not.</p>
     *
     * @param application an application to check against duplicates.
     * @param version an application version to check against duplicates.
     * @throws DuplicateApplicationException if a duplicated application is found.
     */
    private void guardDuplicateAppVersion(Application application, ApplicationVersion version) {
        if (getDuplicateAppVersion(application, version) != 0) {
            throw new DuplicateApplicationException(application.getPkg(), version.getVersion(), application.getCustomerId());
        }
    }

    /**
     * <p>Checks if another application version with same version number already exists for specified application or
     * not.</p>
     *
     * @param application an application to check against duplicates.
     * @param version an application version to check against duplicates.
     * @return id of a duplicated application if found, otherwise 0
     */
    private int getDuplicateAppVersion(Application application, ApplicationVersion version) {
        return this.mapper.getDuplicateVersionForApp(
                application.getId(), version.getId() == null ? -1 : version.getId(), version.getVersion()
        );
    }

    /**
     * <p>Checks if another application with same package ID and version already exists or not.</p>
     *
     * @param application an application to check against duplicates.
     * @throws DuplicateApplicationException if a duplicated application is found.
     */
//    private void guardDowngradeAppVersion(Application application) {
//        if (application.getPkg() != null && application.getVersion() != null) {
//            final List<Application> dbApps = findByPackageIdAndNewerVersion(application.getPkg(), application.getVersion());
//            if (!dbApps.isEmpty()) {
//                throw new RecentApplicationVersionExistsException(application.getPkg(), application.getVersion(), dbApps.get(0).getCustomerId());
//            }
//        }
//    }

    /**
     * <p>Checks if another application with same package ID and version already exists or not.</p>
     *
     * @param application an application to check against duplicates.
     * @throws DuplicateApplicationException if a duplicated application is found.
     */
//    private void guardDowngradeAppVersion(Application application, ApplicationVersion version) {
//        if (application.getPkg() != null && version.getVersion() != null) {
//            final List<Application> dbApps = findByPackageIdAndNewerVersion(application.getPkg(), version.getVersion());
//            if (!dbApps.isEmpty()) {
//                throw new RecentApplicationVersionExistsException(application.getPkg(), version.getVersion(), dbApps.get(0).getCustomerId());
//            }
//        }
//    }

    /**
     * <p>Updates existing application record in DB.</p>
     *
     * @param application an application record to be updated.
     * @throws DuplicateApplicationException if another application record with same package ID and version already
     *         exists either for current or master customer account.
     */
    @Transactional
    public void updateApplication(Application application) {
        updateRecord(application, this.mapper::findById, record -> {
            Application existing = this.mapper.findById(record.getId());
            record.setName(InputValidation.requireNonBlank(
                    record.getName(), InputValidation.MAX_APP_NAME,
                    "error.application.name.empty", "error.application.name.tooLong"));
            if (!Objects.equals(existing == null ? null : existing.getPkg(), record.getPkg())) {
                record.setPkg(InputValidation.requireAndroidPackage(
                        record.getPkg(), InputValidation.MAX_APP_PKG,
                        record.isSystem(), "error.application.pkg.invalid"));
            }
            if (record.getType() == null) {
                record.setType(existing != null && existing.getType() != null ? existing.getType() : ApplicationType.app);
            }
            if (record.getVersion() != null && !record.getVersion().trim().isEmpty()) {
                record.setVersion(InputValidation.requireNoControlChars(
                        record.getVersion(), InputValidation.MAX_APP_VERSION,
                        "error.application.version.empty", "error.application.version.tooLong",
                        "error.application.version.invalid"));
            }
            record.setUrl(InputValidation.optionalHttpUrl(
                    record.getUrl(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
            record.setUrlArmeabi(InputValidation.optionalHttpUrl(
                    record.getUrlArmeabi(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
            record.setUrlArm64(InputValidation.optionalHttpUrl(
                    record.getUrlArm64(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
            record.setSha256(InputValidation.optionalSha256(
                    record.getSha256(), "error.application.sha256.invalid"));
            this.mapper.updateApplication(record);
        }, SecurityException::onApplicationAccessViolation);
    }

    /**
     * <p>Updates existing web application record in DB.</p>
     *
     * @param application an application record to be updated.
     * @throws DuplicateApplicationException if another application record with same package ID and version already
     *         exists either for current or master customer account.
     */
    @Transactional
    public void updateWebApplication(Application application) {
        final Optional<Integer> currentCustomerId = SecurityContext.get().getCurrentCustomerId();
        if (currentCustomerId.isPresent()) {
            updateRecord(application, this.mapper::findById, record -> {
                record.setName(InputValidation.requireNonBlank(
                        record.getName(), InputValidation.MAX_APP_NAME,
                        "error.application.name.empty", "error.application.name.tooLong"));
                record.setUrl(InputValidation.requireHttpUrl(
                        record.getUrl(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
                record.setType(ApplicationType.web);
                record.setPkg(this.mapper.findById(record.getId()).getPkg());
                record.setVersion("0");
                this.mapper.updateApplication(record);
            }, SecurityException::onApplicationAccessViolation);
        } else {
            throw SecurityException.onAnonymousAccess();
        }
    }

    private static void validateApplicationVersion(ApplicationVersion version) {
        if (version == null) {
            throw new ValidationException("error.params.invalid");
        }
        version.setVersion(InputValidation.requireNoControlChars(
                version.getVersion(), InputValidation.MAX_APP_VERSION,
                "error.application.version.empty", "error.application.version.tooLong",
                "error.application.version.invalid"));
        version.setUrl(InputValidation.optionalHttpUrl(
                version.getUrl(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
        version.setUrlArmeabi(InputValidation.optionalHttpUrl(
                version.getUrlArmeabi(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
        version.setUrlArm64(InputValidation.optionalHttpUrl(
                version.getUrlArm64(), InputValidation.MAX_APP_URL, "error.application.url.invalid"));
        version.setSha256(InputValidation.optionalSha256(
                version.getSha256(), "error.application.sha256.invalid"));
        if (version.isPartsSet() || version.getParts() != null) {
            version.setParts(InputValidation.optionalParts(
                    version.getParts(), "error.params.invalid",
                    "error.application.url.invalid", "error.application.sha256.invalid"));
        }
    }

    /**
     * <p>Stores the SHA-256 (apkHash form, see {@code InstallIntegrity.toApkHash}) of a version's APK, for a version of
     * an application the current user may change.</p>
     *
     * @return false when there is no such version.
     */
    public boolean saveApkHash(Integer applicationVersionId, String apkHash) {
        final ApplicationVersion version = applicationVersionId == null ? null
                : this.mapper.findVersionById(applicationVersionId);
        if (version == null) {
            return false;
        }
        getEditableApplication(version.getApplicationId());
        this.mapper.saveApkFileHash(applicationVersionId, apkHash);
        return true;
    }

    /**
     * <p>Updates existing application version record in DB.</p>
     *
     * @param applicationVersion an application version record to be updated.
     * @throws DuplicateApplicationException if another application record with same package ID and version already
     *         exists either for current or master customer account.
     */
    @Transactional
    public Set<Integer> updateApplicationVersion(ApplicationVersion applicationVersion) {
        if (applicationVersion == null) {
            throw new ValidationException("error.params.invalid");
        }
        // The version decides which application is affected, not the applicationId sent with it
        final ApplicationVersion dbApplicationVersion = applicationVersion.getId() == null ? null
                : this.mapper.findVersionById(applicationVersion.getId());
        if (dbApplicationVersion == null) {
            throw SecurityException.onApplicationVersionAccessViolation(applicationVersion.getId());
        }
        applicationVersion.setApplicationId(dbApplicationVersion.getApplicationId());
        final Application application = getEditableApplication(dbApplicationVersion.getApplicationId());

        validateApplicationVersion(applicationVersion);
        if (!applicationVersion.isPartsSet()) {
            applicationVersion.setParts(dbApplicationVersion.getParts());
        }
        guardDuplicateAppVersion(application, applicationVersion);

        String existingUrl = dbApplicationVersion.getUrl();
        if (existingUrl != null && existingUrl.trim().isEmpty()) {
            existingUrl = null;
        }

        if (applicationVersion.getUrl() != null && applicationVersion.getUrl().trim().isEmpty()) {
            applicationVersion.setUrl(null);
        }
        final String newUrl = applicationVersion.getUrl();
        
        boolean urlChanged = newUrl == null && existingUrl != null ||
                newUrl != null && existingUrl == null ||
                newUrl != null && !newUrl.equals(existingUrl);
        boolean isTrustedUrl = newUrl != null && !apkTrustedUrl.equals("") &&
                newUrl.startsWith(apkTrustedUrl);
        if (applicationVersion.getSha256() != null) {
            applicationVersion.setApkHash(InstallIntegrity.toApkHash(applicationVersion.getSha256()));
        } else if (urlChanged && !isTrustedUrl) {
            applicationVersion.setApkHash(null);
        } else {
            applicationVersion.setApkHash(dbApplicationVersion.getApkHash());
        }

        final Integer currentLatestVersionId = application.getLatestVersion();

        this.mapper.updateApplicationVersion(applicationVersion);
        this.mapper.recalculateLatestVersion(application.getId());

        final Integer newLatestVersionId = this.mapper.findById(applicationVersion.getApplicationId()).getLatestVersion();
        if (newLatestVersionId != null && !newLatestVersionId.equals(currentLatestVersionId)) {
            final ApplicationVersion newLatestVersion = this.mapper.findVersionById(newLatestVersionId);
            if (newLatestVersion != null) {
                return doAutoUpdateToApplicationVersion(newLatestVersion);
            }
        }
        return Collections.emptySet();
    }

    /**
     * <p>Removes the application referenced by the specified ID. The associated application versions are removed as
     * well.</p>
     *
     * @param id an ID of an application to delete.
     * @throws SecurityException if current user is not granted a permission to delete the specified application.
     */
    @Transactional
    public void removeApplicationById(Integer id, boolean removeApk) {
        Application dbApplication = this.mapper.findById(id);
        if (dbApplication != null && dbApplication.isCommonApplication()) {
            if (!SecurityContext.get().isSuperAdmin()) {
                throw SecurityException.onAdminDataAccessViolation("delete common application");
            }
        }

        boolean used = this.mapper.isApplicationUsedInConfigurations(id);
        if (used) {
            throw new ApplicationReferenceExistsException(id, "configurations");
        }

        List<ApplicationVersion> versions = getApplicationVersions(id);

        updateById(
                id,
                this::findById,
                (record) -> this.mapper.removeApplicationById(record.getId()),
                SecurityException::onApplicationAccessViolation
        );

        if (removeApk) {
            final int customerId = SecurityContext.get().getCurrentUser().get().getCustomerId();
            final Customer customer = customerDAO.findById(customerId);
            for (ApplicationVersion version : versions) {
                removeVersionApk(customer, version.getId(), version.getUrl());
                removeVersionApk(customer, version.getId(), version.getUrlArmeabi());
                removeVersionApk(customer, version.getId(), version.getUrlArm64());
            }
        }

    }

    private void removeVersionApk(Customer customer, Integer id, String url) {
        if (url != null && !url.trim().isEmpty()) {
            // This call follows deletion of the row/version. Preserve a hosted file when another
            // Library version still references it, including an older non-latest version.
            if (this.mapper.countAllApplicationsByUrl(customer.getId(), url) > 0) {
                log.info("Keeping APK-file {} related to deleted application version #{} because another Library version still references it", url, id);
                return;
            }
            final String apkFile = FileUtil.translateURLToLocalFilePath(customer, url, baseUrl);
            if (apkFile != null) {
                final boolean deleted = FileUtil.deleteFile(customer, filesDirectory, apkFile);
                if (!deleted) {
                    log.warn("Could not delete the APK-file {} related to deleted application version #{}", apkFile, id);
                }
            }
        }
    }

    public List<ApplicationConfigurationLink> getApplicationConfigurations(Integer id) {
        final int userId = SecurityContext.get().getCurrentUser().get().getId();
        return getLinkedList(
                id,
                this::findById,
                customerId -> this.mapper.getApplicationConfigurations(customerId, userId, id),
                SecurityException::onApplicationAccessViolation
        );
    }

    public List<ApplicationVersionConfigurationLink> getApplicationVersionConfigurations(Integer versionId) {
        final ApplicationVersion applicationVersion = findApplicationVersionById(versionId);
        final Application application = this.mapper.findById(applicationVersion.getApplicationId());
        final User user = SecurityContext.get().getCurrentUser().get();
        final int userCustomerId = user.getCustomerId();

        if (application.isCommon() || application.getCustomerId() == userCustomerId) {
            return this.mapper.getApplicationVersionConfigurationsWithCandidates(userCustomerId, user.getId(),
                    application.getId(), versionId);
        } else {
            throw SecurityException.onApplicationAccessViolation(application);
        }
    }

    /**
     * <p>Gets the persisted application the current user may modify: one of the user's customer (any customer for a
     * super-admin).</p>
     *
     * @throws SecurityException if the application does not exist or belongs to another customer.
     */
    private Application getEditableApplication(Integer id) {
        final Application application = id == null ? null : this.mapper.findById(id);
        if (application == null) {
            throw SecurityException.onApplicationAccessViolation(id);
        }
        SecurityContext.get().getCurrentUser()
                .filter(u -> u.isSuperAdmin() || u.getCustomerId() == application.getCustomerId())
                .orElseThrow(() -> SecurityException.onApplicationAccessViolation(application));
        return application;
    }

    /**
     * <p>Gets the persisted application the user may link to configurations: an own application or a common one.</p>
     *
     * @throws SecurityException if the application does not exist or belongs to another customer.
     */
    private Application getLinkableApplication(User user, Integer id) {
        final Application application = id == null ? null : this.mapper.findById(id);
        if (application == null) {
            throw SecurityException.onApplicationAccessViolation(id);
        }
        return requireVisible(user, application);
    }

    /** {@code application} when it is the user's customer's or a common one; a security exception otherwise. */
    private static Application requireVisible(User user, Application application) {
        if (!application.isCommonApplication() && application.getCustomerId() != user.getCustomerId()) {
            throw SecurityException.onApplicationAccessViolation(application);
        }
        return application;
    }

    /**
     * <p>Drops the links to configurations the user may not edit: configurations of other customers and, for a user
     * limited to some configurations, the other ones.</p>
     */
    private <L> void retainEditableConfigurations(User user, List<L> links, Function<L, Integer> configurationId) {
        final Set<Integer> customerConfigurations = new HashSet<>(this.mapper.getCustomerConfigurationIds(user.getCustomerId()));
        links.removeIf(link -> {
            final Integer id = configurationId.apply(link);
            return !customerConfigurations.contains(id) || !user.mayUseConfiguration(id);
        });
    }

    /**
     * @return the ids of the configurations whose links to this application (or another one with its package), main
     *         app or content app changed, so their devices can be told
     */
    @Transactional
    public Set<Integer> updateApplicationConfigurations(LinkConfigurationsToAppRequest request) {
        final User user = SecurityContext.get().getCurrentUser().orElseThrow(SecurityException::onAnonymousAccess);
        final int customerId = user.getCustomerId();
        // Links change for the persisted application only, and within the caller's configurations only
        final int applicationId = getLinkableApplication(user, request.getApplicationId()).getId();
        lockForLinkEdit(customerId, applicationId);
        retainEditableConfigurations(user, request.getConfigurations(), ApplicationConfigurationLink::getConfigurationId);
        final Map<Integer, String> before = configurationLinkStates(customerId, applicationId);

        final List<ApplicationConfigurationLink> activeLinks = request.getConfigurations()
                .stream()
                .filter(c -> c.getAction() == 1)
                .collect(Collectors.toList());
        if (!activeLinks.isEmpty()) {
            activeLinks.forEach(link -> {
                final int deletedCount = this.mapper.deleteApplicationConfigurationLinksForSamePkg(
                        applicationId, link.getConfigurationId(), customerId
                );
                log.debug("Deleted {} links to applications with same package as for application #{} for configuration #{}",
                        deletedCount, applicationId, link.getConfigurationId());
            });
        }

        final List<ApplicationConfigurationLink> deletedLinks = request.getConfigurations()
                .stream()
                .filter(c -> c.getId() != null && c.getAction() == 0)
                .collect(Collectors.toList());
        deletedLinks.forEach(link -> {
            // Keyed on the configuration that was checked above, not just on the link id
            this.mapper.deleteApplicationConfigurationLink(link.getId(), applicationId, link.getConfigurationId(), customerId);
        });

        final List<ApplicationConfigurationLink> updatedLinks = request.getConfigurations()
                .stream()
                .filter(c -> c.getId() != null && c.getAction() > 0)
                .collect(Collectors.toList());
        updatedLinks.forEach(link -> this.mapper.updateApplicationConfigurationLink(link, applicationId, customerId));

        final List<ApplicationConfigurationLink> newLinks = request.getConfigurations()
                .stream()
                .filter(c -> c.getId() == null && c.getAction() > 0)
                .collect(Collectors.toList());
        this.insertApplicationConfigurations(applicationId, newLinks);

        this.mapper.recheckConfigurationMainApplications(customerId);
        this.mapper.recheckConfigurationContentApplications(customerId);
        // Kiosk mode is left as the configuration was saved, as on the configuration page: MDMesh kiosk runs the main
        // app, not the legacy content app.
        Set<Integer> changed = changedConfigurations(before, configurationLinkStates(customerId, applicationId));
        if (!changed.isEmpty()) {
            this.mapper.bumpConfigurationVersions(changed);
        }
        return changed;
    }

    /** @return the ids of the configurations whose links changed, see {@link #updateApplicationConfigurations} */
    @Transactional
    public Set<Integer> updateApplicationVersionConfigurations(LinkConfigurationsToAppVersionRequest request, User user) {
        final int applicationVersionId = request.getApplicationVersionId();
        final int applicationId = findApplicationVersionById(applicationVersionId).getApplicationId();
        lockForLinkEdit(user.getCustomerId(), applicationId);
        final Map<Integer, String> before = configurationLinkStates(user.getCustomerId(), applicationId);
        this.removeApplicationConfigurationsByVersionId(applicationVersionId, user);

        // If this version is set for installation, then other versions of same app must be set for de-installation
        final List<ApplicationVersionConfigurationLink> configurations = request.getConfigurations();
        retainEditableConfigurations(user, configurations, ApplicationVersionConfigurationLink::getConfigurationId);
        configurations.forEach(link -> {
            if (link.getAction() == 1) {
                final int uninstalledCount = this.mapper.uninstallOtherVersions(
                        applicationVersionId, link.getConfigurationId(), user.getCustomerId());
                log.debug("Uninstalled {} application versions of application #{} ({}) for configuration #{} ({})",
                        uninstalledCount, link.getApplicationId(), link.getApplicationName(),
                        link.getConfigurationId(), link.getConfigurationName());

                // Update the Main App and Content App references to refer to new application version (if necessary)
//                final int mainAppUpdateCount
//                        = this.mapper.syncConfigurationMainApplication(link.getConfigurationId(), applicationVersionId);
//                log.debug("Synchronized {} main application versions of application #{} ({}) for configuration #{} ({})",
//                        mainAppUpdateCount, link.getApplicationId(), link.getApplicationName(),
//                        link.getConfigurationId(), link.getConfigurationName());
//                final int contentAppUpdateCount
//                        = this.mapper.syncConfigurationContentApplication(link.getConfigurationId(), applicationVersionId);
//                log.debug("Synchronized {} content application versions of application #{} ({}) for configuration #{} ({})",
//                        contentAppUpdateCount, link.getApplicationId(), link.getApplicationName(),
//                        link.getConfigurationId(), link.getConfigurationName());
            }
        });

        this.insertApplicationVersionConfigurations(applicationVersionId, configurations);

        this.mapper.recheckConfigurationMainApplications(user.getCustomerId());
        this.mapper.recheckConfigurationContentApplications(user.getCustomerId());
        // No kiosk mode re-check, see updateApplicationConfigurations.
        Set<Integer> changed = changedConfigurations(before, configurationLinkStates(user.getCustomerId(), applicationId));
        if (!changed.isEmpty()) {
            this.mapper.bumpConfigurationVersions(changed);
        }
        return changed;
    }

    /**
     * Before any link changes, in the order a configuration save takes them (application, configurations by id, then
     * links): in another order the two deadlock. The application lock keeps a new version from being published meanwhile.
     */
    private void lockForLinkEdit(int customerId, int applicationId) {
        this.mapper.lockApplicationsByIds(Collections.singletonList(applicationId));
        this.mapper.lockCustomerConfigurations(customerId);
    }

    private Map<Integer, String> configurationLinkStates(int customerId, int applicationId) {
        final Map<Integer, String> states = new HashMap<>();
        for (LookupItem item : this.mapper.getConfigurationLinkStates(customerId, applicationId)) {
            states.put(item.getId(), item.getName());
        }
        return states;
    }

    private static Set<Integer> changedConfigurations(Map<Integer, String> before, Map<Integer, String> after) {
        final Set<Integer> changed = new TreeSet<>();
        final Set<Integer> ids = new HashSet<>(before.keySet());
        ids.addAll(after.keySet());
        for (Integer id : ids) {
            if (!Objects.equals(before.get(id), after.get(id))) changed.add(id);
        }
        return changed;
    }

    public void removeApplicationConfigurationsByVersionId(Integer applicationVersionId, User user) {
        final ApplicationVersion applicationVersion = findApplicationVersionById(applicationVersionId);
        final Application application = this.mapper.findById(applicationVersion.getApplicationId());
        final int userCustomerId = SecurityContext.get().getCurrentUser().get().getCustomerId();

        if (application.isCommon() || application.getCustomerId() == userCustomerId) {
            if (!user.isAllConfigAvailable()) {
                this.mapper.removeApplicationVersionConfigurationsForLimitedUser(userCustomerId, user.getId(),
                        applicationVersionId);
            } else {
                this.mapper.removeApplicationVersionConfigurationsById(userCustomerId, applicationVersionId);
            }
        } else {
            throw SecurityException.onApplicationAccessViolation(application);
        }
    }

    public void insertApplicationVersionConfigurations(Integer applicationVersionId, List<ApplicationVersionConfigurationLink> configurations) {
        if (configurations != null && !configurations.isEmpty()) {
            final ApplicationVersion applicationVersion = findApplicationVersionById(applicationVersionId);
            final Application application = this.mapper.findById(applicationVersion.getApplicationId());
            final int userCustomerId = SecurityContext.get().getCurrentUser().get().getCustomerId();

            if (application.isCommon() || application.getCustomerId() == userCustomerId) {
                this.mapper.insertApplicationVersionConfigurations(application.getId(), applicationVersionId, configurations);
            } else {
                throw SecurityException.onApplicationAccessViolation(application);
            }

        }
    }

//    public void removeApplicationConfigurationsById(Integer applicationId) {
//        updateLinkedData(
//                applicationId,
//                this::findById,
//                app -> this.mapper.removeApplicationConfigurationsById(
//                        SecurityContext.get().getCurrentUser().get().getCustomerId(), app.getId()
//                ),
//                SecurityException::onApplicationAccessViolation
//        );
//    }

    public void insertApplicationConfigurations(Integer applicationId, List<ApplicationConfigurationLink> configurations) {
        if (configurations != null && !configurations.isEmpty()) {
            updateLinkedData(
                    applicationId,
                    this::findById,
                    app -> this.mapper.insertApplicationConfigurations(app.getId(), app.getLatestVersion(), configurations),
                    SecurityException::onApplicationAccessViolation
            );
        }
    }

    public List<Application> findByPackageIdAndVersion(String pkg, String version) {
        return getList(customerId -> this.mapper.findByPackageIdAndVersion(customerId, pkg, version));
    }

    public List<Application> findByPackageIdAndNewerVersion(String pkg, String version) {
        return getList(customerId -> this.mapper.findByPackageIdAndNewerVersion(customerId, pkg, version));
    }

    public List<Application> findByPackageId(String pkg) {
        return getList(customerId -> this.mapper.findByPackageId(customerId, pkg));
    }

    public List<Application> findByName(String name) {
        return getList(customerId -> this.mapper.findByName(customerId, name));
    }

    public Application findById(int id) {
        return this.mapper.findById(id);
    }

    /**
     * <p>Gets the application visible to the current user: one of the user's customer or a common one.</p>
     *
     * @throws SecurityException if the application belongs to another customer.
     */
    public Application getApplicationById(int id) {
        final Application application = this.mapper.findById(id);
        if (application == null) {
            return null;
        }
        final User user = SecurityContext.get().getCurrentUser().orElseThrow(SecurityException::onAnonymousAccess);
        return requireVisible(user, application);
    }

    public ApplicationVersion findApplicationVersionById(int id) {
        return this.mapper.findVersionById(id);
    }

    public ApplicationVersion findApplicationVersion(String pkg, String version) {
        return SecurityContext.get()
                .getCurrentUser()
                .map(u -> this.mapper.findApplicationVersion(u.getCustomerId(), pkg, version))
                .orElse(null);
    }

    public ApplicationVersion findApplicationVersionByCode(String pkg, int versionCode) {
        return SecurityContext.get()
                .getCurrentUser()
                .map(u -> this.mapper.findApplicationVersionByCode(u.getCustomerId(), pkg, versionCode))
                .orElse(null);
    }

    public List<Application> getAllAdminApplications() {
        if (SecurityContext.get().isSuperAdmin()) {
            return this.mapper.getAllAdminApplications();
        } else {
            throw SecurityException.onAdminDataAccessViolation("get all applications");
        }
    }

    public List<Application> getAllAdminApplicationsByValue(String value) {
        if (SecurityContext.get().isSuperAdmin()) {
            return getList(customerId -> this.mapper.getAllAdminApplicationsByValue("%" + value + "%"));
        } else {
            throw SecurityException.onAdminDataAccessViolation("get all applications");
        }
    }

    @Transactional
    public void turnApplicationIntoCommon_Transaction(Integer id, Map<File, File> filesToCopyCollector) {
        Application application = this.mapper.findById(id);
        if (application != null) {
            if (!application.isCommonApplication()) {
                final int currentUserCustomerId = SecurityContext.get().getCurrentUser().get().getCustomerId();
                final Customer newAppCustomer = customerDAO.findById(currentUserCustomerId);

                // Create new common application record
                // Notice: all applications belonging to a super-admin are considered as common (or shared)
                final Application newCommonApplication = new Application();
                newCommonApplication.setPkg(application.getPkg());
                newCommonApplication.setName(application.getName());
                newCommonApplication.setType(application.getType());
                newCommonApplication.setShowIcon(application.getShowIcon());
                newCommonApplication.setUseKiosk(application.getUseKiosk());
                newCommonApplication.setSystem(application.isSystem());
                newCommonApplication.setCustomerId(newAppCustomer.getId());
                newCommonApplication.setLatestVersion(null);

                this.mapper.insertApplication(newCommonApplication);
                final Integer newAppId = newCommonApplication.getId();

                // Find all applications among all customers which have the same package ID and build the list of
                // all possible version for target application
                final List<Application> candidateApplications = mapper.findAllByPackageId(application.getPkg());
                final List<Application> affectedApplications = new ArrayList<>();
                final Map<Integer, Customer> affectedCustomers = new HashMap<>();
                final List<ApplicationVersion> affectedAppVersions = new ArrayList<>();
                Map<String, ApplicationVersion> candidateApplicationVersions = new HashMap<>();
                candidateApplications.forEach(app -> {
                    final List<ApplicationVersion> applicationVersions = this.mapper.getApplicationVersions(app.getId());
                    applicationVersions.forEach(ver -> {
                        final String normalizedVersion = ApplicationUtil.normalizeVersion(ver.getVersion());
                        if (!candidateApplicationVersions.containsKey(normalizedVersion)) {
                            candidateApplicationVersions.put(normalizedVersion, ver);
                        } else {
                            log.debug("Will use following substitution for application versions when turning application {} to common: {} -> {}",
                                    application.getPkg(), ver, candidateApplicationVersions.get(normalizedVersion));
                        }

                        affectedAppVersions.add(ver);
                    });

                    affectedApplications.add(app);
                    affectedCustomers.put(app.getId(), customerDAO.findById(app.getCustomerId()));
                });

                // Re-create the collected application versions and link them to new application. At the same time
                // collect the files to copy to master-customer account
                final Map<String, Integer> versionIdMapping = new HashMap<>();
                candidateApplicationVersions.forEach((normalizedVersionText, appVersionObject) -> {
                    final String newUrl = translateAppVersionUrl(
                            appVersionObject,
                            affectedCustomers.get(appVersionObject.getApplicationId()),
                            newAppCustomer,
                            filesToCopyCollector
                    );

                    ApplicationVersion newAppVersion = new ApplicationVersion();
                    newAppVersion.setApplicationId(newAppId);
                    newAppVersion.setVersion(appVersionObject.getVersion());
                    newAppVersion.setUrl(newUrl);

                    this.mapper.insertApplicationVersion(newAppVersion);

                    versionIdMapping.put(normalizedVersionText, newAppVersion.getId());
                });

                // Replace the references to existing applications and application versions to new one
                affectedAppVersions.forEach(appVer -> {
                    final String normalizedVersionText = ApplicationUtil.normalizeVersion(appVer.getVersion());
                    final Integer newAppVersionId = versionIdMapping.get(normalizedVersionText);

                    mapper.changeConfigurationsApplication(appVer.getApplicationId(), appVer.getId(), newAppId, newAppVersionId);
                    mapper.changeConfigurationsMainApplication(appVer.getId(), newAppVersionId);
                    mapper.changeConfigurationsContentApplication(appVer.getId(), newAppVersionId);

                });

                // Remove migrated applications
                affectedApplications.forEach(app -> {
                    mapper.removeApplicationById(app.getId());
                });

                // Evaluate the most recent version for new common app
                this.mapper.recalculateLatestVersion(newCommonApplication.getId());
            }
        }
    }
    
    public void turnApplicationIntoCommon(Integer id) {
        if (SecurityContext.get().isSuperAdmin()) {
            final Map<File, File> filesToCopy = new HashMap<>();

            turnApplicationIntoCommon_Transaction(id, filesToCopy);

            // Move the files from affected versions
            filesToCopy.forEach((currentAppFile, newAppFile) -> {
                if (newAppFile.exists()) {
                    log.warn("Skip copying file: {} -> {} since the target file already exists",
                            currentAppFile.getAbsolutePath(), newAppFile.getAbsolutePath());
                } else if (!currentAppFile.exists()) {
                    log.warn("Skip copying file: {} -> {} since the source file does not exist",
                            currentAppFile.getAbsolutePath(), newAppFile.getAbsolutePath());
                } else if (!currentAppFile.isFile()) {
                    log.warn("Skip copying file: {} -> {} since the source file is not a regular file",
                            currentAppFile.getAbsolutePath(), newAppFile.getAbsolutePath());
                } else {
                    log.debug("Copying file: {} -> {}...", currentAppFile.getAbsolutePath(), newAppFile.getAbsolutePath());
                    try {
                        Path newAppFileDir = newAppFile.toPath().getParent();
                        newAppFileDir = Files.createDirectories(newAppFileDir);
                        if (!Files.exists(newAppFileDir)) {
                            log.error("Couldn't create a directory '{}' in files area for Master-customer account",
                                    newAppFileDir.toAbsolutePath());
                        } else {
                            Files.copy(currentAppFile.toPath(), newAppFile.toPath());
                            deleteAppFile(currentAppFile);
                        }
                    } catch (IOException e) {
                        log.error("Failed to copy file: {} -> {} due to unexpected error. The process continues.",
                                currentAppFile.getAbsolutePath(), newAppFile.getAbsolutePath());
                    }
                }
            });
        } else {
            throw SecurityException.onAdminDataAccessViolation("turn application into common");
        }
    }

    private void deleteAppFile(File appFile) {
        final boolean deleted = appFile.delete();
        if (deleted) {
            log.info("Deleted the file {} when turning application to common",
                    appFile.getAbsolutePath());
        } else {
            log.error("Failed to delete the file {} when turning application to common",
                    appFile.getAbsolutePath());
        }
    }

    /**
     * <p>Gets the list of versions for specified application.</p>
     *
     * @param id an ID of an application to get versions for.
     * @return a list of versions for requested application.
     */
    public List<ApplicationVersion> getApplicationVersions(Integer id) {
        return SecurityContext.get().getCurrentUser()
                .map(currentUser -> {
                    Application dbApplication = this.mapper.findById(id);
                    if (dbApplication != null) {
                        if (dbApplication.getCustomerId() == currentUser.getCustomerId() || dbApplication.isCommonApplication()) {
                            return this.mapper.getApplicationVersions(id);
                        }
                    }

                    throw SecurityException.onApplicationAccessViolation(id);
                })
                .orElseThrow(SecurityException::onAnonymousAccess);


    }

    /**
     * <p>Thrown when an attempt is made to delete the sole remaining version of an application.</p>
     */
    public static class LastApplicationVersionException extends IllegalArgumentException {
        public static final String ERROR_KEY = "error.application.version.last";

        public LastApplicationVersionException(Integer versionId) {
            super(ERROR_KEY);
        }
    }

    /**
     * <p>Removes the application version referenced by the specified ID.</p>
     *
     * @param id an ID of an application to delete.
     * @return an URL for the deleted application version.
     * @throws SecurityException if current user is not granted a permission to delete the specified application.
     */
    @Transactional
    public String removeApplicationVersionById(@NotNull Integer id) {
        return removeApplicationVersionByIdInternal(id, null);
    }

    /**
     * <p>Removes the application version referenced by the specified ID and records any following configurations moved
     * to the new latest version.</p>
     *
     * @param id an ID of an application version to delete.
     * @param autoUpdatedConfigurations receives the ids of any following configurations moved to the new latest version.
     * @return an URL for the deleted application version.
     * @throws SecurityException if current user is not granted a permission to delete the specified application.
     */
    @Transactional
    public String removeApplicationVersionById(@NotNull Integer id, Set<Integer> autoUpdatedConfigurations) {
        return removeApplicationVersionByIdInternal(id, autoUpdatedConfigurations);
    }

    private String removeApplicationVersionByIdInternal(@NotNull Integer id, Set<Integer> autoUpdatedConfigurations) {
        ApplicationVersion dbApplicationVersion = this.mapper.findVersionById(id);
        if (dbApplicationVersion != null) {
            if (dbApplicationVersion.isCommonApplication()) {
                if (!SecurityContext.get().isSuperAdmin()) {
                    throw SecurityException.onAdminDataAccessViolation("delete common application version");
                }
            }

            final Application dbApplication = getEditableApplication(dbApplicationVersion.getApplicationId());
            boolean used = this.mapper.isApplicationVersionUsedInConfigurations(id);
            if (used) {
                throw new ApplicationReferenceExistsException(id, "configurations");
            }

            List<ApplicationVersion> versions = this.mapper.getApplicationVersions(dbApplication.getId());
            if (versions == null || versions.size() <= 1) {
                throw new LastApplicationVersionException(id);
            }

            this.mapper.removeApplicationVersionById(id, dbApplication.getId());

            // Recalculate latest version for application if necessary
            if (dbApplication.getLatestVersion() != null && dbApplication.getLatestVersion().equals(id)) {
                this.mapper.recalculateLatestVersion(dbApplication.getId());
                final Application application = this.mapper.findById(dbApplication.getId());
                if (application.getLatestVersion() != null) {
                    final ApplicationVersion latestVersion = this.mapper.findVersionById(application.getLatestVersion());
                    if (latestVersion != null) {
                        Set<Integer> moved = doAutoUpdateToApplicationVersion(latestVersion);
                        if (autoUpdatedConfigurations != null) {
                            autoUpdatedConfigurations.addAll(moved);
                        }
                    }
                }
            }


            return dbApplicationVersion.getUrl();
        }

        return null;
    }

    /**
     * <p>Removes the application version referenced by the specified ID and deletes the associated APK-file from local
     * file system.</p>
     *
     * @param id an ID of an application to delete.
     * @return the ids of any following configurations moved to the new latest version.
     * @throws SecurityException if current user is not granted a permission to delete the specified application.
     */
    public Set<Integer> removeApplicationVersionByIdWithAPKFile(@NotNull Integer id) {
        final int customerId = SecurityContext.get().getCurrentUser().get().getCustomerId();
        final Customer customer = customerDAO.findById(customerId);
        final ApplicationVersion version = findApplicationVersionById(id);
        if (version == null) {
            log.warn("Failed to remove version id " + id + ": not found");
            return Collections.emptySet();
        }

        final String url = version.getUrl();
        final String urlArmeabi = version.getUrlArmeabi();
        final String urlArm64 = version.getUrlArm64();

        final Set<Integer> moved = new LinkedHashSet<>();
        this.removeApplicationVersionById(id, moved);

        removeVersionApk(customer, id, url);
        removeVersionApk(customer, id, urlArmeabi);
        removeVersionApk(customer, id, urlArm64);
        return moved;
    }

    /**
     * <p>Creates new application version record in DB.</p>
     *
     * @param applicationVersion an application version record to be created.
     * @throws DuplicateApplicationException if another application record with same package ID and version already
     *         exists either for current or master customer account.
     * @throws CommonAppAccessException if target application is common and current user is not a super-admin.
     */
    @Transactional
    public int insertApplicationVersion(ApplicationVersion applicationVersion) {
        return insertApplicationVersionInternal(applicationVersion, null);
    }

    /**
     * <p>Creates new application version record in DB and records any following configurations moved to it.</p>
     *
     * @param applicationVersion an application version record to be created.
     * @param autoUpdatedConfigurations receives the ids of any following configurations moved to the new version.
     * @return the created (or updated duplicate) version id.
     */
    @Transactional
    public int insertApplicationVersion(ApplicationVersion applicationVersion, Set<Integer> autoUpdatedConfigurations) {
        return insertApplicationVersionInternal(applicationVersion, autoUpdatedConfigurations);
    }

    private int insertApplicationVersionInternal(ApplicationVersion applicationVersion, Set<Integer> autoUpdatedConfigurations) {
        log.debug("Entering #insertApplicationVersion: application = {}", applicationVersion);
        if (applicationVersion == null || applicationVersion.getApplicationId() == null) {
            throw new ValidationException("error.params.invalid");
        }

        final Application existingApplication = findById(applicationVersion.getApplicationId());
        if (existingApplication == null) {
            throw new DAOException("The requested application does not exist: #" + applicationVersion.getApplicationId());
        }

        if (existingApplication.isCommonApplication()) {
            if (!SecurityContext.get().isSuperAdmin()) {
                throw new CommonAppAccessException(
                        existingApplication.getPkg(), SecurityContext.get().getCurrentCustomerId().get()
                );
            }
        }
        getEditableApplication(existingApplication.getId());

        // If an APK-file was set for new app then analyze it first, verify package match & field validity,
        // and only then move it into the served Files area.
        final AtomicReference<String> appPkg = new AtomicReference<>();

        final String filePath = applicationVersion.getFilePath();
        if (filePath != null && !filePath.trim().isEmpty()) {
            final int customerId = SecurityContext.get().getCurrentUser().get().getCustomerId();
            Customer customer = customerDAO.findById(customerId);
            if (!FileUtil.isUploadedTempFile(filePath, customer)) {
                throw new UnsafePathException("Not an upload of this customer");
            }

            final APKFileDetails apkFileDetails = this.apkFileAnalyzer.analyzeFile(filePath);
            appPkg.set(apkFileDetails.getPkg());

            // Check the version package id against application's package id - they must be the same
            if (appPkg.get() != null && !Objects.equals(existingApplication.getPkg(), appPkg.get())) {
                throw new ApplicationVersionPackageMismatchException(appPkg.get(), existingApplication.getPkg());
            }

            if (applicationVersion.getVersionCode() <= 0 && apkFileDetails.getVersionCode() > 0) {
                applicationVersion.setVersionCode(apkFileDetails.getVersionCode());
            }
            applicationVersion.setVersion(apkFileDetails.getVersion());
            if (applicationVersion.getVersion() == null || applicationVersion.getVersion().trim().isEmpty()) {
                applicationVersion.setVersion(String.valueOf(applicationVersion.getVersionCode()));
            }
            applicationVersion.setRequestedPermissions(encodeRequestedPermissions(apkFileDetails.getRequestedPermissions()));

            validateApplicationVersion(applicationVersion);

            File movedFile;
            try {
                movedFile = FileUtil.moveFile(customer, filesDirectory, null, filePath);
            } catch (FileExistsException e) {
                FileUtil.deleteFile(customer, filesDirectory, FileUtil.getNameFromTmpPath(filePath));
                movedFile = FileUtil.moveFile(customer, filesDirectory, null, filePath);
            }
            if (movedFile != null) {
                // If URL is not specified explicitly for new app then set the application URL to reference to that
                // file
                if (applicationVersion.getUrl() == null || applicationVersion.getUrl().trim().isEmpty()) {
                    String url = FileUtil.createFileUrl(this.baseUrl, customer.getFilesDir(), movedFile.getName());
                    // Here we check applicationVersion.getArch() because the admin may wish to override
                    // the automatic selection
                    if (StringUtil.isEmpty(applicationVersion.getArch())) {
                        applicationVersion.setSplit(false);
                        applicationVersion.setUrl(url);
                    } else if (applicationVersion.getArch().equals(Application.ARCH_ARMEABI)) {
                        applicationVersion.setSplit(true);
                        applicationVersion.setUrlArmeabi(url);
                    } else if (applicationVersion.getArch().equals(Application.ARCH_ARM64)) {
                        applicationVersion.setSplit(true);
                        applicationVersion.setUrlArm64(url);
                    }
                }
            } else {
                log.error("Could not move the uploaded .apk-file {}", filePath);
                throw new DAOException("Could not move the uploaded .apk-file");
            }
        } else {
            validateApplicationVersion(applicationVersion);
        }

        if (applicationVersion.getSha256() != null) {
            applicationVersion.setApkHash(InstallIntegrity.toApkHash(applicationVersion.getSha256()));
        }

//        guardDowngradeAppVersion(existingApplication, applicationVersion);

        // The user may wish to add the same application and version when he moves
        // the application from h-mdm.com to his own server
        int duplicateVersionId = getDuplicateAppVersion(existingApplication, applicationVersion);
        if (duplicateVersionId > 0) {
            applicationVersion.setId(duplicateVersionId);
            ApplicationVersion existingVersion = this.mapper.findVersionById(duplicateVersionId);
            // If a user added APK for another architecture, keep previous architecture
            if (applicationVersion.isSplit() && existingVersion != null) {
                if (StringUtil.isEmpty(applicationVersion.getUrlArmeabi())) {
                    applicationVersion.setUrlArmeabi(existingVersion.getUrlArmeabi());
                }
                if (StringUtil.isEmpty(applicationVersion.getUrlArm64())) {
                    applicationVersion.setUrlArm64(existingVersion.getUrlArm64());
                }
            }
            if (!applicationVersion.isPartsSet() && existingVersion != null) {
                applicationVersion.setParts(existingVersion.getParts());
            }
            if (applicationVersion.getSha256() == null && existingVersion != null) {
                String existingUrl = existingVersion.getUrl();
                if (existingUrl != null && existingUrl.trim().isEmpty()) {
                    existingUrl = null;
                }
                String newUrl = applicationVersion.getUrl();
                boolean urlChanged = !Objects.equals(existingUrl, newUrl);
                boolean isTrustedUrl = newUrl != null && !apkTrustedUrl.equals("")
                        && newUrl.startsWith(apkTrustedUrl);
                if (urlChanged && !isTrustedUrl) {
                    applicationVersion.setApkHash(null);
                } else if (applicationVersion.getApkHash() == null) {
                    applicationVersion.setApkHash(existingVersion.getApkHash());
                }
            }
            this.mapper.updateApplicationVersion(applicationVersion);
        } else {
            this.mapper.insertApplicationVersion(applicationVersion);
            this.mapper.recalculateLatestVersion(existingApplication.getId());
        }

        // Auto update the configurations if the created application version becomes the latest version for application
        final Application refreshedExistingApplication = findById(applicationVersion.getApplicationId());
        final Integer latestVersionId = refreshedExistingApplication.getLatestVersion();
        if (latestVersionId != null && latestVersionId.equals(applicationVersion.getId())) {
            Set<Integer> moved = doAutoUpdateToApplicationVersion(applicationVersion);
            if (autoUpdatedConfigurations != null) {
                autoUpdatedConfigurations.addAll(moved);
            }
        }

        return applicationVersion.getId();
    }

    /**
     * Adds cached manifest inventory to configuration-app rows. Older library versions did not store it at upload
     * time, so when their APK is hosted locally we inspect it once here and retain the result for future editor loads.
     * Remote URLs and system apps deliberately remain null: the server must never fetch arbitrary APK URLs.
     */
    public List<Application> populateRequestedPermissions(List<Application> applications) {
        for (Application application : applications) {
            if (application.getRequestedPermissions() != null || application.getUsedVersionId() == null) {
                continue;
            }
            File apk = hostedFiles.localFile(application.getUrl());
            if (apk == null) {
                continue;
            }
            try {
                String permissions = encodeRequestedPermissions(apkFileAnalyzer.analyzeFile(apk.getAbsolutePath()).getRequestedPermissions());
                application.setRequestedPermissions(permissions);
                mapper.saveRequestedPermissions(application.getUsedVersionId(), permissions);
            } catch (RuntimeException e) {
                // Inventory helps the editor but must never make a configuration unreadable because a legacy file
                // cannot be parsed. A later upload can replace it with known metadata.
                log.warn("Could not inspect requested permissions for application version #{}", application.getUsedVersionId(), e);
            }
        }
        return applications;
    }

    private static String encodeRequestedPermissions(List<String> permissions) {
        if (permissions == null) {
            return "";
        }
        return permissions.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(permission -> permission.startsWith("android.permission."))
                .distinct()
                .sorted()
                .collect(Collectors.joining(","));
    }

    private String translateAppVersionUrl(ApplicationVersion appVersion,
                                          Customer appCustomer,
                                          Customer newAppCustomer,
                                          Map<File, File> fileToCopyCollector) {
        // Update application URL and link it to new customer and copy application file to master
        // customer
        final String currentApplicationUrl = appVersion.getUrl();
        if (currentApplicationUrl != null) {
            // Here customer.getFilesDir() is not supposed to be empty because
            // this method works in a multi-tenant mode only
            final String currentCustomerFileDirUrlPart = "/" + appCustomer.getFilesDir() + "/";
            int pos = currentApplicationUrl.indexOf(currentCustomerFileDirUrlPart);
            if (pos >= 0) {

                final String relativeFilePath = currentApplicationUrl.substring(pos + 1);
                final File newCustomerFilesBaseDir = new File(this.filesDirectory, newAppCustomer.getFilesDir());

                final File currentAppFile = new File(this.filesDirectory, relativeFilePath);
                final File newAppFile = new File(newCustomerFilesBaseDir, relativeFilePath);

                fileToCopyCollector.put(currentAppFile, newAppFile);

                return this.baseUrl + "/files/" + newAppCustomer.getFilesDir() + "/" + relativeFilePath;
            } else {
                log.warn("Invalid application URL does not contain the base directory for customer files: {}" ,
                        currentApplicationUrl);
            }
        }

        return null;
    }

    /**
     * <p>Updates the configurations which have the AUTO-UPDATE flag set to true to refer to newly added application
     * version.</p>
     * <p>Returns the ids of the configurations that actually changed so the caller can wake their devices after the
     * transaction commits.</p>
     *
     * @param newApplicationVersion a new application version to update the configuration references to.
     * @return the ids of the configurations whose app links, main app or content app moved.
     */
    private Set<Integer> doAutoUpdateToApplicationVersion(ApplicationVersion newApplicationVersion) {
        // The configurations, in id order, before their links: as a configuration save and a link edit take them.
        this.mapper.lockConfigurationsUsingApplication(newApplicationVersion.getApplicationId());
        List<Integer> appIds = this.mapper.autoUpdateConfigurationsApplication(
                newApplicationVersion.getApplicationId(), newApplicationVersion.getId()
        );
        List<Integer> mainIds = this.mapper.autoUpdateConfigurationsMainApplication(
                newApplicationVersion.getApplicationId(), newApplicationVersion.getId()
        );
        List<Integer> contentIds = this.mapper.autoUpdateConfigurationsContentApplication(
                newApplicationVersion.getApplicationId(), newApplicationVersion.getId()
        );

        Set<Integer> moved = new LinkedHashSet<>();
        if (appIds != null) moved.addAll(appIds);
        if (mainIds != null) moved.addAll(mainIds);
        if (contentIds != null) moved.addAll(contentIds);

        log.debug("Auto-updated {} application links, {} main apps, {} content apps ({} configurations)",
                appIds == null ? 0 : appIds.size(),
                mainIds == null ? 0 : mainIds.size(),
                contentIds == null ? 0 : contentIds.size(),
                moved.size());
        return moved;
    }

    /**
     * <p>Gets the lookup list of applications matching the package ID with specified filter.</p>
     *
     * @param filter a filter to be used for filtering the records.
     * @param resultsCount a maximum number of items to be included to list.
     * @return a response with list of applications matching the specified filter.
     */
    public List<LookupItem> getApplicationPkgLookup(String filter, int resultsCount) {
        String searchFilter = '%' + filter.trim() + '%';
        return SecurityContext.get().getCurrentUser()
                .map(u -> this.mapper.findMatchingApplicationPackages(u.getCustomerId(), searchFilter, resultsCount))
                .orElse(new ArrayList<>());
    }

    /**
     * <p>Locates the applications other than specified one which have the same package ID.</p>
     *
     * @param application an application to be validated.
     * @return a list of existing applications with same package ID as set for validated one.
     */
    public List<Application> getApplicationsForPackageID(Application application) {
        if (application.getPkg() != null) {
            final List<Application> dbApps = findByPackageId(application.getPkg())
                    .stream()
                    .filter(dbApp -> !dbApp.getId().equals(application.getId()))
                    .collect(Collectors.toList());
            return dbApps;
        }

        return new ArrayList<>();
    }

    /**
     * <p>Locates the applications other than specified one which have the same name.</p>
     *
     * @param application an application to be validated.
     * @return a list of existing applications with same name as set for validated one.
     */
    public List<Application> getApplicationsForName(Application application) {
        if (application.getName() != null) {
            final List<Application> dbApps = findByName(application.getName())
                    .stream()
                    .filter(dbApp -> !dbApp.getId().equals(application.getId()))
                    .collect(Collectors.toList());
            return dbApps;
        }

        return new ArrayList<>();
    }

    public boolean isFileUsed(Customer customer, String fileDirPath, String fileName) {
        final String appFileUrl;
        if (fileDirPath == null || fileDirPath.trim().isEmpty()) {
            appFileUrl = FileUtil.createFileUrl(this.baseUrl, customer.getFilesDir(), fileName);
        } else {
            appFileUrl = FileUtil.createFileUrl(this.baseUrl, customer.getFilesDir(), fileDirPath.replace('\\', '/') + fileName);
        }

        final boolean used = this.mapper.countAllApplicationsByUrl(customer.getId(), appFileUrl) > 0;

        return used;
    }

    public List<String> getUsingApps(Customer customer, String fileDirPath, String fileName) {
        final String appFileUrl;
        if (fileDirPath == null || fileDirPath.trim().isEmpty()) {
            appFileUrl = FileUtil.createFileUrl(this.baseUrl, customer.getFilesDir(), fileName);
        } else {
            appFileUrl = FileUtil.createFileUrl(this.baseUrl, customer.getFilesDir(), fileDirPath.replace('\\', '/') + fileName);
        }

        return this.mapper.getUsingApps(customer.getId(), appFileUrl);
    }

    public boolean isMainApp(String url) {
        List<Long> mainApps = mapper.getMainAppWithUrl(url);
        return mainApps.size() > 0;
    }
}
