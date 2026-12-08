package com.travel.travelapp.service;

import com.travel.travelapp.entity.TripSchedule;
import com.travel.travelapp.exception.BookingClosedException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * The one rule for "can this trip still be sold": a trip is bookable only while
 * now < departure - cutoff. Search, the seats endpoint, locking, booking, confirming a lock and
 * payment checkout use it (payment verify does not: an unexpired, paid lock is honoured),
 * so what the customer sees and what the server accepts can never disagree.
 */
@Component
public class BookingCutoffPolicy {

    /** Departure dates and times are stored as Indian wall-clock time (see TravelappApplication). */
    public static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Kolkata");

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private final Clock clock;
    private final long cutoffMinutes;

    public BookingCutoffPolicy(Clock clock, @Value("${app.booking.cutoff-minutes:15}") long cutoffMinutes) {
        this.clock = clock;
        this.cutoffMinutes = Math.max(0, cutoffMinutes);
    }

    /** Current Indian local time from the shared Clock (tests move it). */
    public LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), SERVICE_ZONE);
    }

    public LocalDateTime departureAt(TripSchedule schedule) {
        return LocalDateTime.of(schedule.getTravelDate(), schedule.getDepartureTime());
    }

    public LocalDateTime closesAt(TripSchedule schedule) {
        return departureAt(schedule).minusMinutes(cutoffMinutes);
    }

    public boolean isOpen(TripSchedule schedule) {
        return now().isBefore(closesAt(schedule));
    }

    /** @throws BookingClosedException (400) once the cutoff has passed */
    public void ensureOpen(TripSchedule schedule) {
        if (!isOpen(schedule)) {
            throw new BookingClosedException(
                    "Booking for this bus has closed (departs at " + schedule.getDepartureTime().format(HH_MM) + ")");
        }
    }
}
