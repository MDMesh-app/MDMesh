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
 * Local-time connectivity schedule section of {@link DesiredConfig} (protocol 1.15): controls when
 * the agent keeps its wake socket open and performs regular check-ins (gated on
 * {@code device.connectivitySchedule}). Absent (null) = unscheduled (always open) with zero revision drift.
 */
@Getter
@Setter
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonIgnoreProperties(ignoreUnknown = true)
public class DesiredCheckInSchedule {

    private WindowSpec window;

    @Getter
    @Setter
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class WindowSpec {
        /** Required non-empty unique ISO-8601 weekdays ({@code 1} = Mon .. {@code 7} = Sun), sorted ascending. */
        private List<Integer> days;
        /** Inclusive start minute of day ({@code 0..1439}) in local device time. */
        private Integer startMinute;
        /** Exclusive end minute of day ({@code 0..1439}) in local device time. */
        private Integer endMinute;

        public WindowSpec() {}

        public WindowSpec(List<Integer> days, Integer startMinute, Integer endMinute) {
            this.days = days;
            this.startMinute = startMinute;
            this.endMinute = endMinute;
        }
    }
}
