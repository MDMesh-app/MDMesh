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

import com.hmdm.persistence.domain.ConfigurationUsage;

/**
 * <p>An exception to be thrown in case there is an attempt to delete the configuration while there are active
 * references to it found.</p>
 *
 * @author isv
 */
public class ConfigurationReferenceExistsException extends RuntimeException {

    private final ConfigurationUsage usage;

    /** {@code usage}: what uses it, as counted under the delete's locks. */
    public ConfigurationReferenceExistsException(Integer configurationId, ConfigurationUsage usage) {
        super(String.format("A configuration %s is still referenced: %s.", configurationId, usage.refusal()));
        this.usage = usage;
    }

    public ConfigurationUsage getUsage() {
        return usage;
    }
}
