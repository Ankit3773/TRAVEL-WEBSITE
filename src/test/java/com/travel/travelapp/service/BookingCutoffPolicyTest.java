package com.travel.travelapp.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.travel.travelapp.entity.TripSchedule;
import com.travel.travelapp.exception.BookingClosedException;
import com.travel.travelapp.support.MutableClock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import org.junit.jupiter.api.Test;

class BookingCutoffPolicyTest {

    private static final LocalDate DAY = LocalDate.of(2026, 12, 9);

    private final MutableClock clock = new MutableClock(Instant.EPOCH);

    @Test
    void readsTheUtcClockAsIndianLocalTime() {
        // 03:30 UTC is 09:00 in India: a 09:00 departure, cutoff 15 min, is closed.
        clock.set(Instant.parse("2026-12-09T03:30:00Z"));
        BookingCutoffPolicy policy = new BookingCutoffPolicy(clock, 15);
        assertThat(policy.now()).isEqualTo(LocalDateTime.of(DAY, LocalTime.of(9, 0)));
        assertThat(policy.isOpen(trip(DAY, 9, 0))).isFalse();
        assertThat(policy.isOpen(trip(DAY, 10, 0))).isTrue();
    }

    @Test
    void closesExactlyAtDepartureMinusCutoff() {
        BookingCutoffPolicy policy = new BookingCutoffPolicy(clock, 15);
        TripSchedule nine = trip(DAY, 9, 0);
        assertThat(policy.closesAt(nine)).isEqualTo(LocalDateTime.of(DAY, LocalTime.of(8, 45)));

        at(DAY, LocalTime.of(8, 44, 59));
        assertThat(policy.isOpen(nine)).isTrue();
        at(DAY, LocalTime.of(8, 45));
        assertThat(policy.isOpen(nine)).isFalse();
        assertThatThrownBy(() -> policy.ensureOpen(nine))
                .isInstanceOf(BookingClosedException.class)
                .hasMessage("Booking for this bus has closed (departed at 09:00)");
    }

    @Test
    void aZeroCutoffSellsUntilDepartureAndANegativeOneIsTreatedAsZero() {
        TripSchedule nine = trip(DAY, 9, 0);
        at(DAY, LocalTime.of(8, 59));
        assertThat(new BookingCutoffPolicy(clock, 0).isOpen(nine)).isTrue();
        assertThat(new BookingCutoffPolicy(clock, -30).isOpen(nine)).isTrue();
        at(DAY, LocalTime.of(9, 0));
        assertThat(new BookingCutoffPolicy(clock, 0).isOpen(nine)).isFalse();
    }

    private void at(LocalDate date, LocalTime time) {
        clock.set(LocalDateTime.of(date, time).atZone(BookingCutoffPolicy.SERVICE_ZONE).toInstant());
    }

    private static TripSchedule trip(LocalDate date, int hour, int minute) {
        TripSchedule schedule = new TripSchedule();
        schedule.setTravelDate(date);
        schedule.setDepartureTime(LocalTime.of(hour, minute));
        return schedule;
    }
}
