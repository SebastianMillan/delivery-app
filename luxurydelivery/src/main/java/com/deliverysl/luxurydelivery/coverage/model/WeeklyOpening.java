package com.deliverysl.luxurydelivery.coverage.model;

import java.time.DayOfWeek;
import java.time.LocalTime;
import java.time.ZonedDateTime;

public record WeeklyOpening(DayOfWeek day, LocalTime opensAt, LocalTime closesAt) {

    public boolean contains(ZonedDateTime local) {
        // Weekly hours follow the wall clock, including both occurrences of a repeated hour.
        DayOfWeek currentDay = local.getDayOfWeek();
        LocalTime time = local.toLocalTime();
        if (opensAt.equals(closesAt)) {
            return currentDay == day;
        }
        if (opensAt.isBefore(closesAt)) {
            return currentDay == day && !time.isBefore(opensAt) && time.isBefore(closesAt);
        }
        return (currentDay == day && !time.isBefore(opensAt))
                || (currentDay == day.plus(1) && time.isBefore(closesAt));
    }
}
