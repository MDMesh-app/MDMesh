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
import com.google.inject.Singleton;
import com.hmdm.persistence.domain.*;
import com.hmdm.persistence.mapper.CommonMapper;
import com.hmdm.persistence.mapper.CustomerMapper;
import com.hmdm.persistence.mapper.DeviceMapper;
import org.mybatis.guice.transactional.Transactional;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.SecurityException;

@Singleton
public class CommonDAO extends AbstractDAO<Settings> {
    
    private final CommonMapper mapper;
    private final CustomerMapper customerMapper;
    private final DeviceMapper deviceMapper;

    @Inject
    public CommonDAO(CommonMapper mapper, CustomerMapper customerMapper, DeviceMapper deviceMapper) {
        this.mapper = mapper;
        this.customerMapper = customerMapper;
        this.deviceMapper = deviceMapper;
    }

    public Settings getSettings() {
        return getSingleRecord(this.mapper::getSettings);
    }

    public void loadCustomerSettings(Settings settings) {
        User currentUser = SecurityContext.get()
                .getCurrentUser()
                .get();
        if (currentUser != null) {
            Customer customer = customerMapper.findCustomerById(currentUser.getCustomerId());
            if (!customer.isMaster()) {
                settings.setAccountType(customer.getAccountType());
                settings.setExpiryTime(customer.getExpiryTime());
                settings.setDeviceLimit(customer.getDeviceLimit());
                settings.setSizeLimit(customer.getSizeLimit());
            } else {
                settings.setAccountType(Customer.Primary);
            }
            Long deviceCount = deviceMapper.countAllDevicesForCustomer(currentUser.getCustomerId());
            if (deviceCount != null) {
                settings.setDeviceCount(deviceCount.intValue());
            }
        }
    }

    public void saveDefaultDesignSettings(Settings settings) {
        insertRecord(settings, this.mapper::saveDefaultDesignSettings);
    }

    public void saveLanguageSettings(Settings settings) {
        insertRecord(settings, this.mapper::saveLanguageSettings);
    }

    /**
     * Saves the misc settings. Taking away a configuration for new devices that works now, by leaving none or turning
     * creating new devices off, is refused as {@link #saveNewDeviceConfiguration} refuses clearing it: nothing changes
     * while codes that name no configuration still work. Kept off or none, as a save of other settings sends it back,
     * it saves: such codes already can't enroll.
     *
     * @return 0 when saved, else the codes that keep it from being cleared
     */
    @Transactional
    public int saveMiscSettings(Settings settings) {
        int customerId = SecurityContext.get().getCurrentUser().get().getCustomerId();
        if ((!settings.isCreateNewDevices() || settings.getNewDeviceConfigurationId() == null)
                && this.mapper.lockUsableNewDeviceConfiguration(customerId) != null) {
            int codes = clearNewDeviceConfiguration(false);
            if (codes > 0) {
                return codes;
            }
        }
        insertRecord(settings, s -> {
            // New devices may only be placed into a configuration of this customer
            if (s.getNewDeviceConfigurationId() != null
                    && !this.deviceMapper.isCustomerConfiguration(s.getNewDeviceConfigurationId(), s.getCustomerId())) {
                throw SecurityException.onConfigurationAccessViolation(s.getNewDeviceConfigurationId());
            }
            // ... and into a group of this customer
            if (s.getNewDeviceGroupId() != null
                    && !this.deviceMapper.isCustomerGroup(s.getNewDeviceGroupId(), s.getCustomerId())) {
                throw SecurityException.onCustomerDataAccessViolation(s.getNewDeviceGroupId(), "group");
            }
            this.mapper.saveMiscSettings(s);
        });
        return 0;
    }

    /**
     * Sets the current customer's configuration for new devices (null: none), and creates new devices only with one.
     * Clearing it while codes that name no configuration still work changes nothing and returns how many, unless
     * {@code stopCodes} stops them in the same transaction. The settings are locked first, as code creation reads them,
     * so a code made meanwhile is counted (and stopped), or refused for want of a configuration.
     *
     * @return 0 when saved, else the codes that keep it from being cleared
     */
    @Transactional
    public int saveNewDeviceConfiguration(Integer configurationId, boolean stopCodes) {
        if (configurationId == null) {
            int codes = clearNewDeviceConfiguration(stopCodes);
            if (codes > 0) {
                return codes;
            }
        }
        Settings settings = new Settings();
        settings.setNewDeviceConfigurationId(configurationId);
        settings.setCreateNewDevices(configurationId != null);
        insertRecord(settings, this.mapper::saveNewDeviceSettings);
        return 0;
    }

    /**
     * Before the configuration for new devices is cleared, in the caller's transaction: locks the settings, then
     * counts the live codes that name no configuration, and stops them if {@code stopCodes}.
     *
     * @return those codes when they keep it from being cleared, else 0
     */
    private int clearNewDeviceConfiguration(boolean stopCodes) {
        int customerId = SecurityContext.get().getCurrentUser().get().getCustomerId();
        long now = System.currentTimeMillis();
        this.mapper.lockSettings(customerId);
        int codes = this.mapper.countDefaultCodes(customerId, now);
        if (codes > 0 && !stopCodes) {
            return codes;
        }
        this.mapper.stopDefaultCodes(customerId, now);
        return 0;
    }

    /**
     * Saves the design settings of a new customer account. Super-admin only (CustomerDAO.insertCustomer).
     * @param settings
     */
    public void saveDefaultDesignSettingsBySuperAdmin(Settings settings) {
        if (SecurityContext.get().isSuperAdmin()) {
            this.mapper.saveDefaultDesignSettings(settings);
        } else {
            throw SecurityException.onAdminDataAccessViolation("save customer settings");
        }
    }

    public boolean isDatabaseInitialized() {
        return mapper.getSettingsCount() > 0;
    }

    public void executeRawQuery(String query) {
        mapper.executeRawQuery(query);
    }
}
