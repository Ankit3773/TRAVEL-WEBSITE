package com.travel.travelapp.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class BulkCreateScheduleRequest {

    @NotNull
    private Long routeId;

    @NotNull
    private Long busId;

    @NotNull
    private LocalTime departureTime;

    @NotNull
    private LocalTime arrivalTime;

    private boolean arrivesNextDay = false;

    // Option A: explicit list of dates
    private List<LocalDate> dates;

    // Option B: date range (inclusive), optionally filtered to certain days of week
    private LocalDate fromDate;
    private LocalDate toDate;
    private List<DayOfWeek> repeatOnDays; // empty = every day in range

    @Size(max = 120)
    private String boardingPoint;

    @Size(max = 160)
    private String boardingNotes;

    @Size(max = 120)
    private String droppingPoint;

    @Size(max = 160)
    private String droppingNotes;

    @DecimalMin("0.0")
    private BigDecimal baseFare;
}
