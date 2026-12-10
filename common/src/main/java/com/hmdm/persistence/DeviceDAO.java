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

import java.util.*;
import java.util.stream.Collectors;

import com.google.inject.Injector;
import com.google.inject.Key;
import com.google.inject.Singleton;
import com.google.inject.name.Named;
import com.hmdm.event.DeviceInfoUpdatedEvent;
import com.hmdm.event.EventService;
import com.hmdm.persistence.domain.*;
import com.hmdm.rest.json.*;
import com.hmdm.service.DeviceApplicationsStatus;
import com.hmdm.service.DeviceConfigFilesStatus;
import org.mybatis.guice.transactional.Transactional;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;

@Singleton
public class DeviceDAO extends AbstractDAO<Device> {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(DeviceDAO.class);

    private final DeviceMapper mapper;
    private final ApplicationSettingDAO applicationSettingDAO;

    private final Set<DeviceListHook> deviceListHooks;
    private final EventService eventService;
    private final int fastSearchChars;
    private final CustomerDAO customerDAO;
    private final boolean sharedInstallation;

    @Inject
    public DeviceDAO(DeviceMapper mapper, ApplicationSettingDAO applicationSettingDAO, Injector injector,
                     EventService eventService, @Named("device.fast.search.chars") int fastSearchChars,
                     CustomerDAO customerDAO, @Named("usage.scenario") String usageScenario) {
        this.mapper = mapper;
        this.applicationSettingDAO = applicationSettingDAO;
        this.eventService = eventService;
        this.fastSearchChars = fastSearchChars;
        this.customerDAO = customerDAO;
        this.sharedInstallation = "shared".equalsIgnoreCase(usageScenario);

        // TODO : Such a logic needs to be extracted into some utility service
        Set<DeviceListHook> hooks = new HashSet<>();
        for (Key<?> key : injector.getAllBindings().keySet()) {
            if (DeviceListHook.class.isAssignableFrom(key.getTypeLiteral().getRawType())) {
                DeviceListHook hook = (DeviceListHook) injector.getInstance(key);
                hooks.add(hook);
            }
        }

        this.deviceListHooks = hooks;
    }

    /** Compatibility constructor for focused tests and extensions that construct this DAO directly. */
    public DeviceDAO(DeviceMapper mapper, ApplicationSettingDAO applicationSettingDAO, Injector injector,
                     EventService eventService, int fastSearchChars) {
        this(mapper, applicationSettingDAO, injector, eventService, fastSearchChars, null, "private");
    }

    // UNSECURE, for sending stats (by superadmin in multi-tenant setup) only
    public long getTotalDevicesCount() {
        return this.mapper.countTotalDevices();

/*        User user = SecurityContext.get()
                .getCurrentUser().get();
        if (user == null) {
            return 0;
        }
        Long count = this.mapper.countAllDevicesForCustomer(user.getCustomerId());
        if (count == null) {
            return 0;
        }
        return count.intValue(); */
    }

    // UNSECURE, for sending stats (by superadmin in multi-tenant setup) only
    public long getOnlineDevicesCount() {
        return this.mapper.countOnlineDevices();
    }

    public long getTotalDevicesCount(User user,
                                     DeviceConfigFilesStatus fileStatus,
                                     DeviceApplicationsStatus appStatus,
                                     Long minEnrollTime,
                                     Long maxEnrollTime,
                                     Long minOnlineTime,
                                     Long maxOnlineTime) {
        if (user == null) {
            return 0;
        }
        DeviceSummaryRequest filter = new DeviceSummaryRequest(
                user.getId(),
                user.getCustomerId(),
                fileStatus,
                appStatus,
                minEnrollTime,
                maxEnrollTime,
                minOnlineTime,
                maxOnlineTime,
                null
        );
        Long count = this.mapper.countAllDevicesForSummary(filter);
        if (count == null) {
            return 0;
        }
        return count.intValue();
    }

    public List<Device> getAllDevices() {
        DeviceSearchRequest request = new DeviceSearchRequest();
        List<Device> devices = getListWithCurrentUser(currentUser -> {
            request.setCustomerId(currentUser.getCustomerId());
            request.setUserId(currentUser.getId());
            request.setCrossCustomer(mayReviewAllSharedDevices(currentUser));
            request.setPageSize(1000000);
            return this.mapper.getAllDevices(request);
        });
        return devices;
    }

    public PaginatedData<Device> getAllDevices(DeviceSearchRequest request) {
        List<Device> devices = getListWithCurrentUser(currentUser -> {
            request.setCustomerId(currentUser.getCustomerId());
            request.setUserId(currentUser.getId());
            request.setCrossCustomer(mayReviewAllSharedDevices(currentUser));
            return this.mapper.getAllDevices(request);
        });

        if (!this.deviceListHooks.isEmpty()) {
            for (DeviceListHook hook : this.deviceListHooks) {
                devices = hook.handle(devices);
            }
        }

        Long totalItemsCount = this.mapper.countAllDevices(request);
        return new PaginatedData<>(devices, totalItemsCount);
    }

    /** Trusted-family support may review all tenant devices; service-provider remains tenant-isolated. */
    private boolean mayReviewAllSharedDevices(User currentUser) {
        return sharedInstallation && customerDAO != null && currentUser.isSuperAdmin()
                && customerDAO.sharedOperatingProfile() == SharedOperatingProfile.TRUSTED_FAMILY;
    }

    public List<Device> getDeviceIdsByConfigurationId(int configurationId) {
        return getList(customerId -> this.mapper.getDeviceIdsByConfigurationId(customerId, configurationId));
    }

    /** Whether the MDMesh agent enrolled the device (it has a check-in secret), whoever asks. */
    public boolean isAgentDevice(int deviceId) {
        return this.mapper.isAgentDevice(deviceId);
    }

    public List<ApplicationSetting> getDeviceApplicationSettings(int deviceId) {
        final Device dbDevice = requireAccessible(
                getSingleRecord(() -> this.mapper.getDeviceById(deviceId), SecurityException::onDeviceAccessViolation));
        if (dbDevice != null) {
            final List<ApplicationSetting> deviceAppSettings
                    = this.applicationSettingDAO.getApplicationSettingsByDeviceId(dbDevice.getId());
            return deviceAppSettings;
        } else {
            return new ArrayList<>();
        }
    }

    /**
     * Deletes the device, with its agent history (by cascade). The row is locked before the access check, so a change
     * that also locks the device (an edit, a bulk configuration or group change) can't slip in between. Changes to the
     * user or to a whole group don't lock devices and aren't waited for. A device already gone is a no-op.
     *
     * @throws SecurityException the user may not reach the device
     */
    @Transactional
    public void removeDeviceById(Integer id) {
        this.mapper.lockDevices(new Integer[]{id});
        updateById(
                id,
                this::getAccessibleDeviceForUpdate,
                device -> this.mapper.removeDevice(device.getId()),
                SecurityException::onDeviceAccessViolation
        );
    }

    /**
     * Deletes devices in bulk. First, in one short transaction, every device is locked and checked: if the user may
     * not reach one, nothing is deleted. Then each device is deleted in its own short transaction, in id order, so
     * the batch holds no lock for longer than one device's delete (its check-ins wait only for that) and two
     * overlapping batches take locks in the same order. A device already gone counts as deleted. A delete that fails
     * (the database, or the device moved out of the user's reach after the check) is reported, the others still go:
     * this is not all-or-nothing once the check has passed.
     *
     * @return what was deleted and what wasn't
     * @throws SecurityException the user may not reach one of the devices (nothing deleted)
     */
    public BulkDeleteResult removeDevicesByIds(Collection<Integer> ids) {
        Integer[] ordered = orderedIds(ids);
        requireAllAccessibleForUpdate(ordered);
        BulkDeleteResult result = new BulkDeleteResult();
        for (Integer id : ordered) {
            try {
                removeDeviceById(id); // its own transaction (Guice intercepts the call)
                result.deleted.add(id);
            } catch (SecurityException e) {
                log.warn("Bulk delete: device {} not deleted: {}", id, e.getMessage());
                result.notDeleted.add(id);
            } catch (RuntimeException e) {
                log.error("Bulk delete: device {} not deleted", id, e);
                result.notDeleted.add(id);
            }
        }
        return result;
    }

    /**
     * Locks the devices in id order and checks the user may reach each one that exists, in one transaction of two
     * queries whatever the number of devices.
     *
     * @throws SecurityException the user may not reach one of them
     */
    @Transactional
    public void requireAllAccessibleForUpdate(Integer[] orderedIds) {
        lockAccessible(orderedIds);
    }

    /**
     * Moves the devices to the configuration, all of them or none, in one transaction of a few queries whatever the
     * number of devices (rows locked in id order, so overlapping bulk changes can't deadlock). Devices already gone
     * are skipped.
     *
     * @return the devices moved, as they were before (to notify and wake them once this has committed)
     * @throws SecurityException the user may not reach one of the devices, or use the configuration (none changed)
     */
    @Transactional
    public List<Device> updateDevicesConfiguration(Collection<Integer> ids, Integer configurationId) {
        List<Device> before = lockAccessible(orderedIds(ids));
        if (before.stream().map(Device::getCustomerId).distinct()
                .anyMatch(owner -> !isConfigurationUsableByUser(configurationId, owner))) {
            throw SecurityException.onConfigurationAccessViolation(configurationId);
        }
        if (before.isEmpty()) {
            return before;
        }
        Set<Integer> moved = new HashSet<>(this.mapper.updateDevicesConfiguration(
                before.stream().map(Device::getId).toArray(Integer[]::new), configurationId));
        return before.stream().filter(d -> moved.contains(d.getId())).collect(Collectors.toList());
    }

    /**
     * Adds the devices to the groups ({@code add}), or removes them from the groups, all of them or none. Devices
     * already gone are skipped. Each changed device's {@link DeviceInfoUpdatedEvent} fires once the change has
     * committed.
     *
     * @throws SecurityException the user may not reach one of the devices, or use one of the groups (none changed):
     *                           a group of the user's customer, for a user limited to some groups one of those
     */
    public void updateDevicesGroups(Collection<Integer> ids, List<LookupItem> groups, boolean add) {
        for (Integer id : applyDevicesGroups(orderedIds(ids), groups, add)) {
            this.eventService.fireEvent(new DeviceInfoUpdatedEvent(id));
        }
    }

    /** {@link #updateDevicesGroups} in one transaction of a few queries. @return the devices it covered */
    @Transactional
    public List<Integer> applyDevicesGroups(Integer[] orderedIds, List<LookupItem> groups, boolean add) {
        List<Integer> devices = lockAccessible(orderedIds).stream().map(Device::getId).collect(Collectors.toList());
        List<Integer> named = groups == null ? Collections.emptyList()
                : groups.stream().map(LookupItem::getId).collect(Collectors.toList());
        // Every group named, to add or to remove, must be one the user may use, as a configuration must be: else
        // nothing changes.
        requireUsableGroupIds(named);
        if (named.isEmpty() || devices.isEmpty()) {
            return devices;
        }
        User user = SecurityContext.get().getCurrentUser().get(); // requireUsableGroupIds refuses without one
        Integer[] groupIds = named.stream().distinct().toArray(Integer[]::new);
        Integer[] deviceIds = devices.toArray(new Integer[0]);
        if (add) {
            this.mapper.addDevicesToGroups(user.getId(), user.getCustomerId(), deviceIds, groupIds);
        } else {
            this.mapper.removeDevicesFromGroups(user.getId(), user.getCustomerId(), deviceIds, groupIds);
        }
        return devices;
    }

    /** Distinct, non-null, ascending: the order every bulk change locks devices in. */
    private static Integer[] orderedIds(Collection<Integer> ids) {
        return ids == null ? new Integer[0]
                : ids.stream().filter(Objects::nonNull).distinct().sorted().toArray(Integer[]::new);
    }

    /**
     * Locks the devices that exist among {@code orderedIds} (in id order; within the caller's transaction) and checks
     * the user may reach every one, with one query each.
     *
     * @return the locked devices (id, number, customer, configuration), in id order
     * @throws SecurityException the user may not reach one of them
     */
    private List<Device> lockAccessible(Integer[] orderedIds) {
        if (orderedIds.length == 0) {
            return new ArrayList<>();
        }
        List<Device> locked = this.mapper.lockDevicesForUpdate(orderedIds);
        if (locked.isEmpty()) {
            return locked;
        }
        User user = SecurityContext.get().getCurrentUser().orElse(null);
        boolean crossCustomer = user != null && user.isSuperAdmin() && locked.stream()
                .allMatch(device -> SecurityContext.get().canAccessCustomer(device.getCustomerId()));
        List<Integer> refused = user == null
                ? locked.stream().map(Device::getId).collect(Collectors.toList())
                : this.mapper.inaccessibleDevices(locked.stream().map(Device::getId).toArray(Integer[]::new),
                        user.getId(), user.getCustomerId(), user.isSuperAdmin(), crossCustomer);
        if (!refused.isEmpty()) {
            Integer first = refused.get(0);
            throw SecurityException.onDeviceAccessViolation(
                    locked.stream().filter(d -> first.equals(d.getId())).findFirst().orElse(locked.get(0)));
        }
        return locked;
    }

    /** The outcome of {@link #removeDevicesByIds}: the ids deleted (or already gone) and the ids not deleted. */
    public static final class BulkDeleteResult {
        public final List<Integer> deleted = new ArrayList<>();
        public final List<Integer> notDeleted = new ArrayList<>();
    }

    public Device getDeviceByNumber(String number) {
        return getSingleRecord(() -> this.mapper.getDeviceByNumber(number), SecurityException::onDeviceAccessViolation);
    }

    public Device getDeviceByNumberIgnoreCase(String number) {
        return getSingleRecord(() -> this.mapper.getDeviceByNumberIgnoreCase(number), SecurityException::onDeviceAccessViolation);
    }

    /**
     * Inserts a device the console adds, within the customer's device limit ({@code deviceLimit} as the console
     * applies it: 0 none, negative blocks), counted under the per-customer lock all device-adding paths share
     * ({@link CustomerDeviceLimit}), in one transaction with the insert.
     *
     * @return false when the limit leaves no room (nothing inserted)
     */
    @Transactional
    public boolean insertDeviceWithinLimit(Device device, int deviceLimit) {
        int customerId = ownerOfNewDevice(device);
        int limit = sharedInstallation ? customerDAO.findById(customerId).getDeviceLimit() : deviceLimit;
        if (!CustomerDeviceLimit.roomForOne(limit, () -> this.mapper.lockCustomerDevices(customerId), () -> {
            Long n = this.mapper.countAllDevicesForCustomer(customerId);
            return n == null ? 0L : n;
        })) {
            return false;
        }
        insertDevice(device);
        return true;
    }

    @Transactional
    public void insertDevice(Device device) {
        if (sharedInstallation && SecurityContext.get().isSuperAdmin()) {
            device.setCustomerId(ownerOfNewDevice(device));
            if (device.getGroups() != null && !device.getGroups().isEmpty()) {
                throw SecurityException.onDeviceAccessViolation(device);
            }
            writeNewDevice(device);
        } else {
            if (sharedInstallation) ownerOfNewDevice(device);
            insertRecord(device, d -> {
                requireUsableConfiguration(d.getConfigurationId(), null, d.getCustomerId());
                if (!SecurityContext.get().isResourceDeletionAllowed() && d.getGroups() != null && !d.getGroups().isEmpty()) {
                    throw SecurityException.onDeviceAccessViolation(d);
                }
                requireUsableGroups(d.getGroups(), null);
                writeNewDevice(d);
            });
        }
    }

    private int ownerOfNewDevice(Device device) {
        SecurityContext context = SecurityContext.get();
        int owner = context.getCurrentCustomerId().orElse(device.getCustomerId());
        if (!sharedInstallation) return owner;
        Integer configurationOwner = device.getConfigurationId() == null ? null
                : mapper.findConfigurationOwner(device.getConfigurationId());
        if (configurationOwner == null || (context.isSuperAdmin()
                ? !customerDAO.canManageCustomerAsTrustedOperator(configurationOwner)
                : configurationOwner != owner || !customerDAO.isServiceCustomerActive(owner))) {
            throw SecurityException.onDeviceAccessViolation(device);
        }
        return configurationOwner;
    }

    private void writeNewDevice(Device device) {
        device.updateFastSearch(fastSearchChars);
        this.mapper.insertDevice(device);
        if (device.getGroups() != null && !device.getGroups().isEmpty()) {
            this.mapper.insertDeviceGroups(
                    device.getId(), device.getGroups().stream().map(LookupItem::getId).collect(Collectors.toList()));
        }
        this.eventService.fireEvent(new DeviceInfoUpdatedEvent(device.getId()));
    }

    /**
     * <p>Updates the device data in persistent data store. The reference to related customer account and last update
     * time of the device are not affected by this method.</p>
     *
     * <p>Its {@link DeviceInfoUpdatedEvent} fires once the update has committed (listeners run asynchronously and
     * read the device), so they never see it before, or act on one that is rolled back. Called within another
     * transaction, the event fires when this method returns, before that one commits.</p>
     *
     * @param device a device to be updated.
     * @throws SecurityException if current user is not authorized to update this device.
     */
    public void updateDevice(Device device) {
        if (applyDeviceUpdate(device)) {
            this.eventService.fireEvent(new DeviceInfoUpdatedEvent(device.getId()));
        }
    }

    /** {@link #updateDevice} in one transaction, without its event. @return false when the device doesn't exist */
    @Transactional
    public boolean applyDeviceUpdate(Device device) {
        boolean[] updated = {false};
        // Locked before it is read, as a delete or a bulk change locks it: the groups and configuration checked
        // against are the ones this update replaces.
        if (device.getId() != null) {
            this.mapper.lockDevices(new Integer[]{device.getId()});
        }
        updateById(device.getId(), this::getAccessibleDeviceForUpdate, dbDevice -> {
            // An agent signs in with its device number, which it never learns anew: renamed, it could not check in
            // again. Read under the row's lock, so the number checked is the one this update replaces. Any other
            // device is renamed, and its history (keyed by number) follows by the foreign keys' ON UPDATE CASCADE.
            String agentNumber = this.mapper.lockAgentDeviceNumber(dbDevice.getId());
            if (agentNumber != null && !agentNumber.equals(device.getNumber())) {
                throw new AgentDeviceRenameException(agentNumber);
            }
            requireUsableConfiguration(device.getConfigurationId(), dbDevice.getConfigurationId(), dbDevice.getCustomerId());
            boolean mayManageGroups = SecurityContext.get().isResourceDeletionAllowed();
            if (mayManageGroups) requireUsableGroups(device.getGroups(), dbDevice.getGroups());
            device.setCustomerId(dbDevice.getCustomerId());
            device.updateFastSearch(fastSearchChars);

            final Integer currentUserId = SecurityContext.get().getCurrentUser().get().getId();
            this.mapper.updateDevice(device);
            if (mayManageGroups) {
                this.mapper.removeDeviceGroupsByDeviceId(currentUserId, device.getCustomerId(), device.getId());
                if (device.getGroups() != null && !device.getGroups().isEmpty()) {
                    this.mapper.insertDeviceGroups(
                            device.getId(), device.getGroups().stream().map(LookupItem::getId).collect(Collectors.toList())
                    );
                }
            }
            updated[0] = true;
        }, SecurityException::onDeviceAccessViolation);
        return updated[0];
    }

    public Device getDeviceById(Integer deviceId) {
        return getSingleRecord(() -> this.mapper.getDeviceById(deviceId), SecurityException::onDeviceAccessViolation);
    }

    /**
     * <p>Checks if the current user may see and manage the device: it belongs to the user's customer and, for a user
     * limited to some device groups, to one of those groups. Same rule as the device list.</p>
     *
     * @param device a device, as found by any lookup (may be <code>null</code>).
     * @return <code>true</code> if the device is accessible to the current user.
     */
    public boolean isAccessibleToUser(Device device) {
        if (device == null || device.getId() == null) {
            return false;
        }
        return SecurityContext.get().getCurrentUser()
                .filter(u -> SecurityContext.get().canAccessCustomer(device.getCustomerId()))
                .map(u -> u.isSuperAdmin()
                        || this.mapper.isDeviceAccessibleToUser(device.getId(), u.getId(), u.getCustomerId()))
                .orElse(false);
    }

    /**
     * <p>Gets the device with the given number if the current user may access it (see
     * {@link #isAccessibleToUser(Device)}); <code>null</code> when it does not exist or is not accessible.</p>
     */
    public Device getAccessibleDeviceByNumber(String number) {
        final Device device = this.mapper.getDeviceByNumber(number);
        return isAccessibleToUser(device) ? device : null;
    }

    /**
     * <p>Checks that every existing device among the given IDs is accessible to the current user, so that a bulk
     * action can be refused as a whole before anything is changed. Unknown IDs are ignored.</p>
     */
    public boolean areAccessibleToUser(Collection<Integer> deviceIds) {
        if (deviceIds == null) {
            return true;
        }
        for (Integer id : deviceIds) {
            final Device device = id == null ? null : this.mapper.getDeviceById(id);
            if (device != null && !isAccessibleToUser(device)) {
                return false;
            }
        }
        return true;
    }

    /**
     * <p>Checks whether the configuration belongs to the device owner and the current user may use it.</p>
     */
    public boolean isConfigurationUsableByUser(Integer configurationId, int deviceOwner) {
        if (configurationId == null) {
            return true;
        }
        SecurityContext context = SecurityContext.get();
        return context.getCurrentUser()
                .map(u -> context.canAccessCustomer(deviceOwner)
                        && this.mapper.isCustomerConfiguration(configurationId, deviceOwner)
                        && u.mayUseConfiguration(configurationId))
                .orElse(false);
    }

    /** A device may be moved only into a configuration usable by the current user; keeping its current one is fine. */
    private void requireUsableConfiguration(Integer configurationId, Integer currentConfigurationId, int deviceOwner) {
        if (configurationId == null || configurationId.equals(currentConfigurationId)) {
            return;
        }
        if (!isConfigurationUsableByUser(configurationId, deviceOwner)) {
            throw SecurityException.onConfigurationAccessViolation(configurationId);
        }
    }

    /**
     * Whether the current user may put devices in all these groups, or take them out of them ({@link
     * DeviceMapper#USABLE_GROUPS}): groups of the user's own customer and, for a user limited to some device groups,
     * only those. None at all is fine; a null id is not.
     */
    public boolean areGroupsUsableByUser(Collection<Integer> groupIds) {
        return unusableGroups(groupIds).isEmpty();
    }

    /**
     * A device may be put only in groups usable by the current user ({@link #areGroupsUsableByUser}), all or none of
     * them; a group it is already in may stay, as the console sends the device's groups back as they were.
     */
    private void requireUsableGroups(List<LookupItem> groups, List<LookupItem> currentGroups) {
        if (groups == null || groups.isEmpty()) {
            return;
        }
        final Set<Integer> current = currentGroups == null ? Collections.emptySet()
                : currentGroups.stream().map(LookupItem::getId).collect(Collectors.toSet());
        requireUsableGroupIds(groups.stream().map(LookupItem::getId).filter(id -> !current.contains(id))
                .collect(Collectors.toList()));
    }

    /** @throws SecurityException one of the groups is not {@link #areGroupsUsableByUser usable} (named in it) */
    private void requireUsableGroupIds(Collection<Integer> groupIds) {
        List<Integer> unusable = unusableGroups(groupIds);
        if (!unusable.isEmpty()) {
            throw SecurityException.onCustomerDataAccessViolation(unusable.get(0), "group");
        }
    }

    /** Those of the groups the current user may not use, in id order (a null id as 0); empty when all are usable. */
    private List<Integer> unusableGroups(Collection<Integer> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return Collections.emptyList();
        }
        if (groupIds.stream().anyMatch(Objects::isNull)) {
            return Collections.singletonList(0);
        }
        final Integer[] distinct = groupIds.stream().distinct().sorted().toArray(Integer[]::new);
        return SecurityContext.get().getCurrentUser()
                .map(u -> this.mapper.unusableGroups(u.getId(), u.getCustomerId(), distinct))
                .orElseGet(() -> Arrays.asList(distinct));
    }

    /** The stored device for a change, if the current user may access it; a security exception otherwise. */
    private Device getAccessibleDeviceForUpdate(Integer id) {
        return requireAccessible(this.mapper.getDeviceById(id));
    }

    private Device requireAccessible(Device device) {
        if (device != null && !isAccessibleToUser(device)) {
            throw SecurityException.onDeviceAccessViolation(device);
        }
        return device;
    }

    /**
     * <p>Gets the numbers of the devices accessible to the current user (see {@link #isAccessibleToUser(Device)}).</p>
     */
    public Set<String> getDeviceNumbersAccessibleToUser() {
        return SecurityContext.get().getCurrentUser()
                .map(u -> (Set<String>) new HashSet<>(this.mapper.getDeviceNumbersAccessibleToUser(u.getId(), u.getCustomerId())))
                .orElse(Collections.emptySet());
    }

    /**
     * <p>Gets the applications installed on specified device.</p>
     *
     * @param deviceId an ID of a device.
     * @return a list of applications reported as installed on specified device.
     */
    @Transactional
    public List<DeviceApplication> getDeviceInstalledApplications(int deviceId) {
        final Device dbDevice = requireAccessible(getDeviceById(deviceId));
        if (dbDevice != null) {
            return this.mapper.getDeviceInstalledApplications(dbDevice.getId());
        } else {
            return new ArrayList<>();
        }
    }

    /**
     * <p>Gets the lookup list of devices matching the specified filter.</p>
     *
     * @param filter a filter to be used for filtering the records.
     * @param resultsCount a maximum number of items to be included to list.
     * @return a response with list of devices matching the specified filter.
     */
    public List<DeviceLookupItem> findDevices(String filter, int resultsCount) {
        String searchFilter = '%' + filter.trim() + '%';
        return SecurityContext.get().getCurrentUser()
                .map(u -> this.mapper.lookupDevices(u.getId(), u.getCustomerId(), searchFilter, resultsCount))
                .orElse(new ArrayList<>());
    }

    @Transactional
    public void saveDeviceApplicationSettings(Integer deviceId, List<ApplicationSetting> applicationSettings) {
        final Device dbDevice = requireAccessible(getDeviceById(deviceId));
        if (dbDevice != null) {
            this.mapper.deleteDeviceApplicationSettings(dbDevice.getId());
            this.mapper.insertDeviceApplicationSettings(dbDevice.getId(), applicationSettings);
        }
    }

    /**
     * <p>Updates the description for the specified device.</p>
     *
     * @param deviceId an ID of a device to update description for.
     * @param newDeviceDescription a new device description.
     * @throws SecurityException if current user is not authorized to update the specified device description.
     */
    @Transactional
    public void updateDeviceDescription(Integer deviceId, String newDeviceDescription) {
        updateById(
                deviceId,
                this::getAccessibleDeviceForUpdate,
                device -> this.mapper.updateDeviceDescription(device.getId(), newDeviceDescription),
                SecurityException::onDeviceAccessViolation
        );
    }

    @Transactional
    public List<ChartItem> getStatusSummary() {
        return SecurityContext.get().getCurrentUser()
                .map(u -> {
                    DeviceSummaryRequest filter = new DeviceSummaryRequest(
                        u.getId(), u.getCustomerId(),
                        null, null, null, null, null, null, null
                    );
                    long now = System.currentTimeMillis();
                    List<ChartItem> result = new LinkedList<>();

                    ChartItem item1 = new ChartItem();
                    item1.setStringAttr("green");
                    filter.setMinOnlineTime(now - 3600*1000l);
                    item1.setNumber(this.mapper.countAllDevicesForSummary(filter));
                    result.add(item1);

                    ChartItem item2 = new ChartItem();
                    item2.setStringAttr("yellow");
                    filter.setMinOnlineTime(now - 3600*4000l);
                    filter.setMaxOnlineTime(now - 3600*1000l);
                    item2.setNumber(this.mapper.countAllDevicesForSummary(filter));
                    result.add(item2);

                    ChartItem item3 = new ChartItem();
                    item3.setStringAttr("red");
                    filter.setMinOnlineTime(0l);
                    filter.setMaxOnlineTime(now - 3600*1000l);
                    item3.setNumber(this.mapper.countAllDevicesForSummary(filter));
                    result.add(item3);

                    return result;
                })
                .orElse(null);
    }

    @Transactional
    public List<ChartItem> getInstallSummary() {
        return SecurityContext.get().getCurrentUser()
                .map(u -> {
                    DeviceSummaryRequest filter = new DeviceSummaryRequest(
                            u.getId(), u.getCustomerId(),
                            null, null, 1l, null, null, null, null
                    );
                    List<ChartItem> result = new LinkedList<>();

                    ChartItem item1 = new ChartItem();
                    item1.setStringAttr("SUCCESS");
                    filter.setAppStatus(DeviceApplicationsStatus.SUCCESS);
                    item1.setNumber(this.mapper.countAllDevicesForSummary(filter));
                    result.add(item1);

                    ChartItem item2 = new ChartItem();
                    item2.setStringAttr("VERSION_MISMATCH");
                    filter.setAppStatus(DeviceApplicationsStatus.VERSION_MISMATCH);
                    item2.setNumber(this.mapper.countAllDevicesForSummary(filter));
                    result.add(item2);

                    ChartItem item3 = new ChartItem();
                    item3.setStringAttr("FAILURE");
                    filter.setAppStatus(DeviceApplicationsStatus.FAILURE);
                    item3.setNumber(this.mapper.countAllDevicesForSummary(filter));
                    result.add(item3);

                    return result;
                })
                .orElse(null);
    }

    @Transactional
    public Long countEnrolled(long lastEnrollTime) {
        return SecurityContext.get().getCurrentUser()
                .map(u -> {
                    DeviceSummaryRequest filter = new DeviceSummaryRequest(
                            u.getId(), u.getCustomerId(),
                            null, null, lastEnrollTime, null, null, null, null
                    );
                    return this.mapper.countAllDevicesForSummary(filter);
                })
                .orElse(0l);
    }

    @Transactional
    public List<SummaryConfigItem> getSummaryByConfig(DeviceSummaryRequest condition,
                                                      List<SummaryConfigItem> topConfigs) {
        return SecurityContext.get().getCurrentUser()
                .map(u -> {
                    List<Integer> configIds = null;
                    if (topConfigs != null) {
                        configIds = new LinkedList<>();
                        for (SummaryConfigItem summaryConfigItem : topConfigs) {
                            configIds.add(summaryConfigItem.getId());
                        }
                        ;
                    }

                    DeviceSummaryRequest filter = new DeviceSummaryRequest(
                            u.getId(), u.getCustomerId(),
                            condition.getFileStatus(),
                            condition.getAppStatus(),
                            condition.getMinEnrollTime(),
                            condition.getMaxEnrollTime(),
                            condition.getMinOnlineTime(),
                            condition.getMaxOnlineTime(),
                            condition.getConfigIds()
                    );
                    List<SummaryConfigItem> result = mapper.countDevicesByConfig(filter);
                    if (topConfigs != null) {
                        // Sort result to correspond configIds
                        List<SummaryConfigItem> result1 = new LinkedList<>();
                        for (SummaryConfigItem baseItem : topConfigs) {
                            boolean zero = true;
                            for (SummaryConfigItem c : result) {
                                if (c.getId() == baseItem.getId()) {
                                    result1.add(c);
                                    zero = false;
                                    break;
                                }
                            }
                            if (zero) {
                                // Result not present, which means zero value
                                baseItem.setCounter(0);
                                result1.add(baseItem);
                            }
                        }
                        return result1;
                    }
                    return result;
                })
                .orElse(null);
    }

    public List<ChartItem> getDevicesEnrolledMonthly() {
        return SecurityContext.get().getCurrentUser()
                .map(u -> {
                    List<ChartItem> result = new LinkedList<>();
                    Calendar c = Calendar.getInstance();
                    int year = c.get(Calendar.YEAR) - 1;
                    int month = c.get(Calendar.MONTH) + 1;
                    if (month >= 12) {
                        month = 0;
                        year++;
                    }
                    c.set(year, month, 0, 0, 0);
                    long startTime = c.getTimeInMillis();
                    long endTime = 0;
                    for (int i = 0; i < 12; i++) {
                        String label = String.format("%02d/%02d", month + 1, year % 100);
                        month++;
                        if (month >= 12) {
                            month = 0;
                            year++;
                        }
                        c.set(year, month, 0, 0, 0);
                        endTime = c.getTimeInMillis();

                        DeviceSummaryRequest filter = new DeviceSummaryRequest(
                                u.getId(), u.getCustomerId(),
                                null, null,
                                startTime, endTime,
                                null, null, null
                        );

                        ChartItem item = new ChartItem();
                        item.setStringAttr(label);
                        item.setNumber(this.mapper.countAllDevicesForSummary(filter));
                        result.add(item);
                        startTime = endTime;
                    }
                    return result;
                })
                .orElse(null);

    }

    /** The number of an agent-enrolled device can't change (see {@link #updateDevice}). */
    public static final class AgentDeviceRenameException extends RuntimeException {
        public static final String ERROR_KEY = "error.device.number.agent";

        public AgentDeviceRenameException(String number) {
            super("device " + number + " is enrolled with the agent: its number can't change");
        }
    }
}
