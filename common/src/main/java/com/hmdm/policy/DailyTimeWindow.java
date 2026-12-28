/*
 * Copyright (C) 2026 the MDMesh contributors. Licensed under the Apache License, Version 2.0.
 */

package com.hmdm.policy;

import com.hmdm.persistence.ValidationException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable recurring daily time window in local device time, optionally restricted to ISO-8601
 * weekdays ({@code 1} = Monday .. {@code 7} = Sunday).
 *
 * <p>Shared contract pinned by {@code proto/vectors/daily-time-window.json} across server, Android
 * agent, and console. When {@code startMinute > endMinute}, the window wraps past midnight: the
 * evening half ({@code minuteOfDay >= startMinute}) matches {@code days} on the current day and the
 * morning spillover half ({@code minuteOfDay < endMinute}) matches {@code days} on the previous ISO
 * weekday.</p>
 */
public final class DailyTimeWindow {

    public static final int MIN_MINUTE = 0;
    public static final int MAX_MINUTE = 1439;
    public static final int MIN_ISO_DAY = 1;
    public static final int MAX_ISO_DAY = 7;

    private final int startMinute;
    private final int endMinute;
    private final List<Integer> days;

    public DailyTimeWindow(int startMinute, int endMinute, List<Integer> days) {
        if (startMinute < MIN_MINUTE || startMinute > MAX_MINUTE
                || endMinute < MIN_MINUTE || endMinute > MAX_MINUTE
                || startMinute == endMinute) {
            throw new ValidationException(CorePolicies.ERROR_INVALID_VALUE);
        }
        if (days == null) {
            this.days = null;
        } else {
            if (days.isEmpty()) {
                throw new ValidationException(CorePolicies.ERROR_INVALID_VALUE);
            }
            Set<Integer> seen = new LinkedHashSet<Integer>(days.size());
            for (Integer day : days) {
                if (day == null || day < MIN_ISO_DAY || day > MAX_ISO_DAY || !seen.add(day)) {
                    throw new ValidationException(CorePolicies.ERROR_INVALID_VALUE);
                }
            }
            List<Integer> sorted = new ArrayList<Integer>(seen);
            Collections.sort(sorted);
            this.days = Collections.unmodifiableList(sorted);
        }
        this.startMinute = startMinute;
        this.endMinute = endMinute;
    }

    public int startMinute() {
        return startMinute;
    }

    public int endMinute() {
        return endMinute;
    }

    /** Unique ISO-8601 weekdays ({@code 1..7}), or {@code null} when every day matches. */
    public List<Integer> days() {
        return days;
    }

    public boolean contains(int isoDayOfWeek, int minuteOfDay) {
        if (isoDayOfWeek < MIN_ISO_DAY || isoDayOfWeek > MAX_ISO_DAY
                || minuteOfDay < MIN_MINUTE || minuteOfDay > MAX_MINUTE) {
            return false;
        }
        if (startMinute < endMinute) {
            return minuteOfDay >= startMinute && minuteOfDay < endMinute && matchesDay(isoDayOfWeek);
        }
        if (minuteOfDay >= startMinute) {
            return matchesDay(isoDayOfWeek);
        }
        if (minuteOfDay < endMinute) {
            return matchesDay(previousIsoDay(isoDayOfWeek));
        }
        return false;
    }

    private boolean matchesDay(int isoDayOfWeek) {
        return days == null || days.contains(isoDayOfWeek);
    }

    private static int previousIsoDay(int isoDayOfWeek) {
        return isoDayOfWeek == MIN_ISO_DAY ? MAX_ISO_DAY : isoDayOfWeek - 1;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof DailyTimeWindow)) return false;
        DailyTimeWindow that = (DailyTimeWindow) o;
        return startMinute == that.startMinute
                && endMinute == that.endMinute
                && Objects.equals(days, that.days);
    }

    @Override
    public int hashCode() {
        return Objects.hash(startMinute, endMinute, days);
    }

    @Override
    public String toString() {
        return "DailyTimeWindow{startMinute=" + startMinute + ", endMinute=" + endMinute + ", days=" + days + '}';
    }
}
