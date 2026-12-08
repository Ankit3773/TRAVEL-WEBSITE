package com.travel.travelapp.dto;

import java.time.LocalDateTime;
import java.util.List;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
public class SeatAvailabilityResponse {
    private Long tripScheduleId;
    private Integer totalSeats;
    private List<Integer> bookedSeats;
    private List<Integer> lockedSeats;
    private List<Integer> availableSeats;
    /** False once the trip is past its booking cutoff (see BookingCutoffPolicy). */
    private Boolean bookingOpen;
    /** Indian local time after which seats stop selling. */
    private LocalDateTime bookingClosesAt;
}
