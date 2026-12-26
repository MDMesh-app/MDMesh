/*
 * Copyright (C) 2026 the MDMesh contributors.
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
 */

package com.hmdm.persistence;

/**
 * Thrown when an optimistic-locked configuration update finds that the stored row's version has already moved on.
 */
public class ConfigurationConflictException extends RuntimeException {

    private final Integer configurationId;

    public ConfigurationConflictException(Integer configurationId) {
        super("Configuration " + configurationId + " was modified concurrently");
        this.configurationId = configurationId;
    }

    public Integer getConfigurationId() {
        return configurationId;
    }
}
