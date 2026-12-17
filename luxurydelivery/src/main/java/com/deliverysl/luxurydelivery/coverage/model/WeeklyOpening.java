package com.deliverysl.luxurydelivery.coverage.model;

import java.time.DayOfWeek;
import java.time.LocalTime;

public record WeeklyOpening(DayOfWeek day, LocalTime opensAt, LocalTime closesAt) {}
