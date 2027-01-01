/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.rest.json.agent;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * OS system update policy section of {@link DesiredConfig} (protocol 1.14): controls Android's
 * {@code SystemUpdatePolicy} ({@code automatic}, {@code windowed}, or {@code postpone}) and optional
 * API 28+ freeze periods. Absent (null) = not managed.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredSystemUpdate {

    private String policy;
    private Integer windowStart;
    private Integer windowEnd;
    private List<FreezePeriodSpec> freezePeriods;

    @Getter
    @Setter
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class FreezePeriodSpec {
        private String start;
        private String end;

        public FreezePeriodSpec() {}

        public FreezePeriodSpec(String start, String end) {
            this.start = start;
            this.end = end;
        }
    }
}
